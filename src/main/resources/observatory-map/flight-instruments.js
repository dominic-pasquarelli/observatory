/**
 * The flight instrument readout shown with the Trail camera (docs/WORLD_MAP.md#flight-aids):
 * heading, ground track, altitude, vertical speed, speed, approach errors and the nearest
 * predicted obstruction conflict.
 *
 * `flightReadings()` and the formatters are pure. `FlightInstruments` owns the small panel: it
 * updates text only when a value changes, and announces only a change of conflict through one
 * polite live region, so a screen reader is not read every telemetry sample.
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

/**
 * The instrument rows for a followed craft. `craft` has a position (`x`, `y`, `z`), `velocity`,
 * `orientation` and `yaw`; `guidance` is a ready guidance reading for this craft or null;
 * `conflicts` is `{ list, truncated, lookaheadSeconds }` or null. Approach rows appear only with
 * guidance. Each row has an `id`, a short `label`, a `name` for assistive technology, a `value`
 * and an optional `state`.
 */
export function flightReadings({ craft, guidance = null, conflicts = null, bowOffset = 0 }) {
  if (!craft) return [];
  const velocity = craft.velocity && ["x", "y", "z"].every(axis => finite(craft.velocity[axis])) ? craft.velocity : null;
  const ground = velocity ? Math.hypot(velocity.x, velocity.z) : null;
  const nose = finite(guidance?.noseHeadingDegrees) ? guidance.noseHeadingDegrees
    : noseHeading(craft.orientation, craft.yaw, bowOffset);
  const track = ground !== null && ground >= minimumTrackSpeed ? normalize(Math.atan2(velocity.x, -velocity.z) * toDegrees) : null;
  const rows = [
    { id: "heading", label: "HDG", name: "Nose heading", value: formatHeading(nose) },
    { id: "track", label: "TRK", name: "Ground track", value: formatHeading(track) },
    { id: "altitude", label: "ALT", name: "Altitude", value: finite(craft.y) ? "Y " + decimal.format(craft.y) : "—" },
    { id: "vertical", label: "V/S", name: "Vertical speed", value: formatVerticalSpeed(velocity?.y) },
    { id: "speed", label: "SPD", name: "Speed",
      value: velocity ? decimal.format(Math.hypot(velocity.x, velocity.y, velocity.z)) + " b/s" : "—" }
  ];
  if (guidance) {
    rows.push({ id: "cross-track", label: "XTK", name: "Cross-track", value: formatSigned(guidance.crossTrack, " b", "R", "L") },
      { id: "path", label: "VPE", name: "Vertical path error",
        value: formatSigned(guidance.verticalPathError, " b", "high", "low") });
  }
  const conflict = conflictReading(conflicts);
  rows.push({ id: "conflict", label: "OBS", name: "Nearest conflict", value: conflict.value, state: conflict.state });
  return rows;
}

/**
 * The instrument panel: a titled, collapsible group with a definition list. Pass `null` to
 * `show()` to hide it.
 */
export class FlightInstruments {
  /** @param {HTMLElement} root an empty element to build the panel in */
  constructor(root) {
    this.root = root;
    root.classList.add("flight-instruments");
    root.setAttribute("role", "group");
    root.setAttribute("aria-labelledby", "flight-instruments-title");
    root.hidden = true;
    const header = document.createElement("div");
    header.className = "flight-instruments-header";
    const title = document.createElement("h2");
    title.id = "flight-instruments-title";
    title.textContent = "Instruments";
    this.status = document.createElement("span");
    this.status.className = "flight-instruments-status";
    this.toggle = document.createElement("button");
    this.toggle.type = "button";
    this.toggle.className = "flight-instruments-toggle";
    this.toggle.setAttribute("aria-expanded", "true");
    this.toggle.setAttribute("aria-controls", "flight-instruments-values");
    this.toggle.title = "Hide instruments";
    this.toggle.setAttribute("aria-label", "Hide instruments");
    this.toggle.textContent = "−";
    this.toggle.addEventListener("click", () => this.setExpanded(this.toggle.getAttribute("aria-expanded") !== "true"));
    header.append(title, this.status, this.toggle);
    this.list = document.createElement("dl");
    this.list.id = "flight-instruments-values";
    this.announcer = document.createElement("p");
    this.announcer.className = "visually-hidden";
    this.announcer.setAttribute("aria-live", "polite");
    root.append(header, this.list, this.announcer);
    this.rows = new Map();
    this.announced = "";
  }

  setExpanded(expanded) {
    this.toggle.setAttribute("aria-expanded", String(expanded));
    this.toggle.textContent = expanded ? "−" : "+";
    const label = expanded ? "Hide instruments" : "Show instruments";
    this.toggle.title = label;
    this.toggle.setAttribute("aria-label", label);
    this.list.hidden = !expanded;
  }

  /**
   * Shows `readings` from flightReadings(), or hides the panel for null. `stale` dims the values
   * and says how old they are; `alert` is the conflict sentence to announce when it changes.
   */
  show(readings, { stale = null, alert = "" } = {}) {
    const root = this.root;
    if (!readings) {
      root.hidden = true;
      this.announced = "";
      return;
    }
    root.hidden = false;
    const staleText = stale ? "Last seen " + stale : "";
    if (this.status.textContent !== staleText) this.status.textContent = staleText;
    root.dataset.stale = String(!!stale);
    const wanted = new Set(readings.map(row => row.id));
    for (const [id, row] of this.rows) {
      if (wanted.has(id)) continue;
      row.remove();
      this.rows.delete(id);
    }
    for (const [index, reading] of readings.entries()) {
      let row = this.rows.get(reading.id);
      if (!row) {
        row = document.createElement("div");
        const term = document.createElement("dt");
        const abbreviation = document.createElement("abbr");
        abbreviation.textContent = reading.label;
        abbreviation.title = reading.name;
        term.append(abbreviation);
        row.append(term, document.createElement("dd"));
        this.rows.set(reading.id, row);
      }
      const value = row.lastElementChild;
      if (value.textContent !== reading.value) value.textContent = reading.value;
      if ((row.dataset.state ?? "") !== (reading.state ?? "")) {
        if (reading.state) row.dataset.state = reading.state;
        else delete row.dataset.state;
      }
      if (this.list.children[index] !== row) this.list.insertBefore(row, this.list.children[index] ?? null);
    }
    if (alert !== this.announced) {
      this.announced = alert;
      this.announcer.textContent = alert;
    }
  }
}
