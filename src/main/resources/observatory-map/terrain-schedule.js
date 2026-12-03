/**
 * Terrain request scheduling: where the camera is heading, and which terrain page to load next.
 *
 * The map plans saved terrain pages for a view. While the camera moves, pages planned for the view
 * on screen arrive after it has moved on, so the planner looks at the view the camera is heading
 * for instead:
 *   - a zoom in progress settles at a known destination (ZoomMotion.destination in camera.js),
 *   - a mover that knows its velocity declares a lead, for example the camera following a craft,
 *   - otherwise the camera's own recent velocity predicts drags, keys and other motion.
 * PageLanes then loads the ranked pages through a small fixed number of concurrent requests.
 *
 * Everything here is pure or owns only timers given to it, so it runs and tests without a DOM.
 */

/** How far ahead, in milliseconds, a moving view is predicted. */
export const leadMillis = 650;
// Camera velocity is smoothed over about this long, and treated as still after this long without motion.
const velocitySmoothingMillis = 110;
const stillAfterMillis = 160;
// A single-frame move faster than this is a jump (fit, select, dimension change), not motion.
const jumpBlocksPerSecond = 6000;
// Slower than this is not worth predicting.
const minimumSpeed = 1;
// A prediction never shifts the view further than this fraction of its own size.
const maximumShiftViewports = .8;

/**
 * Tracks the camera's motion and predicts the camera a short time ahead.
 *
 * Call `observe` once per rendered frame with the camera after it moved. A mover that knows its
 * own velocity (in blocks per second) declares it with `lead`, which takes precedence over the
 * observed velocity until it expires or is released.
 */
export class TerrainMotion {
  constructor({ lookahead = leadMillis } = {}) {
    this.lookahead = lookahead;
    this.last = null;
    this.smoothed = { x: 0, z: 0 };
    this.movedAt = -Infinity;
    this.leads = new Map();
  }

  /** Records the camera position at time `now` (milliseconds). */
  observe(camera, now) {
    const last = this.last;
    this.last = { x: camera.x, z: camera.z, at: now };
    if (!last) return;
    const elapsed = now - last.at;
    if (!(elapsed > 0)) return;
    const vx = (camera.x - last.x) / elapsed * 1000, vz = (camera.z - last.z) / elapsed * 1000;
    const speed = Math.hypot(vx, vz);
    if (speed > jumpBlocksPerSecond) {
      this.reset();
      this.last = { x: camera.x, z: camera.z, at: now };
      return;
    }
    if (speed === 0) {
      // A frame without motion: let the estimate lapse once the camera has been still a while.
      if (now - this.movedAt > stillAfterMillis) this.smoothed = { x: 0, z: 0 };
      return;
    }
    // Frames can be far apart while the page is busy; weigh each sample by the time it covers.
    const weight = 1 - Math.exp(-elapsed / velocitySmoothingMillis);
    const stale = now - this.movedAt > stillAfterMillis;
    this.smoothed = stale ? { x: vx, z: vz }
      : { x: this.smoothed.x + (vx - this.smoothed.x) * weight, z: this.smoothed.z + (vz - this.smoothed.z) * weight };
    this.movedAt = now;
  }

  /** Forgets observed motion, for example after the camera jumps or while a zoom moves it. Leads stay. */
  reset() {
    this.smoothed = { x: 0, z: 0 };
    this.movedAt = -Infinity;
    this.last = null;
  }

  /**
   * Declares that the view moves at `velocity` ({ x, z } in blocks per second) from `now` for
   * `duration` milliseconds, under the name `source`. Declaring again replaces that source's lead.
   * `offset` ({ x, z } in blocks) moves the predicted view further, for a camera that trails what it
   * follows: pass the gap from the camera to the followed point so its surroundings load too.
   */
  lead(source, velocity, now, duration = 600, offset = null) {
    if (!velocity || !Number.isFinite(velocity.x) || !Number.isFinite(velocity.z)) {
      this.leads.delete(source);
      return;
    }
    const shift = offset && Number.isFinite(offset.x) && Number.isFinite(offset.z) ? { x: offset.x, z: offset.z } : null;
    this.leads.set(source, { x: velocity.x, z: velocity.z, until: now + duration, offset: shift });
  }

  release(source) {
    this.leads.delete(source);
  }

  /** The fastest lead still in force at `now`, or null. */
  activeLead(now) {
    let lead = null;
    for (const [source, candidate] of this.leads) {
      if (candidate.until <= now) this.leads.delete(source);
      else if (!lead || Math.hypot(candidate.x, candidate.z) > Math.hypot(lead.x, lead.z)) lead = candidate;
    }
    return lead;
  }

