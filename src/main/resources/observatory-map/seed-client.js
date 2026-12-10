/**
 * Requests for the seed explorer (seed-explorer.js).
 *
 * They are kept apart from the map's feeds (feed.js), which sign the whole map out on 401: a
 * view-only link that may not open the seed explorer must keep its map. A request carries the
 * management key when this tab holds one and otherwise the map key; a server that shares the seed
 * explorer with view-only links accepts either. If the management key is refused, later requests
 * use the map key instead.
 *
 * At most `concurrency` requests run at once. A queued request asks its `wanted()` before it
 * starts, so a view that has moved on does not spend the server's seed workers on tiles nobody
 * will see.
 */
const maximumRetrySeconds = 30;

export class SeedClient {
  /**
   * @param keys `() => ({ manage, key })`, read for every request.
   * @param onRun called with the new `X-Observatory-Run` when the server starts a new run, after which
   *   cached seed data may describe other worldgen.
   */
  constructor({ keys, concurrency = 3, onRun = () => {} }) {
    this.keys = keys;
    this.concurrency = concurrency;
    this.onRun = onRun;
    this.queue = [];
    this.active = 0;
    this.run = null;
    // The management key the server refused, so a later, different key is tried again.
    this.refused = null;
  }

  /** Whether the management key this tab holds was refused, so requests use the map key. */
  get mapKeyOnly() {
    const { manage = "" } = this.keys();
    return !!manage && manage === this.refused;
  }

  /** Requests queued or running. */
  get busy() {
    return this.active + this.queue.length;
  }

  /** Whether the next request will be made as the map's manager. */
  get asManager() {
    return !!this.keys().manage && !this.mapKeyOnly;
  }

  /**
   * Fetches `path` with query `params`. Resolves, never rejects, to `{ status, data, retryAfter, manager }`:
   * `status` 0 means the request failed on the network or returned unreadable JSON, or, with `skipped`,
   * that it was dropped before it started.
   */
  get(path, params, wanted = () => true) {
    return new Promise(resolve => {
      this.queue.push({ path, params, wanted, resolve });
      this.pump();
    });
  }

  /** Skips every request that has not started. */
  clear() {
    for (const entry of this.queue.splice(0)) entry.resolve({ status: 0, skipped: true });
  }

  pump() {
    while (this.active < this.concurrency && this.queue.length) {
      const entry = this.queue.shift();
      if (!entry.wanted()) {
        entry.resolve({ status: 0, skipped: true });
        continue;
      }
      this.active++;
      this.send(entry)
        .catch(() => ({ status: 0 }))
        .then(entry.resolve)
        .finally(() => {
          this.active--;
          this.pump();
        });
    }
  }

  async send(entry) {
    const { manage = "", key = "" } = this.keys();
    const managing = !!manage && !this.mapKeyOnly;
    const token = managing ? manage : key;
    if (!token) return { status: 401 };
    const response = await fetch(entry.path + "?" + new URLSearchParams(entry.params), {
      headers: { Authorization: "Bearer " + token, Accept: "application/json" },
      cache: "no-store", credentials: "omit"
    });
    const run = response.headers.get("X-Observatory-Run");
    if (run && run !== this.run) {
      const restarted = this.run !== null;
      this.run = run;
      if (restarted) this.onRun(run);
    }
    if (response.status === 401 && managing && key && key !== manage) {
      // A rotated or foreign management key; a server that shares the seed explorer accepts the map key.
      this.refused = manage;
      return this.send(entry);
    }
    if (response.status === 200) {
      try {
        return { status: 200, data: await response.json(), manager: managing };
      } catch {
        return { status: 0 };
      }
    }
    await response.body?.cancel().catch(() => {});
    const seconds = Number(response.headers.get("Retry-After"));
    return { status: response.status,
      retryAfter: Number.isFinite(seconds) && seconds > 0 ? Math.min(seconds, maximumRetrySeconds) : 0 };
  }
}
