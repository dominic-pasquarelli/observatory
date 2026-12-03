/**
 * The Trail follow camera (docs/WORLD_MAP.md#follow-an-airship) and the motion estimate behind
 * its flight aids. Pure: no DOM, no rendering, no imports.
 *
 * Trail sits low behind a followed craft's direction of travel and keeps the craft in the lower
 * third of the view, so the space it is flying into fills the screen. Its tilt follows the climb
 * or descent, and its zoom widens with ground speed so about `lookaheadSeconds` of flight ahead
 * stay in view. Every target is low-pass filtered and rate limited against telemetry jitter.
 * With reduced motion, the camera holds still and changes heading or zoom only in discrete
 * steps when the flight has clearly changed.
 *
 * Angles are radians unless a name says degrees. Headings are compass directions: clockwise
 * from north, with X east and Z south, so a camera azimuth equal to the heading looks along it.
 */

const degree = Math.PI / 180;

export const trailSettings = Object.freeze({
  lookaheadSeconds: 12,
  /** Where the craft sits, as a fraction of the view height from the top. */
  craftFraction: 2 / 3,
  baseTilt: 24 * degree,
  minimumTilt: 12 * degree,
  maximumTilt: 60 * degree,
  /** Tilt change per radian of climb angle: climbing looks further ahead, descending looks down. */
  climbTilt: .6,
  /** Blocks of margin ahead of the predicted position at the edge of the view. */
  margin: 24,
  /** Ground speed in blocks per second from which the course, not the nose, sets the heading. */
  trackSpeed: 1,
  headingMillis: 900,
  tiltMillis: 1400,
  zoomMillis: 1100,
  nudgeMillis: 1500,
  maximumTurnRate: 60 * degree,
  maximumZoomRate: Math.log(2),
  /** Reduced motion re-aims only after the course turns this far or the zoom needs this factor. */
  steppedTurn: 25 * degree,
  steppedZoom: 1.5
});

/** `angle` wrapped into -π to π. */
function wrap(angle) {
  return Math.atan2(Math.sin(angle), Math.cos(angle));
}

function clamp(value, minimum, maximum) {
  return Math.min(maximum, Math.max(minimum, value));
}

function finitePoint(point) {
  return !!point && Number.isFinite(point.x) && Number.isFinite(point.y) && Number.isFinite(point.z);
}

/**
 * A smoothed estimate of a craft's motion from per-frame poses and the latest observed velocity.
 * Velocity is low-pass filtered; the turn rate is the filtered rate of change of its course.
 */
export class MotionEstimate {
  constructor({ velocityMillis = 600, turnMillis = 900, maximumTurnRate = 45 * degree } = {}) {
    Object.assign(this, { velocityMillis, turnMillis, maximumTurnRate });
    this.reset();
  }

  reset() {
    this.velocity = null;
    this.position = null;
    this.course = null;
    this.turnRate = 0;
    this.nose = null;
  }

  /**
   * Adds one frame: `marker` has `x`, `y`, `z`, an observed `velocity` in blocks per second (or
   * null) and `yaw` in Minecraft degrees. `elapsed` is the frame time in milliseconds. A marker
   * without a velocity clears the estimate, so the aids never extrapolate an old reading.
   */
  update(marker, elapsed) {
    this.position = finitePoint(marker) ? { x: marker.x, y: marker.y, z: marker.z } : null;
    this.nose = Number.isFinite(marker?.yaw) ? wrap(marker.yaw * degree + Math.PI) : null;
    const observed = marker?.velocity;
    if (!finitePoint(observed) || !this.position) {
      this.velocity = null;
      this.course = null;
      this.turnRate = 0;
      return this;
    }
    const step = this.velocity ? 1 - Math.exp(-Math.max(0, elapsed) / this.velocityMillis) : 1;
    const before = this.velocity ?? observed;
    this.velocity = { x: before.x + (observed.x - before.x) * step, y: before.y + (observed.y - before.y) * step,
      z: before.z + (observed.z - before.z) * step };
    const ground = Math.hypot(this.velocity.x, this.velocity.z);
    const course = ground >= .5 ? Math.atan2(this.velocity.x, -this.velocity.z) : null;
    if (course !== null && this.course !== null && elapsed > 0) {
      const rate = clamp(wrap(course - this.course) / (elapsed / 1000), -this.maximumTurnRate, this.maximumTurnRate);
      this.turnRate += (rate - this.turnRate) * (1 - Math.exp(-elapsed / this.turnMillis));
    } else if (course === null) this.turnRate = 0;
    this.course = course;
    return this;
  }