  /** The velocity used for prediction at `now`, in blocks per second, or null when still. */
  velocity(now) {
    const observed = now - this.movedAt <= stillAfterMillis ? this.smoothed : null;
    const velocity = this.activeLead(now) ?? observed;
    return velocity && Math.hypot(velocity.x, velocity.z) >= minimumSpeed ? { x: velocity.x, z: velocity.z } : null;
  }

  /**
   * The camera expected `lookahead` milliseconds after `now`, starting from `camera`, or null when
   * the view is not moving. The shift is capped to part of the view, given in CSS pixels.
   */
  predict(camera, view, now) {
    const velocity = this.velocity(now);
    if (!velocity) return null;
    const offset = this.activeLead(now)?.offset;
    return shiftedCamera(offset ? { ...camera, x: camera.x + offset.x, z: camera.z + offset.z } : camera, view,
      velocity, this.lookahead);
  }
}

/** `camera` moved along `velocity` (blocks per second) for `millis`, at most part of a viewport away. */
export function shiftedCamera(camera, view, velocity, millis) {
  let dx = velocity.x * millis / 1000, dz = velocity.z * millis / 1000;
  const limit = maximumShiftViewports * Math.hypot(view.width, view.height) / camera.scale;
  const distance = Math.hypot(dx, dz);
  if (distance > limit) {
    dx *= limit / distance;
    dz *= limit / distance;
  }
  return { ...camera, x: camera.x + dx, z: camera.z + dz };
}

/**
 * Combines page priorities for the view the camera is heading for. Both arguments are page
 * projections (camera.js `pageProjection`): lower values load first, values below
 * `viewportPenalty` are visible, and Infinity is outside the margin.
 *
 * Pages visible now keep their order. Pages that become visible on the way (`ahead` visible) come
 * next, nearest the predicted view first, then the off-screen margin around the current view.
 * Returns a projection of the same shape, so the planner and the cancellation check can use it
 * unchanged.
 */
export function leadingProjection(current, ahead, viewportPenalty) {
  return (x, z, side, lowest, highest, margin, depth = side) => {
    const now = current(x, z, side, lowest, highest, margin, depth);
    if (now < viewportPenalty) return now;
    const later = ahead(x, z, side, lowest, highest, 0, depth);
    if (later < viewportPenalty) return viewportPenalty + later;
    return Number.isFinite(now) ? viewportPenalty + now : Infinity;
  };
}

/**
 * The first page in `scopes` that is due at `now` and not loading in another lane: a page not yet
 * loaded before a refresh of a loaded one. `retryAt(scope)` gives when a page may be asked for;
 * `loading(scope)` whether a lane already has it.
 */
export function nextPage(scopes, { retryAt, loading, loaded, now }) {
  let refresh;
  for (const scope of scopes) {
    if (loading(scope) || retryAt(scope) > now) continue;
    if (!loaded(scope)) return scope;
    refresh ??= scope;
  }
  return refresh;
}

/**
 * Loads pages of one plan through `count` concurrent lanes. `createLane(index)` returns a feed
 * (feed.js `createFeed`) whose cycle claims a page with `claim`. The lanes share the plan, so the
 * server's build workers stay busy instead of each page waiting for the previous one.
 */
export class PageLanes {
  constructor(count, createLane) {
    this.lanes = Array.from({ length: count }, (_, index) => createLane(index));
    this.loading = new Map();
    this.claims = new Map();
  }

  get busy() {
    return this.lanes.some(lane => lane.busy);
  }

  /** Whether `query` is loading in any lane. A lane stopped from elsewhere no longer counts. */
  has(query) {
    const entry = this.loading.get(query);
    if (entry && !entry.lane.busy) this.release(entry.lane, entry.scope);
    return !!entry?.lane.busy;
  }

  /** Records that `lane` is loading `scope`, in place of anything it loaded before. */
  claim(lane, scope) {
    const previous = this.claims.get(lane);
    if (previous !== undefined) this.loading.delete(previous);
    this.claims.set(lane, scope.query);
    this.loading.set(scope.query, { lane, scope });
  }

  release(lane, scope) {
    if (this.loading.get(scope.query)?.lane !== lane) return;
    this.loading.delete(scope.query);
    this.claims.delete(lane);
  }

  /** The pages loading now. */
  scopes() {
    return [...this.loading.keys()].filter(query => this.has(query)).map(query => this.loading.get(query).scope);
  }

  /** Polls every idle lane within `delay` milliseconds. */
  expedite(delay = 0) {
    for (const lane of this.lanes) lane.expedite(delay);
  }

  /** Aborts the lane loading `query`, if any. */
  cancel(query) {
    const entry = this.loading.get(query);
    if (!entry) return;
    this.release(entry.lane, entry.scope);
    entry.lane.stop();
  }

  /** Aborts every lane. */
  stop() {
    for (const lane of this.lanes) lane.stop();
    this.loading.clear();
    this.claims.clear();
  }
}
