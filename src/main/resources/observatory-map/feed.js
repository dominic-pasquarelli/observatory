/**
 * Polling feeds against the Observatory map server.
 *
 * A session holds what every request shares: the map key, the listener run the page is
 * following, access loss and whether the page is hidden. createFeed() owns one polling loop:
 * its timer, the in-flight request and its timeout, conditional requests, run-ID checks,
 * access loss, pausing while hidden, error backoff and fetch priority. A feed supplies only
 * `cycle`, which issues its request through the given handle and applies the result.
 *
 * Results that arrive after a feed was stopped or restarted are discarded: every await on the
 * handle throws an internal signal when the request it belongs to is no longer current.
 */

const superseded = Symbol("superseded request");
const otherRun = Symbol("response from another listener run");

/**
 * @param {object} options
 * @param {string} options.key bearer key for the map
 * @param {() => void} [options.onDenied] called once when the server rejects the key
 * @param {() => boolean} [options.hidden] whether polling should pause
 * @param {typeof fetch} [options.fetch]
 */
export function createSession({
  key, onDenied = () => {}, hidden = () => document.hidden, fetch = (...args) => globalThis.fetch(...args)
}) {
  const feeds = new Set();
  const session = {
    key,
    /** The X-Observatory-Run of the listener whose data is on screen, or null before the first sample. */
    run: null,
    denied: false,
    feeds,
    paused: () => session.denied || hidden(),
    /** Fetches a map path with the bearer key and an optional validator. */
    fetch(path, { signal, etag = null, priority = "auto" } = {}) {
      const headers = { Authorization: "Bearer " + session.key, Accept: "application/json" };
      if (etag) headers["If-None-Match"] = etag;
      return fetch(path, {
        headers, priority, signal,
        redirect: "error", cache: "no-store", referrerPolicy: "no-referrer", credentials: "omit"
      });
    },
    /** Records lost access once: stops every feed, then lets the page clear its data. */
    deny() {
      if (session.denied) return;
      session.denied = true;
      session.stop();
      onDenied();
    },
    /** Stops every feed and aborts its request, for example while the page is hidden. */
    stop() {
      for (const feed of feeds) feed.stop();
    },
    /** Whether any feed in `names` (or any feed at all) has a request in flight. */
    busy(names = null) {
      for (const feed of feeds) if (feed.busy && (!names || names.includes(feed.name))) return true;
      return false;
    }
  };
  return session;
}

/**
 * @param {ReturnType<typeof createSession>} session
 * @param {object} spec
 * @param {string} spec.name
 * @param {(request: FeedRequest) => Promise<number|null|undefined>} spec.cycle issues the request and
 *   applies the result. Returns the delay before the next poll, `undefined` for `interval`, or `null`
 *   to stop until the feed is scheduled again.
 * @param {number | (() => number)} spec.interval delay after a cycle that returns `undefined`
 * @param {number} [spec.timeout] milliseconds before the request is aborted
 * @param {"high"|"low"|"auto"} [spec.priority] fetch priority
 * @param {() => boolean} [spec.wanted] whether the feed should poll right now
 * @param {boolean} [spec.checkRun] ignore responses from a listener run other than `session.run`
 * @param {number} [spec.backoff] the longest error delay, as a multiple of the normal delay
 * @param {(error: unknown) => number|null|undefined} [spec.failed] handles a failed cycle and returns its delay
 */
export function createFeed(session, {
  name, cycle, interval, timeout = 10000, priority = "auto", wanted = () => true,
  checkRun = false, backoff = 1, failed = () => undefined
}) {
  let timer = null;
  let nextAt = 0;
  let controller = null;
  let failures = 0;
  const intervalOf = () => typeof interval === "function" ? interval() : interval;

  const feed = {
    name,
    get busy() { return controller !== null; },
    get scheduled() { return timer !== null; },
    get failures() { return failures; },
    /** Polls after `delay` unless a request or poll is already pending. */
    schedule(delay = 0) {
      if (controller || timer !== null) return;
      nextAt = performance.now() + delay;
      timer = setTimeout(poll, delay);
    },
    /** Polls within `delay`, replacing a later pending poll. Does nothing while a request is in flight. */
    expedite(delay = 0) {
      const at = performance.now() + delay;
      if (controller || timer !== null && nextAt <= at) return;
      clearTimeout(timer);
      nextAt = at;
      timer = setTimeout(poll, delay);
    },
    /** Cancels a pending poll without aborting a request in flight. */
    clearTimer() {
      clearTimeout(timer);
      timer = null;
    },
    /** Cancels a pending poll and aborts the request in flight. */
    stop() {
      feed.clearTimer();
      controller?.abort();
      controller = null;
    },
    /** Starts polling after `delay` if the feed is wanted, otherwise stops it. */
    sync(delay = 0) {
      if (session.paused() || !wanted()) feed.stop();
      else feed.schedule(delay);
    }
  };
  session.feeds.add(feed);

  async function poll() {
    timer = null;
    if (controller || session.paused() || !wanted()) return;
    const own = new AbortController();
    controller = own;
    const expiry = setTimeout(() => own.abort(), timeout);
    const current = () => controller === own;
    const confirm = value => {
      if (!current()) throw superseded;
      return value;
    };
    let settle = null;
    /** @typedef {typeof request} FeedRequest */
    const request = {
      signal: own.signal,
      current,
      /** Fetches `path`; rejects lost access, other listener runs and superseded requests. */
      async fetch(path, etag = null) {
        const response = confirm(await session.fetch(path, { signal: own.signal, etag, priority }));
        if (response.status === 401 || response.status === 403) {
          session.deny();
          throw superseded;
        }
        if (checkRun && session.run !== null) {
          const run = response.headers.get("X-Observatory-Run");
          if (run !== null && run !== session.run) throw otherRun;
        }
        return response;
      },
      async json(response) {
        return confirm(await response.json());
      },
      /** Reads the body as text, or returns null when it exceeds `limit` characters. */
      async text(response, limit = Infinity) {
        const text = confirm(await response.text());
        return text.length > limit ? null : text;
      },
      /** Replaces rescheduling with `callback(delay)`, run only if this request is still current. */
      settle(callback) {
        settle = callback;
      }
    };
    let delay;
    let failure = false;
    try {
      delay = await cycle(request);
      failures = 0;
    } catch (error) {
      if (error !== superseded && current()) {
        if (error !== otherRun) {
          failure = true;
          failures++;
          delay = failed(error);
        }
      }
    } finally {
      clearTimeout(expiry);
      if (current()) {
        controller = null;
        let next = delay === undefined ? intervalOf() : delay;
        if (failure && next !== null) next *= Math.min(2 ** (failures - 1), backoff);
        if (settle) settle(next);
        else if (next !== null) feed.sync(next);
      }
    }
  }

  return feed;
}