  /** Whether a velocity is known. */
  get valid() {
    return !!this.velocity && !!this.position;
  }

  get groundSpeed() {
    return this.velocity ? Math.hypot(this.velocity.x, this.velocity.z) : 0;
  }

  get speed() {
    return this.velocity ? Math.hypot(this.velocity.x, this.velocity.y, this.velocity.z) : 0;
  }

  /** The angle of the flight path above the horizon, or 0 while nearly stationary. */
  get climbAngle() {
    if (!this.velocity || this.speed < .5) return 0;
    return Math.atan2(this.velocity.y, Math.max(this.groundSpeed, .5));
  }

  /**
   * Whether the filtered velocity is within `tolerance` blocks per second of `observed` and the
   * turn rate below `turnRate`. The defaults mean nothing drawn from the estimate would still
   * change: below half a degree per second the predicted track is straight.
   */
  settledOn(observed, tolerance = .01, turnRate = .5 * degree) {
    if (!this.velocity || !finitePoint(observed)) return !this.velocity && !finitePoint(observed);
    return Math.hypot(this.velocity.x - observed.x, this.velocity.y - observed.y, this.velocity.z - observed.z) < tolerance
      && Math.abs(this.turnRate) < turnRate;
  }
}

/**
 * The predicted track for the next `seconds`, holding ground speed, vertical speed and turn rate.
 * Returns points with `t` in seconds from now, starting at the current position, or an empty list
 * without a velocity. A slow turn rate below half a degree per second flies straight.
 */
export function predictTrack(motion, seconds, step = .25) {
  if (!motion?.valid) return [];
  const { velocity, position } = motion;
  const ground = Math.hypot(velocity.x, velocity.z);
  let course = ground > 1e-9 ? Math.atan2(velocity.x, -velocity.z) : 0;
  const turn = Math.abs(motion.turnRate) >= .5 * degree ? motion.turnRate : 0;
  let { x, y, z } = position;
  const points = [{ x, y, z, t: 0 }];
  for (let t = step; t <= seconds + 1e-9; t += step) {
    course += turn * step / 2;
    x += Math.sin(course) * ground * step;
    z -= Math.cos(course) * ground * step;
    course += turn * step / 2;
    y += velocity.y * step;
    points.push({ x, y, z, t });
  }
  return points;
}

/** The point straight along the current velocity after `seconds`: where the flight-path vector points. */
export function flightPathPoint(motion, seconds) {
  if (!motion?.valid) return null;
  const { velocity: v, position: p } = motion;
  return { x: p.x + v.x * seconds, y: p.y + v.y * seconds, z: p.z + v.z * seconds };
}

/**
 * How far the view reaches from the craft to the edge ahead, and from the view centre to the
 * craft, in pixels along the direction of travel. In 3D the craft sits at `craftFraction` of the
 * height and travel points up the screen. North-up 2D measures toward the edge along `heading`.
 */
export function viewReach(view, heading, threeD, craftFraction = trailSettings.craftFraction) {
  if (threeD) return { ahead: view.height * craftFraction, lead: view.height * (craftFraction - .5) };
  const sine = Math.abs(Math.sin(heading)), cosine = Math.abs(Math.cos(heading));
  const extent = Math.min(sine > 1e-9 ? view.width / 2 / sine : Infinity, cosine > 1e-9 ? view.height / 2 / cosine : Infinity);
  const lead = extent * (craftFraction - .5) * 2;
  return { ahead: extent + lead, lead };
}

/**
 * The scale (pixels per block) that keeps `seconds` of flight at `groundSpeed`, plus a margin,
 * between the craft and the edge of the view ahead. `rise` is the sine of the camera tilt.
 */
export function lookaheadScale(reach, rise, groundSpeed, seconds = trailSettings.lookaheadSeconds,
  margin = trailSettings.margin) {
  return reach.ahead / (Math.max(rise, .05) * (Math.max(0, groundSpeed) * seconds + margin));
}

/** The camera tilt for a flight path `climbAngle` radians above the horizon, before any manual offset. */
export function trailTilt(climbAngle, settings = trailSettings) {
  return clamp(settings.baseTilt - settings.climbTilt * climbAngle, settings.minimumTilt, settings.maximumTilt);
}

/**
 * The world offset from the craft to the view centre that puts the craft `reach.lead` pixels
 * behind the centre along `heading`.
 */
