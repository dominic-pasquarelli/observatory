// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import { TerrainStore } from "../../main/resources/observatory-map/terrain-store.js";

/**
 * A small in-memory IndexedDB: object stores with out-of-line or key-path keys, one index read
 * by an ascending cursor, and transactions that complete once their requests have settled. Values
 * are structured-cloned like the real thing. `failPut` makes the next put throw a quota error.
 */
function fakeIndexedDB() {
  const databases = new Map();
  const factory = { databases, failPut: false, opened: 0 };

  function request(transaction, run) {
    const req = { result: undefined, error: null, onsuccess: null, onerror: null };
    transaction.pending++;
    setTimeout(() => {
      try {
        req.result = run();
        req.onsuccess?.({ target: req });
      } catch (error) {
        req.error = error;
        req.onerror?.({ target: req });
        transaction.abort(error);
      } finally {
        transaction.pending--;
        transaction.settle();
      }
    }, 0);
    return req;
  }

  function objectStore(database, transaction, name) {
    const store = database.stores.get(name);
    const keyOf = (value, key) => store.keyPath ? value[store.keyPath] : key;
    const writable = () => {
      if (transaction.mode !== "readwrite") throw new Error("ReadOnlyError");
    };
    return {
      get: key => request(transaction, () => structuredClone(store.data.get(key))),
      getAllKeys: () => request(transaction, () => [...store.data.keys()]),
      count: () => request(transaction, () => store.data.size),
      put(value, key) {
        writable();
        if (factory.failPut) {
          factory.failPut = false;
          throw Object.assign(new Error("Quota exceeded"), { name: "QuotaExceededError" });
        }
        return request(transaction, () => transaction.writes.push(["put", store, keyOf(value, key), structuredClone(value)]));
      },
      delete(key) {
        writable();
        return request(transaction, () => transaction.writes.push(["delete", store, key]));
      },
      clear() {
        writable();
        return request(transaction, () => transaction.writes.push(["clear", store]));
      },
      index(indexName) {
        const path = store.indexes.get(indexName);
        return {
          openCursor() {
            const view = () => {
              const merged = new Map(store.data);
              for (const [operation, target, key, value] of transaction.writes) {
                if (target !== store) continue;
                if (operation === "put") merged.set(key, value);
                if (operation === "delete") merged.delete(key);
                if (operation === "clear") merged.clear();
              }
              return [...merged].sort((a, b) => a[1][path] - b[1][path]);
            };
            const req = { result: null, onsuccess: null, onerror: null };
            let rows = null, position = 0;
            const step = () => request(transaction, () => {
              rows ??= view();
              const row = rows[position];
              req.result = row ? { value: structuredClone(row[1]), primaryKey: row[0],
                continue: () => { position++; step(); },
                delete: () => { transaction.writes.push(["delete", store, row[0]]); } } : null;
              req.onsuccess?.({ target: req });
            });
            step();
            return req;
          }
        };
      }
    };
  }

  factory.open = (name, version) => {
    const req = { result: null, onsuccess: null, onerror: null, onupgradeneeded: null, onblocked: null };
    setTimeout(() => {
      factory.opened++;
      let database = databases.get(name);
      const created = !database;
      if (created) {
        database = { stores: new Map(), version };
        databases.set(name, database);
      }
      const connection = {
        objectStoreNames: { contains: storeName => database.stores.has(storeName) },
        createObjectStore(storeName, options = {}) {
          const store = { keyPath: options.keyPath ?? null, data: new Map(), indexes: new Map() };
          database.stores.set(storeName, store);
          return { createIndex: (indexName, path) => store.indexes.set(indexName, path) };
        },
        transaction(names, mode = "readonly") {
          const transaction = {
            mode, pending: 0, writes: [], done: false, error: null,
            oncomplete: null, onabort: null, onerror: null,
            objectStore: storeName => objectStore(database, transaction, storeName),
            abort(error = null) {
              if (transaction.done) return;
              transaction.done = true;
              transaction.error = error;
              setTimeout(() => transaction.onabort?.(), 0);
            },
            settle() {
              setTimeout(() => {
                if (transaction.done || transaction.pending) return;
                transaction.done = true;
                for (const [operation, store, key, value] of transaction.writes) {
                  if (operation === "put") store.data.set(key, value);
                  if (operation === "delete") store.data.delete(key);
                  if (operation === "clear") store.data.clear();
                }
                transaction.oncomplete?.();
              }, 0);
            }
          };
          transaction.settle();
          return transaction;
        },
        close() {},
        onversionchange: null
      };
      req.result = connection;
      if (created) req.onupgradeneeded?.({ target: req });
      req.onsuccess?.({ target: req });
    }, 0);
    return req;
  };
  return factory;
}

const world = "6f1c2a0e-7d3b-4b6a-9c1e-0a2b3c4d5e6f";
const dimension = "minecraft:overworld";
const page = (x, z) => "/api/v1/detail?" + new URLSearchParams({ dimension, x, z, size: 8, profile: "surface" });

