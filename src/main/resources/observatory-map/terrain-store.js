/**
 * Saved terrain kept in the browser between visits, so a reopened map shows terrain it has seen
 * before at once and then revalidates it with the server (stale-while-revalidate).
 * docs/WORLD_MAP.md#terrain-kept-in-the-browser
 *
 * The store holds the response bodies of saved terrain: overview (atlas) pages, saved-detail
 * pages and their two indexes. Each is keyed by the world's ID, its dimension and its request
 * path, with the response's ETag so the map can ask the server whether it changed. It never
 * holds the map key or any other credential, and never live terrain. It is bounded to `budget`
 * bytes and evicts the least recently used pages first. Opening it for another world, or clear(),
 * removes everything.
 *
 * Every method degrades to doing nothing when IndexedDB is unavailable: in private browsing, with
 * storage disabled or full, or in an older browser. Reads then find nothing and writes are dropped.
 */

/** Bytes of terrain kept for one map address. */
export const terrainStoreBytes = 128 * 1024 * 1024;
const databaseName = "observatory-map-terrain";
const databaseVersion = 1;
// A read refreshes a page's place in the eviction order at most this often.
const touchMillis = 60000;
// Chromium writes values over 64 KB to separate files, which read back slowly while the page is
// busy building terrain. Longer bodies are kept in parts below that size.
const partChars = 60000;
// Bytes counted for an entry beyond its body: its key, validator and bookkeeping.
const entryOverhead = 256;