export function leadOffset(heading, reach, scale, rise) {
  const distance = reach.lead / (scale * Math.max(rise, .05));
  return { x: Math.sin(heading) * distance, z: -Math.cos(heading) * distance };
}

function ease(remaining, elapsed, millis) {
  return remaining * (1 - Math.exp(-Math.max(0, elapsed) / millis));
}

/**
 * The Trail camera's smoothed state for one follow session. `frame()` moves the camera one step
 * toward its targets; `upcomingView()` predicts where the view will be a few seconds ahead.
 */
export class TrailCamera {
  constructor({ reducedMotion = () => false, settings = trailSettings } = {}) {
    this.reducedMotion = reducedMotion;
    this.settings = settings;
    this.motion = new MotionEstimate();
    this.reset();
  }

  /** Forgets the smoothed camera, for a new follow session or another camera mode. */
  reset() {
    this.motion.reset();
    this.usingTrack = false;
    this.applied = null;
    this.headingOffset = 0;
    this.tiltOffset = 0;
    this.lastTarget = null;
  }

  /** The craft's heading for framing: the course when moving, else the nose, else null. */
  heading() {
    const { motion, settings } = this;
    const ground = motion.groundSpeed;
    this.usingTrack = motion.course !== null && (ground >= settings.trackSpeed || this.usingTrack && ground >= settings.trackSpeed / 2);
    return this.usingTrack ? motion.course : motion.nose;
  }

  /**
   * The targets for the current motion: `heading` (or null to keep the current one), `tilt` and
   * `scale`. `framingScale` is the closest framing the user chose; `heightFactor` is Adaptive
   * zoom's height response (1 without it). `tilt` is the camera's current tilt, which sets how
   * much ground the current scale shows.
   */
  target({ view, threeD, framingScale, heightFactor = 1, tilt }) {
    const { motion, settings } = this;
    const course = this.heading();
    const heading = course === null ? null : wrap(course + this.headingOffset);
    const climb = this.reducedMotion() ? 0 : motion.climbAngle;
    const desiredTilt = threeD
      ? clamp(trailTilt(climb, settings) + this.tiltOffset, settings.minimumTilt, settings.maximumTilt) : Math.PI / 2;
    const reach = viewReach(view, heading ?? 0, threeD, settings.craftFraction);
    const rise = threeD ? Math.sin(tilt ?? desiredTilt) : 1;
    const scale = Math.min(framingScale * heightFactor,
      lookaheadScale(reach, rise, motion.groundSpeed, settings.lookaheadSeconds, settings.margin));
    return { heading, tilt: desiredTilt, scale };
  }