test("a kept page comes back with its validator, including a large body kept in parts", async () => {
  const factory = fakeIndexedDB();
  const store = new TerrainStore({ indexedDB: factory });
  assert.equal(await store.open(world), true);
  const tiles = Array.from({ length: 4000 }, (_, x) => ({ x, z: 0, rgb: "AAAA" + x }));
  const body = JSON.stringify({ schemaVersion: 1, tiles });
  assert.equal(await store.write(dimension, page(0, 0), "\"v1\"", body), true);
  assert.deepEqual(await store.read(dimension, page(0, 0)).then(kept => [kept.etag, kept.body]), ["\"v1\"", body]);
  // Browsers move large values out of line, which reads back slowly; no part reaches 64 KB.
  const parts = [...factory.databases.get("observatory-map-terrain").stores.get("bodies").data.values()];
  assert.ok(parts.length > 1 && parts.every(part => part.length < 64000), String(parts.length));
  // A shorter body replacing it leaves no stale parts behind.
  assert.equal(await store.write(dimension, page(0, 0), "\"v2\"", "{}"), true);
  assert.equal(factory.databases.get("observatory-map-terrain").stores.get("bodies").data.size, 1);
  assert.equal((await store.read(dimension, page(0, 0))).body, "{}");
  assert.equal(await store.read(dimension, page(8, 0)), null);
  assert.equal(await store.read("minecraft:the_nether", page(0, 0)), null, "another dimension does not match");
  // A response without a validator cannot be revalidated, so it is not kept.
  assert.equal(await store.write(dimension, page(8, 0), null, body), false);
});

test("only the page's request, validator and body are kept, never the map key", async () => {
  const factory = fakeIndexedDB();
  const store = new TerrainStore({ indexedDB: factory });
  await store.open(world);
  await store.write(dimension, page(0, 0), "\"v1\"", "{}");
  const stores = factory.databases.get("observatory-map-terrain").stores;
  const [entry] = stores.get("entries").data.values();
  assert.deepEqual(Object.keys(entry).sort(),
    ["bytes", "dimension", "etag", "key", "parts", "path", "storedAt", "usedAt", "worldId"]);
  assert.equal(entry.path, page(0, 0));
  assert.deepEqual([...stores.get("meta").data.values()], [{ worldId: world, bytes: entry.bytes }]);
});

test("the store stays within its budget by evicting the least recently used pages", async () => {
  let now = 0;
  const store = new TerrainStore({ indexedDB: fakeIndexedDB(), budget: 4000, clock: () => now });
  await store.open(world);
  const body = "x".repeat(500);
  for (const x of [0, 8, 16, 24]) {
    now += 1000;
    assert.equal(await store.write(dimension, page(x, 0), "\"" + x + "\"", body), true);
  }
  // Reading the oldest page a minute later makes it recently used.
  now += 61000;
  assert.ok(await store.read(dimension, page(0, 0)));
  await new Promise(resolve => setTimeout(resolve, 20));
  now += 1000;
  await store.write(dimension, page(32, 0), "\"32\"", body);
  assert.ok(await store.read(dimension, page(0, 0)), "the page just read stays");
  assert.equal(await store.read(dimension, page(8, 0)), null, "the least recently used page goes");
  assert.ok(await store.read(dimension, page(32, 0)));
  assert.ok(await store.read(dimension, page(24, 0)));
  const { bytes } = await store.usage();
  assert.ok(bytes <= 4000, String(bytes));
});

test("terrain from another world is removed when the map opens for a different world", async () => {
  const factory = fakeIndexedDB();
  const first = new TerrainStore({ indexedDB: factory });
  await first.open(world);
  await first.write(dimension, page(0, 0), "\"v1\"", "{}");
  const other = new TerrainStore({ indexedDB: factory });
  assert.equal(await other.open("0b0e2f9a-1111-4222-8333-444455556666"), true);
  assert.equal(await other.read(dimension, page(0, 0)), null);
  // The first tab can no longer write into the other world's store.
  assert.equal(await first.write(dimension, page(8, 0), "\"v2\"", "{}"), false);
  const reopened = new TerrainStore({ indexedDB: factory });
  await reopened.open(world);
  assert.equal(await reopened.read(dimension, page(0, 0)), null, "switching worlds clears what was kept");
});

test("lost access clears the store and forgets the world", async () => {
  const factory = fakeIndexedDB();
  const store = new TerrainStore({ indexedDB: factory });
  await store.open(world);
  await store.write(dimension, page(0, 0), "\"v1\"", "{}");
  assert.equal(await store.clear(true), true);
  assert.equal(store.ready, false);
  assert.equal(await store.read(dimension, page(0, 0)), null);
  const stores = factory.databases.get("observatory-map-terrain").stores;
  assert.equal(stores.get("entries").data.size + stores.get("bodies").data.size + stores.get("meta").data.size, 0);
});

test("the map keeps working without IndexedDB, when it cannot open, and when storage is full", async () => {
  const missing = new TerrainStore({ indexedDB: null });
  assert.equal(missing.supported, false);
  assert.equal(await missing.open(world), false);
  assert.equal(await missing.write(dimension, page(0, 0), "\"v1\"", "{}"), false);
  assert.equal(await missing.read(dimension, page(0, 0)), null);
  assert.equal(await missing.usage(), null);

  // Private browsing in some browsers throws as soon as a database is opened.
  const refusing = new TerrainStore({ indexedDB: { open() { throw new Error("InvalidStateError"); } } });
  assert.equal(await refusing.open(world), false);
  assert.equal(refusing.supported, false);
  assert.equal(await refusing.read(dimension, page(0, 0)), null);

  const factory = fakeIndexedDB();
  const full = new TerrainStore({ indexedDB: factory });
  await full.open(world);
  await full.write(dimension, page(0, 0), "\"v1\"", "{}");
  factory.failPut = true;
  assert.equal(await full.write(dimension, page(8, 0), "\"v2\"", "{}"), false);
  assert.ok(await full.read(dimension, page(0, 0)), "a failed write leaves what was kept");
});