function promised(request) {
  return new Promise((resolve, reject) => {
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

function finished(transaction) {
  return new Promise((resolve, reject) => {
    transaction.oncomplete = () => resolve(true);
    transaction.onabort = () => reject(transaction.error ?? new Error("Terrain store transaction aborted"));
    transaction.onerror = () => reject(transaction.error);
  });
}

function partKey(key, index) {
  return key + "\u0000" + index;
}

export class TerrainStore {
  /**
   * @param {object} [options]
   * @param {IDBFactory} [options.indexedDB] the browser's IndexedDB, or a stand-in for tests
   * @param {number} [options.budget] bytes kept before the least recently used pages are evicted
   * @param {() => number} [options.clock] wall-clock milliseconds, for the eviction order
   */
  constructor({ indexedDB = globalThis.indexedDB, budget = terrainStoreBytes, clock = () => Date.now() } = {}) {
    this.factory = indexedDB ?? null;
    this.budget = budget;
    this.clock = clock;
    this.database = null;
    this.worldId = null;
    this.opening = null;
    this.waiting = [];
    this.touched = new Map();
    // The paths kept for the open world, so the map knows which pages to read before fetching.
    this.paths = new Set();
  }

  /** Whether a response for `path` is kept for the open world. */
  has(path) {
    return this.ready && this.paths.has(path);
  }

  /** Whether IndexedDB is there to try. A store that failed to open stays unavailable. */
  get supported() {
    return !!this.factory;
  }

  /** Whether the store is open for a world. */
  get ready() {
    return !!this.database && !!this.worldId;
  }

  /**
   * Opens the store for `worldId`, removing terrain kept for any other world. Resolves to whether
   * the store can be used. Opening again for the same world does nothing.
   */
  open(worldId) {
    if (!this.factory || typeof worldId !== "string" || !worldId) return Promise.resolve(false);
    if (this.worldId === worldId && (this.database || this.opening)) return this.opening ?? Promise.resolve(true);
    this.worldId = worldId;
    this.opening = this.connect().then(async database => {
      if (this.worldId !== worldId) return false;
      this.database = database;
      const transaction = database.transaction(["meta", "entries", "bodies"], "readwrite");
      const done = finished(transaction);
      const meta = transaction.objectStore("meta");
      const entries = transaction.objectStore("entries");
      const state = await promised(meta.get("state"));
      if (state?.worldId !== worldId) {
        entries.clear();
        transaction.objectStore("bodies").clear();
        meta.put({ worldId, bytes: 0 }, "state");
        this.paths = new Set();
      } else {
        const prefix = this.key("");
        this.paths = new Set((await promised(entries.getAllKeys())).map(key => key.slice(prefix.length)));
      }
      await done;
      return true;
    }).catch(() => {
      this.unavailable();
      return false;
    }).finally(() => {
      this.opening = null;
      for (const resolve of this.waiting.splice(0)) resolve();
    });
    return this.opening;
  }

  connect() {
    if (this.database) return Promise.resolve(this.database);
    return new Promise((resolve, reject) => {
      let request;
      try {
        request = this.factory.open(databaseName, databaseVersion);
      } catch (error) {
        reject(error);
        return;
      }
      request.onupgradeneeded = () => {
        const database = request.result;
        if (!database.objectStoreNames.contains("meta")) database.createObjectStore("meta");
        if (!database.objectStoreNames.contains("bodies")) database.createObjectStore("bodies");
        if (!database.objectStoreNames.contains("entries")) {
          database.createObjectStore("entries", { keyPath: "key" }).createIndex("usedAt", "usedAt");
        }
      };
      request.onsuccess = () => {
        const database = request.result;
        // Another tab upgrading the database closes this connection; reopening starts afresh.
        database.onversionchange = () => this.unavailable(true);
        resolve(database);
      };
      request.onerror = () => reject(request.error);
      request.onblocked = () => reject(new Error("Terrain store blocked"));
    });
  }

  /** Waits up to `millis` for an open in progress, so the first reads of a visit can use the store. */
  settled(millis) {
    if (!this.opening) return Promise.resolve();
    return new Promise(resolve => {
      this.waiting.push(resolve);
      setTimeout(resolve, millis);
    });
  }

  key(path) {
    return this.worldId + "\n" + path;
  }

  /**
   * The kept response for `path` in `dimension`: `{ etag, body, storedAt }`, or null when there is
   * none or the store is unavailable.
   */
  async read(dimension, path) {
    if (!this.ready) return null;
    const key = this.key(path);
    try {
      const transaction = this.database.transaction(["entries", "bodies"], "readonly");
      const entry = await promised(transaction.objectStore("entries").get(key));
      if (!entry || entry.dimension !== dimension || entry.worldId !== this.worldId) return null;
      const bodies = transaction.objectStore("bodies");
      const parts = await Promise.all(Array.from({ length: entry.parts ?? 0 },
        (_, index) => promised(bodies.get(partKey(key, index)))));
      if (!parts.length || parts.some(part => typeof part !== "string")) return null;
      this.touch(path);
      return { etag: entry.etag, body: parts.join(""), storedAt: entry.storedAt };
    } catch {
      return null;
    }
  }

  /** Moves `path` to the back of the eviction order, at most once a minute. */
  touch(path) {
    if (!this.ready) return;
    const now = this.clock();
    const key = this.key(path);
    if (now - (this.touched.get(key) ?? -Infinity) < touchMillis) return;
    this.touched.set(key, now);
    if (this.touched.size > 4096) this.touched.clear();
    try {
      const transaction = this.database.transaction(["entries"], "readwrite");
      const entries = transaction.objectStore("entries");
      const request = entries.get(key);
      request.onsuccess = () => {
        if (request.result) entries.put({ ...request.result, usedAt: now });
      };
      finished(transaction).catch(() => {});
    } catch {
      // The order only guides eviction; a missed update is harmless.
    }
  }

  /**
   * Keeps `body`, the response for `path` in `dimension` with validator `etag`, evicting the least
   * recently used pages above the budget. Resolves to whether it was kept.
   */
  async write(dimension, path, etag, body) {
    if (!this.ready || typeof etag !== "string" || !etag || typeof body !== "string") return false;
    const worldId = this.worldId;
    const key = this.key(path);
    // Terrain bodies are ASCII JSON, which browsers keep at a byte per character.
    const size = body.length + key.length + etag.length + entryOverhead;
    if (size > this.budget / 4) return false;
    try {
      const transaction = this.database.transaction(["meta", "entries", "bodies"], "readwrite");
      const done = finished(transaction);
      const meta = transaction.objectStore("meta");
      const entries = transaction.objectStore("entries");
      const bodies = transaction.objectStore("bodies");
      const [state, previous] = await Promise.all([promised(meta.get("state")), promised(entries.get(key))]);
      // Another tab may have opened the store for a different world since.
      if (state?.worldId !== worldId) {
        transaction.abort();
        await done.catch(() => {});
        return false;
      }
      const now = this.clock();
      let bytes = (state.bytes ?? 0) - (previous?.bytes ?? 0) + size;
      const parts = Math.max(1, Math.ceil(body.length / partChars));
      for (let index = 0; index < parts; index++) {
        bodies.put(body.slice(index * partChars, (index + 1) * partChars), partKey(key, index));
      }
      for (let index = parts; index < (previous?.parts ?? 0); index++) bodies.delete(partKey(key, index));
      entries.put({ key, worldId, dimension, path, etag, parts, bytes: size, storedAt: now, usedAt: now });
      if (bytes > this.budget) bytes = await this.evict(entries, bodies, key, bytes);
      meta.put({ worldId, bytes }, "state");
      await done;
      this.touched.set(key, now);
      if (this.worldId === worldId) this.paths.add(path);
      return true;
    } catch {
      return false;
    }
  }

  /** Deletes the least recently used entries other than `keep` until `bytes` fit the budget. */
  evict(entries, bodies, keep, bytes) {
    return new Promise((resolve, reject) => {
      const cursor = entries.index("usedAt").openCursor();
      cursor.onsuccess = () => {
        const current = cursor.result;
        if (!current || bytes <= this.budget) {
          resolve(bytes);
          return;
        }
        if (current.value.key !== keep) {
          bytes -= current.value.bytes ?? 0;
          for (let index = 0; index < (current.value.parts ?? 0); index++) bodies.delete(partKey(current.value.key, index));
          current.delete();
          this.paths.delete(current.value.path);
        }
        current.continue();
      };
      cursor.onerror = () => reject(cursor.error);
    });
  }

  /** Bytes and pages kept for the current world, or null when the store is unavailable. */
  async usage() {
    if (!this.ready) return null;
    try {
      const transaction = this.database.transaction(["meta", "entries"], "readonly");
      const [state, count] = await Promise.all([promised(transaction.objectStore("meta").get("state")),
        promised(transaction.objectStore("entries").count())]);
      return { bytes: state?.worldId === this.worldId ? state.bytes ?? 0 : 0, entries: count };
    } catch {
      return null;
    }
  }

  /**
   * Removes all kept terrain, for example when access is revoked or from Settings. The store stays
   * open for the same world, unless `forget` also drops the world, as after lost access.
   */
  async clear(forget = false) {
    const worldId = this.worldId;
    if (forget) this.worldId = null;
    this.touched.clear();
    this.paths = new Set();
    try {
      const database = this.database ?? (this.factory ? await this.connect() : null);
      if (!database) return false;
      this.database = database;
      const transaction = database.transaction(["meta", "entries", "bodies"], "readwrite");
      const done = finished(transaction);
      transaction.objectStore("entries").clear();
      transaction.objectStore("bodies").clear();
      const meta = transaction.objectStore("meta");
      if (forget || !worldId) meta.delete("state");
      else meta.put({ worldId, bytes: 0 }, "state");
      await done;
      return true;
    } catch {
      return false;
    }
  }

  /** Stops using IndexedDB for this tab. With `reopen` a later open() may try again. */
  unavailable(reopen = false) {
    try {
      this.database?.close();
    } catch {
      // Already closed.
    }
    this.database = null;
    if (!reopen) this.factory = null;
    else this.worldId = null;
  }
}
