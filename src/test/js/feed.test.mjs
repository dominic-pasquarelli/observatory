// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import { createFeed, createSession } from "../../main/resources/observatory-map/feed.js";

const wait = milliseconds => new Promise(resolve => setTimeout(resolve, milliseconds));

function response(status, body = {}, headers = {}) {
  const lower = Object.fromEntries(Object.entries(headers).map(([name, value]) => [name.toLowerCase(), value]));
  return {
    status, ok: status >= 200 && status < 300,
    headers: { get: name => lower[name.toLowerCase()] ?? null },
    json: async () => body,
    text: async () => JSON.stringify(body)
  };
}

function fakeServer(reply) {
  const calls = [];
  const fetch = async (path, init) => {
    calls.push({ path, init });
    return reply(path, init, calls.length);
  };
  return { calls, fetch };
}

test("a rejected key stops every feed once and sends no further requests", async () => {
  const server = fakeServer(path => response(path === "/denied" ? 401 : 200));
  let denials = 0;
  const session = createSession({ key: "k", hidden: () => false, fetch: server.fetch, onDenied: () => denials++ });
  const applied = [];
  const make = (name, path) => createFeed(session, {
    name, interval: 5, cycle: async request => {
      const result = await request.fetch(path);
      applied.push(name + ":" + result.status);
    }
  });
  const other = make("other", "/fine");
  const denied = make("denied", "/denied");
  other.schedule(0);
  denied.schedule(0);
  await wait(30);
  assert.equal(denials, 1);
  assert.ok(session.denied);
  assert.ok(!applied.includes("denied:401"), "the rejected response is never applied");
  const count = server.calls.length;
  other.sync(0);
  await wait(30);
  assert.equal(server.calls.length, count, "a denied session does not poll again");
  assert.ok(!other.busy && !other.scheduled);
});

test("a response that arrives after the feed stopped is discarded", async () => {
  let release;
  const server = fakeServer(() => new Promise(resolve => { release = () => resolve(response(200, { value: 1 })); }));
  const session = createSession({ key: "k", hidden: () => false, fetch: server.fetch });
  let applied = 0;
  const feed = createFeed(session, { name: "slow", interval: 5, cycle: async request => {
    await request.json(await request.fetch("/slow"));
    applied++;
  } });
  feed.schedule(0);
  await wait(10);
  assert.ok(feed.busy);
  feed.stop();
  release();
  await wait(20);
  assert.equal(applied, 0);
  assert.ok(!feed.scheduled, "a superseded request does not reschedule");
});

test("responses from another listener run are ignored without counting as failures", async () => {
  const server = fakeServer(() => response(200, {}, { "X-Observatory-Run": "old" }));
  const session = createSession({ key: "k", hidden: () => false, fetch: server.fetch });
  session.run = "new";
  let applied = 0;
  const feed = createFeed(session, { name: "terrain", interval: 1000, checkRun: true, cycle: async request => {
    await request.fetch("/part");
    applied++;
  } });
  feed.schedule(0);
  await wait(20);
  assert.equal(applied, 0);
  assert.equal(feed.failures, 0);
  assert.ok(feed.scheduled, "the feed keeps polling at its normal interval");
  feed.stop();
});

test("consecutive failures back off up to the cap and a success resets them", async () => {
  let failing = true;
  const server = fakeServer(() => failing ? Promise.reject(new TypeError("connection refused")) : response(200));
  const session = createSession({ key: "k", hidden: () => false, fetch: server.fetch });
  const delays = [];
  const feed = createFeed(session, { name: "markers", interval: 10, backoff: 4, cycle: async request => {
    request.settle(delay => {
      delays.push(delay);
      if (delays.length < 4) feed.schedule(0);
    });
    await request.fetch("/map");
  } });
  feed.schedule(0);
  await wait(60);
  assert.deepEqual(delays.slice(0, 4), [10, 20, 40, 40]);
  failing = false;
  feed.schedule(0);
  await wait(30);
  assert.equal(delays[4], 10);
  assert.equal(feed.failures, 0);
});

test("a hidden page does not poll, and requests carry the validator and priority", async () => {
  let hidden = true;
  const server = fakeServer(() => response(304));
  const session = createSession({ key: "secret", hidden: () => hidden, fetch: server.fetch });
  const feed = createFeed(session, { name: "detail", interval: 1000, priority: "low",
    cycle: async request => { await request.fetch("/detail", "W/\"1\""); } });
  feed.schedule(0);
  await wait(15);
  assert.equal(server.calls.length, 0);
  hidden = false;
  feed.sync(0);
  await wait(15);
  assert.equal(server.calls.length, 1);
  const { init } = server.calls[0];
  assert.equal(init.headers.Authorization, "Bearer secret");
  assert.equal(init.headers["If-None-Match"], "W/\"1\"");
  assert.equal(init.priority, "low");
  assert.equal(init.credentials, "omit");
  feed.stop();
});

test("expedite brings a later poll forward but never delays an earlier one", async () => {
  const server = fakeServer(() => response(200));
  const session = createSession({ key: "k", hidden: () => false, fetch: server.fetch });
  const feed = createFeed(session, { name: "pages", interval: 1000, cycle: async request => { await request.fetch("/page"); } });
  feed.schedule(500);
  feed.expedite(5);
  await wait(30);
  assert.equal(server.calls.length, 1);
  feed.stop();
  feed.expedite(5);
  feed.expedite(500);
  await wait(30);
  assert.equal(server.calls.length, 2);
  feed.stop();
});
