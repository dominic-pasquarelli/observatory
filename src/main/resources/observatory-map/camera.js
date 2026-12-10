/**
 * Camera math, zoom motion and camera input for the map.
 *
 * Functions take a `scene`, the view state shared with app.js:
 *   camera        { x, y, z, scale (pixels per block), azimuth, tilt }
 *   view          { width, height, pixelRatio } in CSS pixels
 *   mode          "2d" or "3d": the projection on screen
 *   preferredMode "explore", "2d" or "3d": the user's view choice
 *   followOffset  camera offset from a followed craft, or null
 *   zoomFocus     { x, y, until }: the viewport point being zoomed, or null
 *   overviewScale the scale that fits the whole explored map
 */
import { project3D, unproject3D } from "./relief.js";
import { TrailCamera } from "./trail-camera.js";

export const radiansPerDegree = Math.PI / 180;
export const tiltPresets = [18, 35, 54, 72];
export const defaultTilt = 54 * radiansPerDegree;
export const minimumTilt = 12 * radiansPerDegree;
export const maximumTilt = 82 * radiansPerDegree;
export const overheadTilt = Math.PI / 2;
export const minimumScale = 0.0000001;
export const maximumScale = 32;
const exploreCloseTilt = 27 * radiansPerDegree;
const zoomSettleMillis = 240;
const zoomFocusMillis = 760;

/** Projects a world position to viewport pixels. */
export function screenPoint(scene, x, z, y = scene.camera.y) {
  const { camera, view } = scene;
  if (scene.mode === "3d") return project3D(x, y, z, camera, view);
  return { x: view.width / 2 + (x - camera.x) * camera.scale, y: view.height / 2 + (z - camera.z) * camera.scale };
}

/** Finds the world position under a viewport point, on the plane at `height`. */
export function worldPoint(scene, x, y, height = scene.camera.y) {
  const { camera, view } = scene;
  if (scene.mode === "3d") return unproject3D(x, y, height, camera, view);
  return { x: camera.x + (x - view.width / 2) / camera.scale, y: height, z: camera.z + (y - view.height / 2) / camera.scale };
}

function smoothLogScale(scale, from, to) {
  const t = Math.max(0, Math.min(1, Math.log(scale / from) / Math.log(to / from)));
  return t * t * (3 - 2 * t);
}

/**
 * The Explore pose at `scale`. `threeD` says whether the view belongs in 3D: the overhead map hands
 * over to 3D at a single zoom, while both projections still look straight down, and back a little
 * below it (`threeD` is the hand-over the view had, which is kept a few per cent past the
 * threshold so a view resting there does not swap back and forth). `tilt` eases from overhead to
 * a low angle at close zoom, starting above the hand-over.
 */
export function explorePose(scale, overviewScale, threeD = null) {
  const start = Math.max(.28, overviewScale);
  const blendEnd = Math.max(.57, start * 1.45);
  const close = Math.max(3.75, start * 4);
  const tilt = smoothLogScale(scale, blendEnd, close);
  const handover = Math.sqrt(start * blendEnd);
  const threshold = threeD === null ? handover : threeD ? handover / handoverHysteresis : handover * handoverHysteresis;
  return { threeD: scale >= threshold, tilt: overheadTilt + (exploreCloseTilt - overheadTilt) * tilt };
}

/** How long, in milliseconds, Explore takes to cross-fade between the overhead map and 3D. */
export const handoverMillis = 240;
// How long a hand-over waits for the incoming view's terrain before it fades anyway.
const handoverWaitMillis = 450;
const handoverHysteresis = 1.06;

/**
 * Explore's hand-over between the overhead map and 3D, as a short cross-fade in time rather than a
 * blend tied to the zoom: a view at rest is always wholly one or the other. `mix` is the share of
 * 3D on screen, from 0 to 1. `aim` sets where it should end up; `advance` starts the fade once the
 * incoming view is `ready` to cover the screen, or after a short wait, and moves it along.
 */
export class ExploreSwap {
  constructor() {
    this.mix = 0;
    this.target = 0;
    this.from = 0;
    this.aimedAt = 0;
    this.since = null;
  }

  /** Shows `mix` at once, with no fade: entering Explore, or a view that cannot change. */
  set(mix) {
    this.mix = this.target = this.from = mix;
    this.since = null;
  }

  /** Sets the view the swap ends in, 0 (overhead) or 1 (3D), from time `now`. */
  aim(target, now) {
    if (target === this.target) return;
    this.target = target;
    this.from = this.mix;
    this.aimedAt = now;
    this.since = null;
  }

  /** Whether a hand-over is still waiting or fading. */
  get active() {
    return this.mix !== this.target;
  }

  /**
   * Moves the fade to time `now`. `ready` says whether the incoming view can already cover the
   * screen. With `duration` 0 (reduced motion) the swap completes in one step once it may start.
   * Returns whether it is still active.
   */
  advance(now, ready, duration = handoverMillis, wait = handoverWaitMillis) {
    if (!this.active) return false;
    if (this.since === null) {
      if (!ready && now - this.aimedAt < wait) return true;
      this.since = now;
      this.from = this.mix;
    }
    const progress = duration > 0 ? Math.max(0, Math.min(1, (now - this.since) / duration)) : 1;
    const eased = progress * progress * (3 - 2 * progress);
    this.mix = progress >= 1 ? this.target : this.from + (this.target - this.from) * eased;
    return this.active;
  }
}

