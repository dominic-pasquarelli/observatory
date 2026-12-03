/**
 * Flight readings for people: headings, signed errors, vertical speed, times and the nearest
 * predicted obstruction conflict, shared by the guidance panel and map labels. Pure.
 */

const toDegrees = 180 / Math.PI;
const toRadians = Math.PI / 180;
const decimal = new Intl.NumberFormat("en-US", { minimumFractionDigits: 1, maximumFractionDigits: 1 });
const whole = new Intl.NumberFormat("en-US", { maximumFractionDigits: 0 });
/** Below this horizontal speed in blocks per second, a ground track is not reported (as the server does). */
export const minimumTrackSpeed = .05;

function finite(value) {
  return Number.isFinite(value);
}

function normalize(degrees) {
  const angle = degrees % 360;
  return angle < 0 ? angle + 360 : angle;
}

function rotate(q, v) {
  // v' = q v q*, expanded for a unit quaternion.
  const tx = 2 * (q.y * v.z - q.z * v.y), ty = 2 * (q.z * v.x - q.x * v.z), tz = 2 * (q.x * v.y - q.y * v.x);
  return { x: v.x + q.w * tx + q.y * tz - q.z * ty, y: v.y + q.w * ty + q.z * tx - q.x * tz,
    z: v.z + q.w * tz + q.x * ty - q.y * tx };
}

/**
 * The bow's compass heading as guidance computes it: the craft-local +Z axis turned clockwise by
 * `bowOffset` degrees and rotated by `orientation`, or the Minecraft `yaw` plus 180° and the offset
 * when the orientation is unknown. Null when neither is known or the bow points straight up or down.
 */
export function noseHeading(orientation, yaw, bowOffset = 0) {
  if (!orientation || !["x", "y", "z", "w"].every(axis => finite(orientation[axis]))) {
    return finite(yaw) ? normalize(yaw + 180 + bowOffset) : null;
  }
  const radians = bowOffset * toRadians;
  const bow = rotate(orientation, { x: -Math.sin(radians), y: 0, z: Math.cos(radians) });
  return Math.hypot(bow.x, bow.z) < 1e-9 ? null : normalize(Math.atan2(bow.x, -bow.z) * toDegrees);
}

/** A compass heading as three digits and a degree sign, such as "087°". */
export function formatHeading(degrees) {
  if (!finite(degrees)) return "—";
  const rounded = Math.round(normalize(degrees)) % 360;
  return String(rounded).padStart(3, "0") + "°";
}

/** A signed value with a word for each side, such as "4.0 b right"; "0.0 b" when centred. */
export function formatSigned(value, unit, positive, negative) {
  if (!finite(value)) return "—";
  const magnitude = decimal.format(Math.abs(value));
  if (magnitude === "0.0") return "0.0" + unit;
  return magnitude + unit + " " + (value > 0 ? positive : negative);
}

/** Vertical speed with an arrow: "↑ 1.2 b/s", "↓ 0.4 b/s" or "Level". */
export function formatVerticalSpeed(value) {
  if (!finite(value)) return "—";
  const magnitude = decimal.format(Math.abs(value));
  if (magnitude === "0.0") return "Level";
  return (value > 0 ? "↑ " : "↓ ") + magnitude + " b/s";
}

/** Seconds to a conflict, in whole seconds below a minute: "8 s", "<1 s", "1 min 5 s". */
export function formatSeconds(seconds) {
  if (!finite(seconds)) return "—";
  if (seconds < 1) return "<1 s";
  const total = Math.round(seconds);
  if (total < 60) return total + " s";
  const rest = total % 60;
  return Math.floor(total / 60) + " min" + (rest ? " " + rest + " s" : "");
}

/**
 * The nearest predicted conflict as text and a state: "danger" when already inside a buffered
 * obstruction, "warning" for a predicted entry, "clear" when the prediction found none, and
 * "unknown" without a prediction.
 */
export function conflictReading(conflicts) {
  if (!conflicts) return { value: "—", state: "unknown", text: "No conflict prediction" };
  const nearest = conflicts.list[0];
  if (!nearest) {
    return { value: "Clear", state: "clear", text: `No conflicts in the next ${whole.format(conflicts.lookaheadSeconds)} s` };
  }
  // The count of further conflicts; "+" marks a list the server truncated.
  const others = conflicts.list.length - 1;
  const extra = others > 0 ? ` (+${others}${conflicts.truncated ? "+" : ""})` : "";
  if (nearest.inside) {
    return { value: "Inside " + nearest.name + extra, state: "danger", text: `Inside the buffer of ${nearest.name}` };
  }
  return { value: nearest.name + " · " + formatSeconds(nearest.secondsToEntry) + extra, state: "warning",
    text: `Predicted conflict with ${nearest.name} in ${formatSeconds(nearest.secondsToEntry)}` };
}
