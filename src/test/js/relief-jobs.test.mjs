// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import { MeshJobs, workerCount } from "../../main/resources/observatory-map/relief-jobs.js";

/** A worker stand-in: records posted jobs and answers when the test says so. */
class FakeWorker {
  constructor(log) {
    this.log = log;
    this.posted = [];
    this.terminated = false;
  }

  postMessage(message) {
    this.posted.push(message);
    this.log.push(message.job.name);
  }

  terminate() {
    this.terminated = true;
  }

  /** Delivers the result of the oldest unanswered job, as relief-worker.js would. */
  answer(reply = message => ({ id: message.id, data: { built: message.job.name } })) {
    const message = this.posted.shift();
    this.onmessage({ data: reply(message) });
    return message.job.name;
  }
}

function pool(count = 1) {
  const log = [];
  const workers = [];
  const notified = [];
  const jobs = new MeshJobs({ count, notify: () => notified.push(jobs.pending), create: () => {
    const worker = new FakeWorker(log);
    workers.push(worker);
    return worker;
  } });
  return { jobs, workers, log, notified };
}

/** One render pass that asks for `requests`: [key, signature, priority] each; returns what was accepted by key. */
function pass(jobs, requests, accepted) {
  jobs.begin();
  for (const [key, signature, priority = 0] of requests) {
    const current = jobs.find(key);
    if (current?.signature === signature) jobs.want(current, priority);
    else jobs.request(key, signature, priority, () => ({ name: key + "@" + signature }),
      data => accepted.push([key, signature, data.built]));
  }
  jobs.end();
}

test("without a usable Worker the renderer keeps meshing on the page", () => {
  // Node has no Worker global, like a file:// page, an old browser or a blocked worker script.
  assert.equal(new MeshJobs().available, false);
  const refused = new MeshJobs({ create: () => { throw new DOMException("blocked", "SecurityError"); } });
  assert.equal(refused.available, false);
  assert.equal(workerCount(2), 1);
  assert.equal(workerCount(8), 2);
  assert.equal(workerCount(0), 1);
});

test("jobs are posted most urgent first, two per worker, and the rest wait for a free worker", () => {
  const { jobs, workers, log } = pool(1);
  const accepted = [];
  pass(jobs, [["far", "a", 1], ["near", "a", 1], ["gap", "a", 0], ["edge", "a", 0]], accepted);
  assert.deepEqual(log, ["gap@a", "edge@a"], "coverage jobs go first, in the order asked");
  assert.equal(jobs.pending, 4);
  workers[0].answer();
  assert.deepEqual(log, ["gap@a", "edge@a", "far@a"], "a finished job frees its slot for the next one");
  assert.deepEqual(accepted, [["gap", "a", "gap@a"]]);
});

test("a result for replaced inputs is discarded, and only the newer mesh is accepted", () => {
  const { jobs, workers, log, notified } = pool(1);
  const accepted = [];
  pass(jobs, [["chunk", "old-neighbors"]], accepted);
  // A neighbor arrives: the same chunk is asked for again with new inputs while the first build runs.
  pass(jobs, [["chunk", "new-neighbors"]], accepted);
  assert.deepEqual(log, ["chunk@old-neighbors", "chunk@new-neighbors"]);
  workers[0].answer();
  assert.deepEqual(accepted, [], "the stale mesh must not replace anything");
  assert.deepEqual(notified, [], "nothing changed on screen");
  workers[0].answer();
  assert.deepEqual(accepted, [["chunk", "new-neighbors", "chunk@new-neighbors"]]);
  assert.deepEqual(notified, [0], "the page is asked to draw the new mesh");
});

test("jobs the latest pass no longer asks for are cancelled or their results dropped", () => {
  const { jobs, workers, log } = pool(1);
  const accepted = [];
  pass(jobs, [["a", "1"], ["b", "1"], ["c", "1"], ["d", "1"]], accepted);
  assert.deepEqual(log, ["a@1", "b@1"]);
  // The camera moves on: only c and a newcomer are still wanted.
  pass(jobs, [["e", "1"], ["c", "1"]], accepted);
  assert.equal(jobs.pending, 2);
  workers[0].answer();
  workers[0].answer();
  assert.deepEqual(accepted, [], "a and b were already building, but are no longer wanted");
  assert.deepEqual(log, ["a@1", "b@1", "e@1", "c@1"], "d was cancelled before it was posted");
  workers[0].answer();
  workers[0].answer();
  assert.deepEqual(accepted.map(([key]) => key), ["e", "c"]);
  assert.equal(jobs.pending, 0);
  assert.equal(jobs.jobs.size, 0);
});

test("a worker that fails to load or to build stops all workers and hands meshing back to the page", () => {
  for (const failure of [
    worker => worker.onerror({ preventDefault() {} }),
    worker => worker.answer(message => ({ id: message.id, error: "RangeError: Invalid typed array length" }))
  ]) {
    const { jobs, workers, notified } = pool(2);
    const accepted = [];
    pass(jobs, [["a", "1"], ["b", "1"], ["c", "1"]], accepted);
    failure(workers[0]);
    assert.equal(jobs.available, false);
    assert.ok(workers.every(worker => worker.terminated && !worker.onmessage));
    assert.equal(notified.length, 1, "the page is asked for a pass, which now meshes on the page");
    assert.equal(jobs.pending, 0);
    assert.deepEqual(accepted, []);
  }
});

test("the same request asked for in later passes is built once", () => {
  const { jobs, workers, log } = pool(1);
  const accepted = [];
  for (let frame = 0; frame < 5; frame++) pass(jobs, [["chunk", "same"]], accepted);
  workers[0].answer();
  assert.deepEqual(log, ["chunk@same"]);
  assert.equal(accepted.length, 1);
});