/** The compass needle angle, in radians, for the current camera. */
export function northAngle(scene) {
  const { camera } = scene;
  return scene.mode === "3d" ? Math.atan2(-Math.sin(camera.azimuth), Math.cos(camera.azimuth) * Math.sin(camera.tilt)) : 0;
}

/** The scale bar: a power-of-two block length close to 86 pixels, and its width in pixels. */
export function scaleBar(scale) {
  const blocks = 2 ** Math.max(0, Math.floor(Math.log2(86 / scale)));
  return { blocks, width: Math.max(34, blocks * scale) };
}

/** Bounds, in chunk pages of `side` chunks, of the area the viewport can show. */
export function viewportPages(scene, side, lowest, highest, margin) {
  const { camera, view } = scene;
  const tilted = scene.mode === "3d";
  const cosine = tilted ? Math.abs(Math.cos(camera.azimuth)) : 1;
  const sine = tilted ? Math.abs(Math.sin(camera.azimuth)) : 0;
  const halfWidth = (view.width / 2 + margin) / camera.scale;
  const halfHeight = (view.height / 2 + margin) / camera.scale;
  const elevation = Math.max(Math.abs(camera.y - lowest), Math.abs(highest - camera.y));
  const depth = tilted ? (halfHeight + elevation * Math.cos(camera.tilt)) / Math.sin(camera.tilt) : halfHeight;
  // Include a boundary page even if only one of its corners is within the projected view.
  const limitX = cosine * halfWidth + sine * depth + side * 16;
  const limitZ = sine * halfWidth + cosine * depth + side * 16;
  const page = value => Math.floor(value / (16 * side)) * side;
  return { minX: page(camera.x - limitX), maxX: page(camera.x + limitX),
    minZ: page(camera.z - limitZ), maxZ: page(camera.z + limitZ) };
}

/**
 * Returns `(x, z, side, lowest, highest, margin, depth = side) => priority` for a rectangle of
 * `side` by `depth` chunks with its corner at chunk `x`, `z`. Rectangles outside the viewport plus
 * `margin` pixels return Infinity. Lower values are nearer the zoom `focus` (or the viewport
 * centre); any visible rectangle sorts ahead of every off-screen one, even with an off-centre focus.
 */
export function pageProjection(scene, focus) {
  const { camera, view } = scene;
  const tilted = scene.mode === "3d";
  const cosine = tilted ? Math.cos(camera.azimuth) : 1;
  const sine = tilted ? Math.sin(camera.azimuth) : 0;
  const down = tilted ? Math.sin(camera.tilt) : 1;
  const vertical = tilted ? Math.cos(camera.tilt) : 0;
  const focusX = focus ? focus.x - view.width / 2 : 0;
  const focusY = focus ? focus.y - view.height / 2 : 0;
  const viewportPenalty = Math.hypot(view.width, view.height);
  return (x, z, side, lowest, highest, margin, depth = side) => {
    const halfX = side * 8, halfZ = depth * 8;
    const dx = x * 16 + halfX - camera.x, dz = z * 16 + halfZ - camera.z;
    const dy = (highest + lowest) / 2 - camera.y;
    const sx = (cosine * dx + sine * dz) * camera.scale;
    const sy = (down * (cosine * dz - sine * dx) - vertical * dy) * camera.scale;
    const extentX = halfX * Math.abs(cosine) + halfZ * Math.abs(sine);
    const extentY = halfX * Math.abs(sine) + halfZ * Math.abs(cosine);
    const xRadius = extentX * camera.scale;
    const yRadius = (extentY * down + (highest - lowest) / 2 * vertical) * camera.scale;
    const fringe = Math.max(Math.abs(sx) - view.width / 2 - xRadius, Math.abs(sy) - view.height / 2 - yRadius);
    if (fringe > margin) return Infinity;
    const dxToFocus = Math.abs(sx - focusX), dyToFocus = Math.abs(sy - focusY);
    const distanceToPage = Math.hypot(Math.max(0, dxToFocus - xRadius), Math.max(0, dyToFocus - yRadius));
    const distance = distanceToPage + Math.hypot(dxToFocus, dyToFocus) * .1;
    // No off-screen fringe can replace actual visible work, even with an off-centre zoom anchor.
    return Math.min(distance, viewportPenalty) + (fringe > 0 ? viewportPenalty + fringe : 0);
  };
}

/** Moves the camera, keeping any follow offset in step. */
export function translateCamera(scene, dx, dz) {
  const { camera, followOffset } = scene;
  camera.x += dx;
  camera.z += dz;
  if (followOffset) {
    followOffset.x += dx;
    followOffset.z += dz;
  }
}

/** Places the camera on a followed marker plus the follow offset. */
export function followMarker(scene, marker) {
  const { camera, followOffset } = scene;
  camera.x = marker.x + (followOffset?.x ?? 0);
  camera.y = marker.y;
  camera.z = marker.z + (followOffset?.z ?? 0);
}

/** The viewport point of a followed craft, so a projection change can keep it in place. */
export function followedShipPoint(scene) {
  const { camera, followOffset } = scene;
  return followOffset ? screenPoint(scene, camera.x - followOffset.x, camera.z - followOffset.z) : null;
}

export function restoreFollowPoint(scene, point) {
  const position = worldPoint(scene, point.x, point.y);
  const { camera, followOffset } = scene;
  translateCamera(scene, camera.x - followOffset.x - position.x, camera.z - followOffset.z - position.z);
}

/**
 * Computes the camera that frames world `bounds` ({ x0, x1, y0, y1, z0, z1 }; Y may be
 * non-finite). Returns the centre, the scale for the current projection, and the overhead
 * scale used as the Explore overview.
 */