  /**
   * Advances the smoothed camera by `elapsed` milliseconds toward the framing of `marker` and
   * returns the camera to apply: `azimuth`, `tilt`, `scale`, the `offset` from the craft to the
   * view centre, the remaining manual `nudge`, and whether another frame is needed (`animating`).
   * `camera` is the current camera, so manual turns and zooms carry over. `nudge` is a manual pan
   * in blocks from the framed position; it eases away. `held` pauses the motion, for example
   * while the user drags. In north-up 2D the azimuth and tilt stay as they are and the camera
   * leads along the course.
   */
  frame({ marker, elapsed, camera, view, threeD, framingScale, heightFactor = 1, held = false, nudge = { x: 0, z: 0 },
    minimumScale = 1e-7, maximumScale = 32 }) {
    const { settings } = this;
    this.motion.update(marker, elapsed);
    const reduced = this.reducedMotion();
    const first = !this.applied;
    const applied = this.applied ??= { heading: threeD ? camera.azimuth : this.heading() ?? 0, tilt: camera.tilt,
      scale: camera.scale, known: false };
    if (threeD) {
      applied.heading = camera.azimuth;
      applied.tilt = camera.tilt;
    }
    applied.scale = camera.scale;
    const target = this.target({ view, threeD, framingScale, heightFactor, tilt: threeD ? camera.tilt : undefined });
    target.scale = clamp(target.scale, minimumScale, maximumScale);
    this.lastTarget = target;
    if (target.heading !== null && !applied.known) {
      applied.known = true;
      // North-up 2D has no camera heading to turn from, so it starts on the course.
      if (!threeD) applied.heading = target.heading;
    }
    let turnLeft = 0, tiltLeft = 0, zoomLeft = 0;
    if (!held) {
      turnLeft = target.heading === null ? 0 : wrap(target.heading - applied.heading);
      tiltLeft = threeD ? target.tilt - applied.tilt : 0;
      zoomLeft = Math.log(target.scale / applied.scale);
      if (reduced) {
        // Hold still, then re-aim in one step once the course or speed has clearly changed, and
        // once more to line up when the flight is steady again.
        const steady = this.motion.settledOn(marker?.velocity, .2, 2 * degree);
        if (first || Math.abs(turnLeft) >= settings.steppedTurn || steady && Math.abs(turnLeft) >= 2 * degree) {
          applied.heading = wrap(applied.heading + turnLeft);
        }
        if (first || Math.abs(zoomLeft) >= Math.log(settings.steppedZoom) || steady && Math.abs(zoomLeft) >= .05) {
          applied.scale *= Math.exp(zoomLeft);
        }
        applied.tilt += tiltLeft;
        turnLeft = tiltLeft = zoomLeft = 0;
      } else {
        const seconds = Math.max(0, elapsed) / 1000;
        const turn = clamp(ease(turnLeft, elapsed, settings.headingMillis),
          -settings.maximumTurnRate * seconds, settings.maximumTurnRate * seconds);
        const zoom = clamp(ease(zoomLeft, elapsed, settings.zoomMillis),
          -settings.maximumZoomRate * seconds, settings.maximumZoomRate * seconds);
        const tilt = ease(tiltLeft, elapsed, settings.tiltMillis);
        applied.heading = wrap(applied.heading + turn);
        applied.tilt += tilt;
        applied.scale *= Math.exp(zoom);
        turnLeft -= turn;
        tiltLeft -= tilt;
        zoomLeft -= zoom;
      }
    }
    applied.scale = clamp(applied.scale, minimumScale, maximumScale);
    const reach = viewReach(view, applied.heading, threeD, settings.craftFraction);
    const offset = threeD || applied.known
      ? leadOffset(applied.heading, reach, applied.scale, threeD ? Math.sin(applied.tilt) : 1) : { x: 0, z: 0 };
    const decay = held ? 1 : reduced ? 0 : Math.exp(-Math.max(0, elapsed) / settings.nudgeMillis);
    const kept = { x: nudge.x * decay, z: nudge.z * decay };
    const nudging = Math.hypot(kept.x, kept.z) * applied.scale > .25;
    if (!nudging && !held) kept.x = kept.z = 0;
    const animating = !held && !reduced && (Math.abs(turnLeft) > .001 || Math.abs(tiltLeft) > .001
      || Math.abs(zoomLeft) > .002 || nudging || !this.motion.settledOn(marker?.velocity));
    return { azimuth: threeD ? applied.heading : camera.azimuth, tilt: threeD ? applied.tilt : camera.tilt,
      scale: applied.scale, offset: { x: offset.x + kept.x, z: offset.z + kept.z }, nudge: kept, animating };
  }

  /** A manual turn or tilt keeps its change as an offset from the framing. */
  adjust(turn = 0, tilt = 0) {
    this.headingOffset = wrap(this.headingOffset + turn);
    this.tiltOffset = clamp(this.tiltOffset + tilt, -48 * degree, 48 * degree);
  }

  /**
   * Where the view is heading next: the view centre, scale, azimuth and tilt `seconds` ahead if
   * the craft holds its speed, climb and turn rate. Null without a known velocity. This is the
   * prefetch hook: terrain loading can request what this view will show before it arrives.
   */
  upcomingView({ seconds = 3, view, threeD, framingScale, heightFactor = 1, camera }) {
    const { motion, settings } = this;
    if (!motion.valid || !view?.width || !view?.height) return null;
    const track = predictTrack(motion, seconds, Math.min(.25, seconds));
    const ahead = track.at(-1);
    const course = motion.course === null ? null : wrap(motion.course + motion.turnRate * seconds);
    const heading = this.usingTrack && course !== null ? wrap(course + this.headingOffset)
      : this.applied?.heading ?? camera?.azimuth ?? 0;
    const tilt = threeD ? this.lastTarget?.tilt ?? camera?.tilt ?? settings.baseTilt : Math.PI / 2;
    const reach = viewReach(view, heading, threeD, settings.craftFraction);
    const scale = Math.min(framingScale * heightFactor,
      lookaheadScale(reach, Math.sin(tilt), motion.groundSpeed, settings.lookaheadSeconds, settings.margin));
    const offset = leadOffset(heading, reach, scale, threeD ? Math.sin(tilt) : 1);
    return { seconds, x: ahead.x + offset.x, y: ahead.y, z: ahead.z + offset.z, scale,
      azimuth: threeD ? heading : camera?.azimuth ?? 0, tilt };
  }
}