export function fitCamera(scene, { x0, x1, y0, y1, z0, z1 }) {
  const { width, height } = scene.view;
  const center = { x: (x0 + x1) / 2, y: Number.isFinite(y0) ? (y0 + y1) / 2 : scene.camera.y, z: (z0 + z1) / 2 };
  let spanX = x1 - x0, spanY = z1 - z0;
  const fitScale = (x, z) => Math.max(minimumScale, Math.min(8,
    (width - 64) / Math.max(16, x), (height - 64) / Math.max(16, z)));
  const overviewScale = fitScale(spanX, spanY);
  if (scene.mode === "3d" && scene.preferredMode !== "explore") {
    const unitCamera = { ...scene.camera, ...center, scale: 1 };
    let right = 0, down = 0;
    for (const x of [x0, x1]) for (const z of [z0, z1]) {
      for (const y of Number.isFinite(y0) ? [y0, y1] : [center.y]) {
        const point = project3D(x, y, z, unitCamera, scene.view);
        right = Math.max(right, Math.abs(point.x - width / 2));
        down = Math.max(down, Math.abs(point.y - height / 2));
      }
    }
    spanX = right * 2;
    spanY = down * 2;
  }
  return { center, scale: fitScale(spanX, spanY), overviewScale };
}

/**
 * Eased zoom toward a viewport point. The world point under the cursor stays under it while the
 * scale settles, including across the Explore change from overhead to 3D.
 */
export class ZoomMotion {
  /**
   * @param scene shared view state
   * @param {object} hooks
   * @param {(x: number, z: number) => number|null} hooks.heightAt terrain height for the Explore pivot
   * @param {() => void} hooks.relayout re-evaluates the projection after the scale changes
   * @param {() => boolean} hooks.reducedMotion whether to skip the easing
   * @param {(startScale: number) => void} [hooks.settled] a motion ended or was cancelled; receives
   *   the natural log of the scale it started from
   */
  constructor(scene, { heightAt, relayout, reducedMotion, settled = () => {} }) {
    this.scene = scene;
    this.hooks = { heightAt, relayout, reducedMotion, settled };
    this.motion = null;
  }

  get active() {
    return this.motion !== null;
  }

  cancel() {
    this.finish();
    this.scene.zoomFocus = null;
  }

  /** Ends the motion where it is, keeping the zoom focus for terrain planning. */
  finish() {
    const motion = this.motion;
    this.motion = null;
    if (motion) this.hooks.settled(motion.startScale);
  }

  pivotAt(x, y) {
    const { scene } = this;
    const { camera, followOffset } = scene;
    const base = worldPoint(scene, x, y);
    if (followOffset) {
      return { x: base.x - camera.x + followOffset.x, y: base.y - camera.y, z: base.z - camera.z + followOffset.z };
    }
    const height = scene.preferredMode === "explore" ? this.hooks.heightAt(base.x, base.z) : null;
    return height === null ? base : worldPoint(scene, x, y, height);
  }

  /**
   * Adds `factor` to the target scale, anchored at viewport point `x`, `y`. `immediate` applies it
   * without easing, for continuous gestures such as a pinch.
   */
  zoom(factor, x, y, immediate = false) {
    const { scene } = this;
    const now = performance.now();
    const prior = this.motion;
    const target = Math.max(Math.log(minimumScale), Math.min(Math.log(maximumScale),
      (prior?.target ?? Math.log(scene.camera.scale)) + Math.log(factor)));
    const place = prior && Math.hypot(x - prior.x, y - prior.y) < 1
      ? { x: prior.x, y: prior.y, pivot: prior.pivot } : { x, y, pivot: this.pivotAt(x, y) };
    this.motion = { ...place, target, startScale: prior?.startScale ?? Math.log(scene.camera.scale),
      at: now, lastFrame: prior?.lastFrame ?? now };
    scene.zoomFocus = { x: place.x, y: place.y, until: now + zoomFocusMillis };
    // The extra millisecond keeps floating-point rounding from leaving the motion one frame short.
    if (immediate || this.hooks.reducedMotion()) this.advance(now + zoomSettleMillis + 1);
  }

  /**
   * The view this motion settles at, as a copy of the scene with its final camera, or null when
   * no zoom is in progress. `poseAt(scale)` returns the { mode, tilt, azimuth } the view takes at a
   * scale, as Explore changes it while zooming; without it the current projection is kept.
   * Terrain planning uses this to request pages for where a quick zoom is going.
   */
  destination(poseAt = null) {
    const motion = this.motion;
    if (!motion) return null;
    const { scene } = this;
    const { camera, followOffset } = scene;
    const scale = Math.exp(motion.target);
    const pose = poseAt?.(scale) ?? { mode: scene.mode, tilt: camera.tilt, azimuth: camera.azimuth };
    const point = followOffset ? { x: camera.x - followOffset.x + motion.pivot.x, y: camera.y + motion.pivot.y,
      z: camera.z - followOffset.z + motion.pivot.z } : motion.pivot;
    const y = !followOffset && scene.preferredMode === "explore" ? point.y : camera.y;
    const target = { ...scene, mode: pose.mode, camera: { ...camera, scale, tilt: pose.tilt, azimuth: pose.azimuth, y } };
    // The projection is affine, so one correction puts the pivot back under the anchor.
    const anchored = worldPoint(target, motion.x, motion.y, point.y);
    target.camera.x += point.x - anchored.x;
    target.camera.z += point.z - anchored.z;
    return target;
  }

  /** Advances the easing to `now`. Returns true while more frames are needed. */
  advance(now) {
    const motion = this.motion;
    if (!motion) return false;
    const { scene } = this;
    const { camera, followOffset } = scene;
    const current = Math.log(camera.scale);
    const done = now - motion.at >= zoomSettleMillis || Math.abs(motion.target - current) < .001;
    const progress = done ? 1 : 1 - Math.exp(-Math.max(0, now - motion.lastFrame) / 52);
    motion.lastFrame = Math.max(motion.lastFrame, now);
    const point = followOffset ? { x: camera.x - followOffset.x + motion.pivot.x, y: camera.y + motion.pivot.y,
      z: camera.z - followOffset.z + motion.pivot.z } : motion.pivot;
    camera.scale = Math.exp(current + (motion.target - current) * progress);
    if (!followOffset && scene.preferredMode === "explore") camera.y += (point.y - camera.y) * progress;
    this.hooks.relayout();
    const adjusted = worldPoint(scene, motion.x, motion.y, point.y);
    translateCamera(scene, point.x - adjusted.x, point.z - adjusted.z);
    if (done) this.finish();
    return !done;
  }
}

export const followCameraModes = ["fixed", "chase", "orbit", "trail"];
const orbitDegreesPerMillisecond = .0045;
// Trail asks terrain loading for the view this far ahead, in seconds.
const trailLeadSeconds = 3;
const chaseMillis = 420;
const adaptiveZoomMillis = 520;

/** `angle` wrapped into -π to π. */
export function wrapAngle(angle) {
  return Math.atan2(Math.sin(angle), Math.cos(angle));
}

/**
 * The framing of a followed craft (docs/WORLD_MAP.md#follow-an-airship). In the 3D view, Orbit
 * circles the craft and Chase turns the camera behind its course, or its nose when it hovers.
 * Trail (trail-camera.js) sits low behind the course with the craft in the lower third and zooms
 * with speed; in north-up 2D it leads along the course. Adaptive zoom widens the framing as the
 * craft climbs above the ground or speeds up, and works in both views. Each starts from the
 * framing in place when following begins; a manual zoom or turn adjusts that framing rather than
 * fighting it.
 */
export class FollowCamera {
  /**
   * @param scene shared view state
   * @param {object} hooks
   * @param {(x: number, z: number) => number|null} hooks.heightAt terrain height under the craft
   * @param {() => void} hooks.relayout re-evaluates the projection after the scale changes
   * @param {() => boolean} hooks.reducedMotion whether to apply changes without easing
   * @param {(velocity: {x: number, y: number, z: number}|null, now: number, ahead: {x: number, z: number, seconds: number}|null)
   *   => void} [hooks.lead] where the followed view is going, each frame: the craft's velocity in blocks per second
   *   (null when unknown), and for Trail the view centre it expects `seconds` ahead. Terrain loading uses it to
   *   request what the view is about to show.
   */
  constructor(scene, { heightAt, relayout, reducedMotion, lead = () => {} }) {
    this.scene = scene;
    this.hooks = { heightAt, relayout, reducedMotion, lead };
    this.mode = "fixed";
    this.adaptive = false;
    this.session = null;
    this.trail = new TrailCamera({ reducedMotion });
  }

  /** Whether the framing changes by itself while following. */
  get animated() {
    return !!this.session && (this.adaptive || this.mode !== "fixed");
  }

  /** Starts a follow session at the current framing, or ends it when `marker` is null. */
  follow(marker) {
    this.session = marker ? { framingScale: this.scene.camera.scale, startingHeight: marker.y, groundY: null,
      headingOffset: 0, frameAt: null, trailLead: null, heightFactor: 1 } : null;
    this.trail.reset();
  }

  select(mode) {
    if (!followCameraModes.includes(mode)) return false;
    if (mode !== this.mode) this.trail.reset();
    this.mode = mode;
    if (this.session) {
      this.session.headingOffset = 0;
      this.session.trailLead = null;
    }
    return true;
  }

  /** Whether the Trail camera, and with it the flight aids, is framing a followed craft. */
  get trailing() {
    return !!this.session && this.mode === "trail";
  }

  setAdaptive(adaptive) {
    this.adaptive = adaptive;
    if (this.session) this.session.framingScale = this.scene.camera.scale;
  }

  /** A manual zoom that started at log scale `startScale` ended: keep its change in the framing. */
  zoomed(startScale) {
    const session = this.session;
    if (!session) return;
    const adjustment = Math.exp(Math.log(this.scene.camera.scale) - startScale);
    session.framingScale = Math.max(minimumScale, Math.min(maximumScale * 3, session.framingScale * adjustment));
  }

  /** A manual turn by `turn` radians and tilt by `tilt`: Chase and Trail keep them as offsets from the course. */
  turned(turn, tilt = 0) {
    if (this.session && this.mode === "chase") this.session.headingOffset = wrapAngle(this.session.headingOffset + turn);
    if (this.session && this.mode === "trail") this.trail.adjust(turn, tilt);
  }

  /** Adaptive zoom's response to height above the ground: 1 near the surface, down to one third. */
  heightFactor(marker) {
    const session = this.session;
    const ground = this.hooks.heightAt(marker.x, marker.z);
    if (ground !== null) session.groundY = ground;
    const height = marker.y - (session.groundY ?? session.startingHeight);
    return Math.max(1 / 3, 1 / (1 + Math.max(0, height - 10) / 144));
  }

  /**
   * Moves the camera one frame toward the framing for the followed `marker` (with `velocity` in
   * blocks per second and `yaw` in degrees), keeping the craft at the same viewport point.
   * `held` pauses the motion, for example while the user drags or zooms.
   * Returns { moved, animating }: whether the camera changed, and whether another frame is needed.
   */
  advance(marker, now, held = false) {
    const { scene, session } = this;
    const idle = { moved: false, animating: false };
    if (!session) return idle;
    const elapsed = session.frameAt === null ? 16 : Math.max(0, Math.min(75, now - session.frameAt));
    session.frameAt = now;
    if (this.mode === "trail") {
      const framing = this.advanceTrail(marker, elapsed, held);
      this.declareLead(marker, now);
      return framing;
    }
    this.declareLead(marker, now);
    if (held) return idle;
    const { camera } = scene;
    const reduced = this.hooks.reducedMotion();
    const velocity = marker.velocity;
    const speed = velocity ? Math.hypot(velocity.x, velocity.y, velocity.z) : 0;
    const orbiting = scene.mode === "3d" && this.mode === "orbit" && !reduced;
    let turn = 0, remainingTurn = 0;
    if (orbiting) turn = elapsed * orbitDegreesPerMillisecond * radiansPerDegree;
    else if (scene.mode === "3d" && this.mode === "chase") {
      const heading = velocity && Math.hypot(velocity.x, velocity.z) >= .5 ? Math.atan2(velocity.x, -velocity.z)
        : Number.isFinite(marker.yaw) ? marker.yaw * radiansPerDegree + Math.PI : null;
      if (heading !== null) {
        remainingTurn = wrapAngle(heading + session.headingOffset - camera.azimuth);
        turn = remainingTurn * (reduced ? 1 : 1 - Math.exp(-elapsed / chaseMillis));
      }
    }
    let scale = camera.scale, remainingZoom = 0;
    if (this.adaptive) {
      const heightFactor = this.heightFactor(marker);
      const factor = Math.max(1 / 3, 1 / (1 / heightFactor + Math.max(0, speed - .5) / 48));
      const target = Math.max(minimumScale, Math.min(maximumScale, session.framingScale * factor));
      remainingZoom = Math.log(target / scale);
      const progress = reduced || Math.abs(remainingZoom) < .002 ? 1 : 1 - Math.exp(-elapsed / adaptiveZoomMillis);
      scale *= Math.exp(remainingZoom * progress);
    }
    const moved = Math.abs(turn) > .00001 || Math.abs(Math.log(scale / camera.scale)) > .00001;
    if (moved) {
      const point = followedShipPoint(scene);
      if (turn) camera.azimuth = wrapAngle(camera.azimuth + turn);
      camera.scale = scale;
      if (scene.preferredMode === "explore") this.hooks.relayout();
      if (point) restoreFollowPoint(scene, point);
    }
    return { moved, animating: orbiting || Math.abs(remainingTurn - turn) > .001
      || Math.abs(remainingZoom) > .002 && !reduced };
  }

  /**
   * One Trail frame: the smoothed framing from trail-camera.js, applied with the craft held in the
   * lower third. A manual pan since the last frame is passed on as a nudge that eases away;
   * Adaptive zoom contributes only its height response, since Trail zooms with speed itself.
   */
  advanceTrail(marker, elapsed, held) {
    const { scene, session } = this;
    const { camera } = scene;
    const offset = scene.followOffset ?? { x: 0, z: 0 };
    const lead = session.trailLead ?? { x: 0, z: 0 };
    session.heightFactor = this.adaptive ? this.heightFactor(marker) : 1;
    const result = this.trail.frame({ marker, elapsed, camera, view: scene.view, threeD: scene.mode === "3d",
      framingScale: session.framingScale, heightFactor: session.heightFactor, held,
      nudge: { x: offset.x - lead.x, z: offset.z - lead.z }, minimumScale, maximumScale });
    session.trailLead = { x: result.offset.x - result.nudge.x, z: result.offset.z - result.nudge.z };
    const before = { ...camera };
    camera.azimuth = result.azimuth;
    camera.tilt = result.tilt;
    camera.scale = result.scale;
    if (scene.followOffset) {
      scene.followOffset.x = result.offset.x;
      scene.followOffset.z = result.offset.z;
    }
    followMarker(scene, marker);
    const moved = ["x", "z", "scale", "azimuth", "tilt"].some(axis => Math.abs(camera[axis] - before[axis]) > 1e-9);
    return { moved, animating: result.animating };
  }

  /**
   * Tells the `lead` hook where the view is going: the craft's velocity, and for Trail the view it
   * expects `trailLeadSeconds` ahead, which reaches further than the craft's own motion.
   */
  declareLead(marker, now) {
    const velocity = marker.velocity && Number.isFinite(marker.velocity.x) && Number.isFinite(marker.velocity.z)
      ? marker.velocity : null;
    const upcoming = velocity && this.mode === "trail" ? this.upcomingView(trailLeadSeconds) : null;
    this.hooks.lead(velocity, now, upcoming && { x: upcoming.x, z: upcoming.z, seconds: trailLeadSeconds });
  }

  /**
   * Where the Trail view is heading next: its centre, scale, azimuth and tilt `seconds` ahead, or
   * null outside Trail or without a known velocity. This is the hook for terrain prefetch.
   */
  upcomingView(seconds = 3) {
    const { scene, session } = this;
    if (!this.trailing) return null;
    return this.trail.upcomingView({ seconds, view: scene.view, threeD: scene.mode === "3d",
      framingScale: session.framingScale, heightFactor: session.heightFactor, camera: scene.camera });
  }

  /** The follow framing, for restoring after a browser map update. */
  save() {
    const session = this.session;
    return { mode: this.mode, adaptive: this.adaptive, framingScale: session?.framingScale, groundY: session?.groundY,
      startingHeight: session?.startingHeight, headingOffset: session?.headingOffset,
      trailHeadingOffset: this.trail.headingOffset, trailTiltOffset: this.trail.tiltOffset };
  }

  restore(snapshot) {
    if (!snapshot || !followCameraModes.includes(snapshot.mode)) return;
    this.mode = snapshot.mode;
    this.adaptive = snapshot.adaptive === true;
    const session = this.session;
    if (!session) return;
    if (Number.isFinite(snapshot.framingScale)) {
      session.framingScale = Math.max(minimumScale, Math.min(maximumScale * 3, snapshot.framingScale));
    }
    if (Number.isFinite(snapshot.groundY)) session.groundY = Math.max(-32767, Math.min(32767, snapshot.groundY));
    if (Number.isFinite(snapshot.startingHeight)) {
      session.startingHeight = Math.max(-32767, Math.min(32767, snapshot.startingHeight));
    }
    if (Number.isFinite(snapshot.headingOffset)) session.headingOffset = wrapAngle(snapshot.headingOffset);
    if (Number.isFinite(snapshot.trailHeadingOffset) || Number.isFinite(snapshot.trailTiltOffset)) {
      this.trail.adjust(Number.isFinite(snapshot.trailHeadingOffset) ? snapshot.trailHeadingOffset : 0,
        Number.isFinite(snapshot.trailTiltOffset) ? snapshot.trailTiltOffset : 0);
    }
  }
}

/** A released pan's speed falls by a factor of e every this many milliseconds. */
export const glideMillis = 260;
// Pointer motion within this long before release sets the glide; an older stop means no glide.
const releaseWindowMillis = 80;
// Released slower than this, in CSS pixels per second, the map stops where it is.
const minimumGlideSpeed = 90;
// A glide starts no faster than this, so a flick never throws the view far across the world.
const maximumGlideSpeed = 3200;
// A glide ends once it is slower than this.
const stoppedSpeed = 12;

/**
 * The pan velocity, in CSS pixels per second, of a drag released at `now`: the camera's motion
 * over the pointer samples (`{ t, x, y }`, pointer positions in CSS pixels at times in
 * milliseconds) from the last `releaseWindowMillis`. Zero when the pointer had stopped.
 */
export function releaseVelocity(samples, now) {
  const recent = samples.filter(sample => now - sample.t <= releaseWindowMillis);
  if (recent.length < 2) return { x: 0, y: 0 };
  const first = recent[0], last = recent.at(-1);
  const elapsed = Math.max(16, last.t - first.t);
  // The camera pans opposite to the pointer.
  return { x: (first.x - last.x) / elapsed * 1000, y: (first.y - last.y) / elapsed * 1000 };
}

/**
 * A pan that keeps gliding briefly after the pointer is released, slowing exponentially.
 * `advance(now)` returns the viewport pixels to pan by since the previous frame, or null once the
 * glide has ended. The caller does not start a glide while a follow camera frames the view or the
 * reduced-motion preference is set, and stops it on any other camera input.
 */
export class PanMomentum {
  constructor({ decay = glideMillis } = {}) {
    this.decay = decay;
    this.glide = null;
  }

  get active() {
    return this.glide !== null;
  }

  /** Starts gliding at `velocity` ({ x, y } CSS pixels per second). Returns whether it did. */
  start(velocity, now) {
    const speed = Math.hypot(velocity?.x, velocity?.y);
    if (!Number.isFinite(speed) || speed < minimumGlideSpeed) {
      this.glide = null;
      return false;
    }
    const scale = Math.min(1, maximumGlideSpeed / speed);
    this.glide = { x: velocity.x * scale, y: velocity.y * scale, start: now, last: now };
    return true;
  }

  stop() {
    this.glide = null;
  }

  advance(now) {
    const glide = this.glide;
    if (!glide) return null;
    const decay = this.decay;
    const travelled = t => decay / 1000 * (1 - Math.exp(-(t - glide.start) / decay));
    const from = travelled(glide.last), to = travelled(Math.max(glide.last, now));
    glide.last = Math.max(glide.last, now);
    const speed = Math.hypot(glide.x, glide.y) * Math.exp(-(glide.last - glide.start) / decay);
    if (speed < stoppedSpeed) this.glide = null;
    return { dx: glide.x * (to - from), dy: glide.y * (to - from) };
  }
}

const twistThreshold = 10 * radiansPerDegree;
const wheelZoomRate = .002;
const pinchWheelZoomRate = .01;

/** Whether a key press belongs to a text field, list box or other control that uses the keys itself. */
function editingTarget(target) {
  return target instanceof Element
    && (target.closest("input, select, textarea, [contenteditable]:not([contenteditable='false'])") !== null);
}

/**
 * Connects pointer, touch, trackpad and keyboard input to camera actions.
 *
 * One pointer drags to pan, or orbits with the right button or Shift. Two touch pointers pinch to
 * zoom about their midpoint and pan with it, and in 3D a deliberate twist turns the camera.
 * Ctrl+wheel (a trackpad pinch in Chrome, Edge and Firefox) and Safari gesture events zoom the
 * map instead of the page. Keys work anywhere on the page except in text fields and lists.
 *
 * An editor can claim a primary-button pointer-down through `actions.grab` (a handle under the
 * pointer): that pointer then drags the handle instead of the camera, and Shift doesn't orbit. A
 * second finger cancels the claimed drag and pinches as usual. `actions.key` sees each key press
 * outside text fields before the camera keys, including Ctrl and Alt combinations.
 *
 * @param {HTMLCanvasElement} canvas
 * @param {object} actions
 * @param {() => boolean} actions.enabled whether the map has something to move over
 * @param {() => boolean} actions.tilted whether orbiting is available
 * @param {() => void} actions.interrupt stops eased motion before direct manipulation
 * @param {(dx: number, dy: number) => void} actions.pan moves by viewport pixels
 * @param {(factor: number, x?: number, y?: number, immediate?: boolean) => void} actions.zoom
 * @param {(turn: number, tilt?: number) => void} actions.rotate
 * @param {() => void} actions.fit
 * @param {(event: KeyboardEvent) => boolean} actions.escape handles Escape; returns whether it did anything
 * @param {(point: {x: number, y: number}|null) => void} actions.pointer pointer position or null on leave
 * @param {(point: {x: number, y: number}|null) => void} actions.hover hover over a point, or null when dragging or leaving
 * @param {(point: {x: number, y: number}) => void} actions.tap a click without movement
 * @param {() => void} [actions.release] a drag, orbit or pinch ended
 * @param {(velocity: {x: number, y: number}) => void} [actions.fling] a pan drag was released while
 *   moving, at `velocity` viewport pixels per second (see PanMomentum)
 * @param {(point: {x: number, y: number}, event: PointerEvent) => ({
 *   move: (point: {x: number, y: number}, event: PointerEvent) => void,
 *   end: (point: {x: number, y: number}, event: PointerEvent) => void,
 *   cancel: () => void}|null)} [actions.grab] claims a pointer-down, or returns null to let the camera
 *   have it. Once the pointer has moved 4 pixels, `move` follows it and `end` gets the release; a
 *   pointer released without moving is a tap instead, and a cancelled pointer or a second finger
 *   calls `cancel`
 * @param {(event: KeyboardEvent) => boolean} [actions.key] handles a key press first; returns whether it used it
 * @returns {{readonly dragging: boolean}} whether a drag, orbit or pinch is moving the camera
 */
export function bindCameraInput(canvas, actions) {
  const pointers = new Map();
  let drag = null;
  let pinch = null;
  // A pointer-down that actions.grab claimed: it drags an editor handle, not the camera.
  let grab = null;
  let gestureScale = 1;
  const position = event => {
    const rectangle = canvas.getBoundingClientRect();
    return { x: event.clientX - rectangle.left, y: event.clientY - rectangle.top };
  };
  const twoPointers = () => {
    const [a, b] = pointers.values();
    return { center: { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 },
      distance: Math.hypot(b.x - a.x, b.y - a.y), angle: Math.atan2(b.y - a.y, b.x - a.x) };
  };

  canvas.addEventListener("pointerdown", event => {
    if (!actions.enabled() || pointers.has(event.pointerId)) return;
    const point = position(event);
    if (pointers.size === 0) {
      const claimed = event.button === 0 ? actions.grab?.(point, event) : null;
      if (claimed) {
        actions.interrupt();
        pointers.set(event.pointerId, point);
        grab = { ...claimed, id: event.pointerId, start: point, moved: false };
        canvas.setPointerCapture(event.pointerId);
        return;
      }
      const rotate = actions.tilted() && (event.shiftKey || event.button === 2);
      if (event.button !== 0 && !rotate) return;
      actions.interrupt();
      pointers.set(event.pointerId, point);
      drag = { id: event.pointerId, start: point, last: point, moved: false, rotate, samples: [] };
      canvas.setPointerCapture(event.pointerId);
    } else if (pointers.size === 1 && event.pointerType !== "mouse" && !drag?.rotate) {
      // A second finger turns the drag into a pinch; neither finger counts as a tap.
      if (grab) {
        grab.cancel();
        grab = null;
      }
      pointers.set(event.pointerId, point);
      canvas.setPointerCapture(event.pointerId);
      drag = null;
      pinch = { ...twoPointers(), twist: 0, twisting: false };
      canvas.classList.add("dragging");
      actions.hover(null);
    }
  });

  canvas.addEventListener("pointermove", event => {
    const point = position(event);
    if (pointers.has(event.pointerId)) {
      pointers.set(event.pointerId, point);
      if (pinch) {
        const next = twoPointers();
        const dx = pinch.center.x - next.center.x, dy = pinch.center.y - next.center.y;
        if (dx || dy) actions.pan(dx, dy);
        if (pinch.distance > 0 && next.distance > 0 && next.distance !== pinch.distance) {
          actions.zoom(next.distance / pinch.distance, next.center.x, next.center.y, true);
        }
        let turn = next.angle - pinch.angle;
        if (turn > Math.PI) turn -= Math.PI * 2;
        if (turn < -Math.PI) turn += Math.PI * 2;
        pinch.twist += turn;
        // A twist only turns the camera once it is clearly deliberate, so pinching stays steady.
        if (actions.tilted() && (pinch.twisting || Math.abs(pinch.twist) >= twistThreshold)) {
          actions.rotate(pinch.twisting ? -turn : -pinch.twist);
          pinch.twisting = true;
        }
        Object.assign(pinch, { center: next.center, distance: next.distance, angle: next.angle });
      } else if (grab?.id === event.pointerId) {
        if (!grab.moved && Math.hypot(point.x - grab.start.x, point.y - grab.start.y) >= 4) {
          grab.moved = true;
          canvas.classList.add("dragging");
          actions.hover(null);
        }
        if (grab.moved) grab.move(point, event);
      } else if (drag?.id === event.pointerId) {
        if (!drag.moved && Math.hypot(point.x - drag.start.x, point.y - drag.start.y) >= 4) {
          drag.moved = true;
          canvas.classList.add("dragging");
          actions.hover(null);
        }
        if (drag.moved) {
          const dx = drag.last.x - point.x, dy = drag.last.y - point.y;
          if (drag.rotate) actions.rotate(dx * .009, dy * .006);
          else {
            actions.pan(dx, dy);
            drag.samples.push({ t: event.timeStamp, x: point.x, y: point.y });
            if (drag.samples.length > 8) drag.samples.shift();
          }
          drag.last = point;
        }
      }
    } else actions.hover(point);
    actions.pointer(point);
  });

  const endPointer = event => {
    if (!pointers.has(event.pointerId)) return;
    pointers.delete(event.pointerId);
    if (grab?.id === event.pointerId) {
      const ended = grab;
      grab = null;
      canvas.classList.remove("dragging");
      if (event.type === "pointerup" && ended.moved) ended.end(position(event), event);
      else ended.cancel();
      if (event.type === "pointerup" && !ended.moved) actions.tap(position(event));
      return;
    }
    if (pinch) {
      // Lifting one finger of a pinch keeps panning with the other, without a jump or a tap.
      pinch = null;
      const [remaining] = pointers;
      if (remaining) {
        drag = { id: remaining[0], start: remaining[1], last: remaining[1], moved: true, rotate: false, samples: [] };
      }
      else {
        canvas.classList.remove("dragging");
        actions.release?.();
      }
      return;
    }
    const ended = drag;
    drag = null;
    canvas.classList.remove("dragging");
    if (ended?.moved) actions.release?.();
    // A pan let go while still moving glides on; a cancelled or stopped drag does not.
    if (event.type === "pointerup" && ended?.moved && !ended.rotate) {
      const velocity = releaseVelocity(ended.samples, event.timeStamp);
      if (velocity.x || velocity.y) actions.fling?.(velocity);
    }
    if (event.type === "pointerup" && ended && !ended.moved && !ended.rotate) actions.tap(position(event));
  };
  canvas.addEventListener("pointerup", endPointer);
  canvas.addEventListener("pointercancel", endPointer);
  canvas.addEventListener("lostpointercapture", endPointer);
  canvas.addEventListener("contextmenu", event => {
    if (actions.tilted()) event.preventDefault();
  });
  canvas.addEventListener("pointerleave", () => {
    actions.pointer(null);
    actions.hover(null);
  });

  canvas.addEventListener("wheel", event => {
    if (!actions.enabled() || event.metaKey) return;
    // Trackpad pinches arrive as ctrl+wheel with small deltas; zoom the map, not the page.
    event.preventDefault();
    const point = position(event);
    const rect = canvas.getBoundingClientRect();
    const delta = event.deltaY * (event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? rect.height : 1);
    const rate = event.ctrlKey ? pinchWheelZoomRate : wheelZoomRate;
    actions.zoom(Math.exp(Math.max(-1, Math.min(1, -delta * rate))), point.x, point.y, event.ctrlKey);
  }, { passive: false });

  // Safari reports trackpad pinches as non-standard gesture events with a cumulative scale.
  // iOS also sends them alongside touch pointers, which the pinch above already handles.
  canvas.addEventListener("gesturestart", event => {
    event.preventDefault();
    gestureScale = 1;
  });
  canvas.addEventListener("gesturechange", event => {
    event.preventDefault();
    if (!actions.enabled() || pointers.size > 1 || !(event.scale > 0)) return;
    const point = position(event);
    actions.zoom(event.scale / gestureScale, point.x, point.y, true);
    gestureScale = event.scale;
  });
  canvas.addEventListener("gestureend", event => event.preventDefault());

  document.addEventListener("keydown", event => {
    if (event.defaultPrevented) return;
    if (actions.key && event.key !== "Escape" && !editingTarget(event.target) && actions.enabled() && actions.key(event)) {
      event.preventDefault();
      return;
    }
    if (event.ctrlKey || event.metaKey || event.altKey) return;
    if (event.key === "Escape") {
      if (actions.escape(event)) event.preventDefault();
      return;
    }
    if (editingTarget(event.target) || !actions.enabled()) return;
    switch (event.key) {
      case "ArrowLeft": actions.pan(-45, 0); break;
      case "ArrowRight": actions.pan(45, 0); break;
      case "ArrowUp": actions.pan(0, -45); break;
      case "ArrowDown": actions.pan(0, 45); break;
      case "=": case "+": actions.zoom(1.45); break;
      case "-": actions.zoom(1 / 1.45); break;
      case "q": case "Q": actions.rotate(-Math.PI / 4); break;
      case "e": case "E": actions.rotate(Math.PI / 4); break;
      case "f": case "F": actions.fit(); break;
      default: return;
    }
    event.preventDefault();
  });

  return {
    get dragging() {
      return !!pinch || !!drag?.moved;
    },
    /** Whether a claimed pointer is dragging an editor handle. */
    get grabbing() {
      return !!grab?.moved;
    }
  };
}
