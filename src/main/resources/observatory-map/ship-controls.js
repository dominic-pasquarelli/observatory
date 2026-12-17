/**
 * The ship control panel for the selected airship (docs/SHIP_CONTROL.md). A controller on the ship, such as a
 * CC: Tweaked computer, declares its controls and carries out the commands Observatory relays. Observatory never
 * actuates anything. The panel shows the controller's connection, its status line and readouts, the standard flight
 * intents it offers, the controls it declares, grouped as it groups them, and recent commands. A direction pad drives
 * only while it is held: the panel renews the hold, and the relay ends one that stops being renewed. Every value and status is what the
 * controller reports, not proof of a physical effect. Telemetry stays the source of truth for position.
 *
 * `GET /api/v1/airships/{id}/controls` is a feed on the map's session (feed.js). It polls only while the panel is
 * visible, and faster while commands are pending. Commands are single POSTs with the management key. Each intended
 * command has its own requestId, and a retry reuses it, so the relay never queues one intent twice.
 *
 * The pure helpers are exported for tests: reading the response, grouping the manifest, checking a command against
 * the contract, reducing the command history and choosing the climb and descend steps.
 */
import { createFeed } from "./feed.js";
import { AreaSurvey } from "./area-survey.js";
import { h, setHidden, setText, uniqueId } from "./panel-dom.js";

export const flightIntents = Object.freeze(["flight.vertical", "flight.altitude", "flight.heading", "flight.speed",
  "flight.hold", "flight.stop", "flight.goto", "flight.approach", "flight.land"]);
export const viewOnlyReason = "Open the management link to control this ship.";
export const limits = Object.freeze({ verticalRate: 64, coordinate: 30_000_000, speed: 1024, gates: 32 });
/** Climb and descend steps, in blocks for an altitude target or blocks per second for a vertical rate. */
export const verticalSteps = Object.freeze([-25, -5, -1, 1, 5, 25]);
/** PageUp and PageDown move one step of this size. */
export const keyboardStep = 5;
export const headingStep = 15;
/** The speed slider's span. The number field accepts the contract's full range. */
export const speedSliderMax = 64;

const finalStatuses = new Set(["rejected", "completed", "failed", "expired", "superseded"]);
const relayStatuses = new Set(["queued", "accepted", ...finalStatuses]);
// Statuses of a command that didn't or won't take effect, so it can't be the base of the next step.
const ineffective = new Set(["rejected", "failed", "expired", "superseded", "unsent", "refused"]);
const states = new Set(["connected", "disconnected", "none"]);
const controlTypes = new Set(["toggle", "button", "range", "select", "winch", "pad"]);
/** The directions a pad may offer, with their labels, arrows and place in the pad's grid (row, column). */
export const padDirections = Object.freeze({
  "forward-left": { label: "Forward left", arrow: "↖", cell: [1, 1] },
  forward: { label: "Forward", arrow: "↑", cell: [1, 2] },
  "forward-right": { label: "Forward right", arrow: "↗", cell: [1, 3] },
  left: { label: "Left", arrow: "←", cell: [2, 1] },
  right: { label: "Right", arrow: "→", cell: [2, 3] },
  "reverse-left": { label: "Reverse left", arrow: "↙", cell: [3, 1] },
  reverse: { label: "Reverse", arrow: "↓", cell: [3, 2] },
  "reverse-right": { label: "Reverse right", arrow: "↘", cell: [3, 3] },
  up: { label: "Up", arrow: "⤒", cell: [1, 4] },
  down: { label: "Down", arrow: "⤓", cell: [3, 4] }
});
const tones = new Set(["good", "caution", "alert"]);
const holdLimits = Object.freeze({ min: 500, max: 5000, standard: 1500 });
const motions = new Set(["extending", "retracting", "stopped"]);
const controlIdPattern = /^[a-z0-9][a-z0-9_-]{0,63}$/;
const navigationIdPattern = /^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/;
const uuidPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
// Flight commands after which the controller, not an earlier target, decides altitude, rate, heading and speed.
const flightModes = new Set(["flight.stop", "flight.hold", "flight.goto", "flight.approach", "flight.land"]);
const stepTolerance = 1e-6;
const maximumLocal = 24;
const recentMillis = 15000;
const problemMillis = 8000;
const sendTimeout = 8000;
const number = new Intl.NumberFormat(undefined, { maximumFractionDigits: 2 });
const clock = new Intl.DateTimeFormat(undefined, { timeStyle: "medium" });

const statusText = {
  sending: ["Sending…", "Sending to Observatory"],
  queued: ["Queued", "Waiting for the controller"],
  delivered: ["Delivered", "The controller fetched it and hasn't reported yet"],
  accepted: ["Accepted", "The controller reports that it started"],
  completed: ["Completed", "The controller reports that it finished"],
  rejected: ["Rejected", "The controller won't carry it out"],
  failed: ["Failed", "The controller reports that it failed"],
  expired: ["Expired", "Not acknowledged within 10 seconds"],
  superseded: ["Replaced", "A newer command replaced it before the controller fetched it"],
  unsent: ["Not sent", "Observatory didn't receive it. Retry sends the same request."],
  refused: ["Refused", "Observatory refused it"]
};

/** A single line of 1 to `limit` code points, or null. */
function line(value, limit) {
  if (typeof value !== "string" || !value || /[\u0000-\u001f\u007f-\u009f\u2028\u2029]/.test(value)) return null;
  return [...value].length <= limit ? value : null;
}

const finite = value => typeof value === "number" && Number.isFinite(value);
const optionalTime = value => finite(value) ? value : null;
const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
/** Removes floating-point noise such as 0.30000000000000004. */
const tidy = value => Number(value.toPrecision(12));

export function formatNumber(value) {
  return finite(value) ? number.format(value) : "—";
}

/** "now", "4 s", "3 min" or "2 h". */
export function formatAge(milliseconds) {
  if (!finite(milliseconds)) return "—";
  const seconds = Math.max(0, Math.round(milliseconds / 1000));
  if (seconds < 1) return "now";
  if (seconds < 60) return seconds + " s";
  if (seconds < 3600) return Math.floor(seconds / 60) + " min";
  return Math.floor(seconds / 3600) + " h";
}

function ago(milliseconds) {
  const age = formatAge(milliseconds);
  return age === "now" ? "just now" : age + " ago";
}

/** A new requestId: a random version 4 UUID. */
export function newRequestId(random = globalThis.crypto) {
  if (typeof random?.randomUUID === "function") return random.randomUUID();
  const bytes = random.getRandomValues(new Uint8Array(16));
  bytes[6] = bytes[6] & 0x0f | 0x40;
  bytes[8] = bytes[8] & 0x3f | 0x80;
  const hex = [...bytes].map(byte => byte.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

/** A declared control as the browser uses it, or null when it doesn't follow the contract. */
export function readControl(value) {
  if (!value || typeof value !== "object" || !controlTypes.has(value.type)
      || typeof value.id !== "string" || !controlIdPattern.test(value.id)) return null;
  const label = line(value.label, 48);
  if (!label) return null;
  const control = { id: value.id, type: value.type, label, group: line(value.group, 48), confirm: value.confirm === true,
    description: line(value.description, 160) };
  const bounded = finite(value.min) && finite(value.max) && value.min < value.max;
  switch (value.type) {
    case "toggle":
      return typeof value.value === "boolean" ? { ...control, value: value.value } : null;
    case "button":
      return control;
    case "range": {
      const step = value.step ?? null;
      if (!bounded || !finite(value.value) || step !== null && !(finite(step) && step > 0 && step <= value.max - value.min)) {
        return null;
      }
      return { ...control, min: value.min, max: value.max, step, unit: line(value.unit, 16), value: value.value };
    }
    case "select": {
      const options = [];
      for (const option of Array.isArray(value.options) ? value.options.slice(0, 16) : []) {
        const optionLabel = line(option?.label, 48);
        if (typeof option?.value !== "string" || !controlIdPattern.test(option.value) || !optionLabel
            || options.some(existing => existing.value === option.value)) continue;
        options.push({ value: option.value, label: optionLabel });
      }
      if (options.length < 2) return null;
      return { ...control, options, value: options.some(option => option.value === value.value) ? value.value : null };
    }
    case "winch":
      if (!bounded || !finite(value.value)) return null;
      return { ...control, min: value.min, max: value.max, unit: line(value.unit, 16), value: value.value,
        motion: motions.has(value.motion) ? value.motion : null };
    case "pad": {
      const directions = [...new Set(Array.isArray(value.directions) ? value.directions : [])]
        .filter(direction => Object.hasOwn(padDirections, direction));
      if (!directions.length) return null;
      const holdMillis = Number.isInteger(value.holdMillis) && value.holdMillis >= holdLimits.min
        && value.holdMillis <= holdLimits.max ? value.holdMillis : holdLimits.standard;
      return { ...control, directions, holdMillis, latch: value.latch === true,
        value: directions.includes(value.value) ? value.value : "neutral" };
    }
  }
  return null;
}

/** A display-only value the controller reports, or null when it doesn't follow the contract. */
export function readReadout(value) {
  if (!value || typeof value !== "object" || typeof value.id !== "string" || !controlIdPattern.test(value.id)) return null;
  const label = line(value.label, 48);
  const shown = typeof value.value === "string" ? line(value.value, 48)
    : typeof value.value === "boolean" || finite(value.value) ? value.value : null;
  if (!label || shown === null) return null;
  return { id: value.id, label, group: line(value.group, 48), value: shown, unit: line(value.unit, 16),
    tone: tones.has(value.tone) ? value.tone : null };
}

/** A readout's value as text. */
export function readoutText(readout) {
  if (typeof readout.value === "boolean") return readout.value ? "Yes" : "No";
  if (typeof readout.value === "string") return readout.value;
  return formatNumber(readout.value) + (readout.unit ? " " + readout.unit : "");
}

/** A relayed command with its latest status, or null when it doesn't follow the contract. */
export function readCommand(value) {
  if (!value || typeof value !== "object" || typeof value.commandId !== "string" || !uuidPattern.test(value.commandId)
      || typeof value.requestId !== "string" || !uuidPattern.test(value.requestId) || typeof value.control !== "string"
      || typeof value.action !== "string" || !relayStatuses.has(value.status) || !finite(value.issuedAt)) return null;
  return {
    commandId: value.commandId.toLowerCase(), requestId: value.requestId.toLowerCase(),
    sequence: finite(value.sequence) ? value.sequence : 0, control: value.control, action: value.action,
    value: value.value ?? null, status: value.status, message: line(value.message, 160), issuedAt: value.issuedAt,
    expiresAt: optionalTime(value.expiresAt), fetchedAt: optionalTime(value.fetchedAt),
    acknowledgedAt: optionalTime(value.acknowledgedAt)
  };
}

function readController(value) {
  const label = line(value?.label, 48);
  if (!label || typeof value.id !== "string" || !finite(value.publishedAt) || !finite(value.expiresAt)) return null;
  return { id: value.id, label, acquiredAt: optionalTime(value.acquiredAt), publishedAt: value.publishedAt,
    expiresAt: value.expiresAt, ttlSeconds: finite(value.ttlSeconds) ? value.ttlSeconds : null };
}

/**
 * Reads `GET /api/v1/airships/{id}/controls` for craft `airshipId`. Every standard intent is present, in contract
 * order, and only a connected craft has enabled intents and controls. Returns null for another craft or schema.
 */
export function readControls(data, airshipId) {
  if (data?.schemaVersion !== 1 || typeof data.airshipId !== "string"
      || data.airshipId.toLowerCase() !== airshipId || !states.has(data.state)) return null;
  const connected = data.state === "connected";
  const reported = new Map();
  for (const intent of Array.isArray(data.intents) ? data.intents : []) {
    if (flightIntents.includes(intent?.id) && !reported.has(intent.id)) reported.set(intent.id, intent);
  }
  const intents = new Map(flightIntents.map(id => {
    const intent = reported.get(id);
    const enabled = connected && intent?.enabled === true;
    const reason = enabled ? null : line(intent?.reason, 200)
      ?? (connected ? "The controller does not support this flight intent." : "No controller holds this airship.");
    return [id, { id, enabled, reason }];
  }));
  const offered = new Set(connected && Array.isArray(data.flight) ? data.flight.filter(id => flightIntents.includes(id)) : []);
  const controls = [];
  for (const value of connected && Array.isArray(data.controls) ? data.controls.slice(0, 64) : []) {
    const control = readControl(value);
    if (control && !controls.some(existing => existing.id === control.id)) controls.push(control);
  }
  const history = (Array.isArray(data.history) ? data.history.slice(-64) : []).map(readCommand).filter(Boolean)
    .sort((a, b) => a.sequence - b.sequence).slice(-32);
  return {
    airshipId, state: data.state, dimension: typeof data.dimension === "string" ? data.dimension : null,
    controller: readController(data.controller), intents, offered, controls,
    statusLine: connected ? line(data.status, 160) : null,
    readouts: (connected && Array.isArray(data.readouts) ? data.readouts.slice(0, 32) : []).map(readReadout)
      .filter((readout, index, all) => readout && all.findIndex(other => other?.id === readout.id) === index),
    unavailable: new Map(Object.entries(connected && data.unavailable && typeof data.unavailable === "object"
      ? data.unavailable : {}).map(([id, reason]) => [id, line(reason, 160)]).filter(([, reason]) => reason)),
    pendingCount: Number.isSafeInteger(data.pendingCount) && data.pendingCount >= 0 ? data.pendingCount : 0,
    history, canCommand: data.canCommand === true
  };
}

/**
 * Groups controls by their `group`, in the order each group first appears. Ungrouped controls form a group named
 * "General" when the controller names other groups, and an unnamed one otherwise.
 */
export function groupControls(controls) {
  const groups = new Map();
  for (const control of controls) {
    const name = control.group ?? "";
    if (!groups.has(name)) groups.set(name, []);
    groups.get(name).push(control);
  }
  const named = [...groups.keys()].some(Boolean);
  return [...groups].map(([name, members]) => ({ name: name || (named ? "General" : ""), controls: members }));
}

/** The actions a declared control accepts. */
export function controlActions(control) {
  switch (control.type) {
    case "button": return ["press"];
    case "winch": return ["extend", "retract", "stop", "set"];
    case "pad": return control.latch ? ["hold", "release", "set"] : ["hold", "release"];
    default: return ["set"];
  }
}

function amountProblem(value, min, max, field) {
  if (!finite(value)) return field + " must be a number";
  return value < min || value > max ? `${field} must be between ${min} and ${max}` : null;
}

/** Why a flight intent command breaks the contract, or null when it follows it. */
export function intentProblem(intent, action, value) {
  if (!flightIntents.includes(intent)) return "Unknown flight intent";
  const press = intent === "flight.hold" || intent === "flight.stop";
  if (action !== (press ? "press" : "set")) return "Unsupported action for this control";
  switch (intent) {
    case "flight.vertical": return amountProblem(value, -limits.verticalRate, limits.verticalRate, "Vertical rate");
    case "flight.altitude": return amountProblem(value, -limits.coordinate, limits.coordinate, "Target altitude");
    case "flight.heading":
      return amountProblem(value, 0, 360, "Target heading")
        ?? (value === 360 ? "Target heading must be from 0 up to 360 degrees" : null);
    case "flight.speed": return amountProblem(value, 0, limits.speed, "Target speed");
    case "flight.goto":
      if (typeof value === "string") {
        return controlIdPattern.test(value) ? null : "Waypoint ID must be a lowercase identifier of at most 64 characters";
      }
      if (value && typeof value === "object" && Object.keys(value).sort().join() === "x,y,z") {
        for (const axis of ["x", "y", "z"]) {
          const problem = amountProblem(value[axis], -limits.coordinate, limits.coordinate, "Point " + axis);
          if (problem) return problem;
        }
        return null;
      }
      return "Go to takes a waypoint ID or x, y and z";
    case "flight.approach":
      if (!value || typeof value !== "object" || Object.keys(value).sort().join() !== "approach,gate") {
        return "Approach takes an approach ID and gate";
      }
      if (typeof value.approach !== "string" || value.approach === "draft" || !navigationIdPattern.test(value.approach)) {
        return "Invalid approach ID";
      }
      return Number.isInteger(value.gate) && value.gate >= 0 && value.gate < limits.gates ? null
        : "Starting gate must be between 0 and 31";
    case "flight.land":
      return typeof value === "string" && navigationIdPattern.test(value) ? null : "Land takes a landing zone ID";
    default:
      return value == null ? null : "This action takes no value";
  }
}

/** Why a command for a declared control breaks the contract, or null when it follows it. */
export function controlProblem(control, action, value) {
  if (!controlActions(control).includes(action)) return "Unsupported action for this control";
  switch (control.type) {
    case "toggle": return typeof value === "boolean" ? null : "A toggle is set to true or false";
    case "button": return value == null ? null : "This action takes no value";
    case "range": {
      const problem = amountProblem(value, control.min, control.max, "Range value");
      if (problem || control.step == null) return problem;
      const steps = (value - control.min) / control.step;
      return Math.abs(steps - Math.round(steps)) > stepTolerance ? "Range value must be a whole number of steps from min" : null;
    }
    case "select":
      return control.options.some(option => option.value === value) ? null : "Select value must be one of its options";
    case "winch":
      if (action === "set") return amountProblem(value, control.min, control.max, "Winch length");
      return value == null ? null : "This action takes no value";
    case "pad":
      if (action === "release") return value == null ? null : "This action takes no value";
      return control.directions.includes(value) || action === "set" && value === "neutral" ? null
        : "Pad direction must be one the pad offers";
  }
  return "Unknown control type";
}

/**
 * Why `status` can't take this command now, or null. Checks access, the connection, that the intent is enabled or
 * the control declared, and the action and value. The relay checks navigation references in the craft's dimension.
 */
export function commandProblem(status, control, action, value) {
  if (!status?.canCommand) return viewOnlyReason;
  if (status.state !== "connected") return "No controller holds this airship.";
  if (control.startsWith("flight.")) {
    const intent = status.intents.get(control);
    if (!intent) return "Unknown flight intent";
    return intent.enabled ? intentProblem(control, action, value) : intent.reason;
  }
  const declared = status.controls.find(candidate => candidate.id === control);
  if (!declared) return "The controller does not declare this control.";
  // A release is a stop, so it is sent even while the controller reports the control unavailable.
  const unavailable = action === "release" ? null : status.unavailable?.get(control);
  return unavailable ?? controlProblem(declared, action, value);
}

/** A range value moved to the nearest whole step from `min` within the bounds. */
export function snapRange(control, value) {
  const bounded = clamp(value, control.min, control.max);
  if (control.step == null) return bounded;
  const most = Math.floor((control.max - control.min) / control.step + stepTolerance);
  return tidy(control.min + clamp(Math.round((bounded - control.min) / control.step), 0, most) * control.step);
}

/** A compass heading from 0 up to but not including 360. */
export function normalizeHeading(degrees) {
  const heading = tidy((degrees % 360 + 360) % 360);
  return heading >= 360 ? 0 : heading;
}

/** The status to show: a queued command that the controller has fetched reads as delivered. */
export function displayStatus(entry) {
  return entry.status === "queued" && entry.fetchedAt != null ? "delivered" : entry.status;
}

export function isFinished(status) {
  return finalStatuses.has(status) || status === "unsent" || status === "refused";
}

/**
 * The server-time stamp for this tab's next request. The server-clock estimate moves as Date headers arrive, which
 * can place a later request before an earlier one; stamps from one tab therefore always increase.
 */
export function sendTime(estimate, previous = null) {
  return Number.isFinite(previous) ? Math.max(estimate, previous + 1) : estimate;
}

/**
 * Recent commands for one craft, newest first: the relay's history, plus this tab's own requests that the history
 * doesn't hold, such as one still sending, one Observatory didn't receive or refused, or one older than the history.
 * `local` entries are `{requestId, control, action, value, state, error, command, created}`, where `state` is
 * `sending`, `sent`, `unsent` or `refused`, `command` is the relay's latest copy of a sent one, and `created` is when it
 * was first sent, in the server's epoch milliseconds like `issuedAt`.
 */
export function commandLog(history, local = []) {
  const relayed = new Set(history.map(command => command.requestId));
  const mine = new Map(local.map(entry => [entry.requestId, entry]));
  const entries = history.map(command => ({ ...command, mine: mine.has(command.requestId),
    created: mine.get(command.requestId)?.created ?? null }));
  for (const entry of local) {
    if (relayed.has(entry.requestId)) continue;
    const command = entry.state === "sent" ? entry.command : null;
    entries.push({
      requestId: entry.requestId, commandId: command?.commandId ?? null, sequence: command?.sequence ?? Infinity,
      control: entry.control, action: entry.action, value: entry.value ?? null,
      status: command ? command.status : entry.state === "sent" ? "queued" : entry.state,
      message: command ? command.message : entry.error ?? null, issuedAt: command?.issuedAt ?? null,
      fetchedAt: command?.fetchedAt ?? null, acknowledgedAt: command?.acknowledgedAt ?? null,
      created: entry.created ?? null, mine: true
    });
  }
  // This tab's own requests keep the order it sent them in, since `created` only estimates the server's clock. Other
  // commands use the relay's issue time, and the sequence keeps the relay's order within a millisecond.
  const time = entry => (entry.mine ? entry.created : null) ?? entry.issuedAt ?? entry.created ?? 0;
  return entries.sort((a, b) => time(a) - time(b) || a.sequence - b.sequence).reverse();
}

/**
 * The value of the latest flight command for `intent` that still applies, or null. Newest first, a command that
 * didn't or won't take effect is skipped, and a later stop, hold, go to, approach or landing ends the earlier target.
 * An altitude target and a vertical rate end each other. Commands issued before `since`, when the current controller
 * acquired the craft, belong to an earlier hold that this controller doesn't know about, so they never apply.
 */
export function currentTarget(log, intent, since = -Infinity) {
  for (const entry of log) {
    if ((entry.issuedAt ?? entry.created ?? Infinity) < since) continue;
    if (!entry.control.startsWith("flight.") || ineffective.has(entry.status)) continue;
    if (entry.control === intent) return finite(entry.value) ? { value: entry.value, status: displayStatus(entry) } : null;
    if (flightModes.has(entry.control)) return null;
    if (intent === "flight.altitude" && entry.control === "flight.vertical") return null;
    if (intent === "flight.vertical" && entry.control === "flight.altitude") return null;
  }
  return null;
}

/** When the current controller acquired the craft, or -Infinity when that isn't known. */
export function holdStart(status) {
  return status?.state === "connected" && finite(status.controller?.acquiredAt) ? status.controller.acquiredAt : -Infinity;
}

/**
 * How the climb and descend steps work. With `flight.altitude`, a step sends a target Y that many blocks from the
 * latest altitude target that still applies, or from the telemetry altitude. Without it, or before the altitude is
 * known, a step changes the `flight.vertical` rate by that many blocks per second from the latest rate, or from level.
 * Returns `{mode: "altitude"|"rate", base, source}` or `{mode: null, reason}`.
 */
export function verticalPlan(status, log, altitude) {
  const usable = id => status?.state === "connected" && status.intents.get(id)?.enabled === true;
  const since = holdStart(status);
  if (usable("flight.altitude")) {
    const target = currentTarget(log, "flight.altitude", since);
    if (target) return { mode: "altitude", base: target.value, source: "target" };
    if (finite(altitude)) return { mode: "altitude", base: Math.round(altitude), source: "telemetry" };
  }
  if (usable("flight.vertical")) {
    const target = currentTarget(log, "flight.vertical", since);
    return { mode: "rate", base: target?.value ?? 0, source: target ? "target" : "level" };
  }
  if (usable("flight.altitude")) return { mode: null, reason: "Waiting for the airship's altitude from telemetry." };
  return { mode: null, reason: status?.intents.get("flight.altitude")?.reason ?? "No controller holds this airship." };
}

/** The command value one step from the plan's base, kept within the contract's bounds. */
export function stepValue(plan, step) {
  if (plan.mode === "altitude") return clamp(tidy(plan.base + step), -limits.coordinate, limits.coordinate);
  if (plan.mode === "rate") return clamp(tidy(plan.base + step), -limits.verticalRate, limits.verticalRate);
  return null;
}

/**
 * The navigation references the flight intents can name: shared waypoints saved from the map (the `manual` source,
 * with lowercase IDs), approaches with their gates, and landing zones. Entries that can't be referenced are left out.
 */
export function flightTargets({ waypoints = [], approaches = [], zones = [] } = {}) {
  const byLabel = (a, b) => a.label.localeCompare(b.label);
  const zoneList = (zones ?? []).filter(zone => typeof zone?.id === "string" && navigationIdPattern.test(zone.id)
      && typeof zone.name === "string")
    .map(zone => ({ id: zone.id, label: zone.name })).sort(byLabel);
  return {
    waypoints: waypoints.filter(marker => marker?.source === "manual" && typeof marker.id === "string"
        && controlIdPattern.test(marker.id) && typeof marker.label === "string")
      .map(marker => ({ id: marker.id, label: marker.label })).sort(byLabel),
    approaches: approaches.filter(approach => typeof approach?.id === "string" && approach.id !== "draft"
        && navigationIdPattern.test(approach.id) && typeof approach.name === "string" && Array.isArray(approach.gates)
        && approach.gates.length > 0)
      .map(approach => {
        const zone = zoneList.find(item => item.id === approach.landingZoneId);
        return { id: approach.id, label: approach.name, option: approach.name + (zone ? " → " + zone.label : ""),
          gates: approach.gates.slice(0, limits.gates)
            .map((gate, index) => ({ index, label: `${index + 1} · ${typeof gate?.name === "string" ? gate.name : "Gate"}` })) };
      })
      .sort(byLabel),
    zones: zoneList
  };
}

function signed(value, unit) {
  return (value > 0 ? "+" : value < 0 ? "−" : "") + formatNumber(Math.abs(value)) + unit;
}

/** A short description of a command, such as "Cargo winch → 12 blocks" or "All stop". */
export function describeCommand(entry, { controls = [], targets = flightTargets() } = {}) {
  const value = entry.value;
  switch (entry.control) {
    case "flight.vertical": return value === 0 ? "Level off" : "Vertical rate → " + signed(value, " b/s");
    case "flight.altitude": return "Altitude → Y " + formatNumber(value);
    case "flight.heading": return "Heading → " + formatNumber(value) + "°";
    case "flight.speed": return "Speed → " + formatNumber(value) + " b/s";
    case "flight.hold": return "Hold position";
    case "flight.stop": return "All stop";
    case "flight.goto":
      if (typeof value === "string") return "Go to " + (targets.waypoints.find(item => item.id === value)?.label ?? value);
      return value && typeof value === "object"
        ? `Go to ${formatNumber(value.x)}, ${formatNumber(value.y)}, ${formatNumber(value.z)}` : "Go to";
    case "flight.approach": {
      const approach = targets.approaches.find(item => item.id === value?.approach);
      const gate = approach?.gates[value?.gate]?.label ?? "gate " + (Number(value?.gate) + 1);
      return `Fly ${approach?.label ?? value?.approach ?? "approach"} from ${gate}`;
    }
    case "flight.land": return "Land at " + (targets.zones.find(item => item.id === value)?.label ?? value);
  }
  const control = controls.find(item => item.id === entry.control);
  const label = control?.label ?? entry.control;
  if (entry.action === "press") return "Press " + label;
  if (control?.type === "pad" || entry.action === "hold" || entry.action === "release") {
    const direction = padDirections[value]?.label ?? (value === "neutral" ? "Neutral" : value);
    if (entry.action === "release") return label + ": released";
    return entry.action === "hold" ? `${label}: ${direction} while held` : `${label} → ${direction}`;
  }
  if (entry.action !== "set") return label + ": " + entry.action;
  if (typeof value === "boolean") return label + " → " + (value ? "On" : "Off");
  if (control?.type === "select") return label + " → " + (control.options.find(option => option.value === value)?.label ?? value);
  if (finite(value)) return label + " → " + formatNumber(value) + (control?.unit ? " " + control.unit : "");
  return label + " → " + String(value);
}

/** The reported value of a control, as text. */
export function reportedValue(control) {
  const unit = control.unit ? " " + control.unit : "";
  switch (control.type) {
    case "toggle": return control.value ? "On" : "Off";
    case "range": return formatNumber(control.value) + unit;
    case "select": return control.options.find(option => option.value === control.value)?.label ?? "Unknown";
    case "winch": {
      const motion = control.motion ? " · " + control.motion[0].toUpperCase() + control.motion.slice(1) : "";
      return formatNumber(control.value) + " of " + formatNumber(control.max) + unit + motion;
    }
    case "pad": return padDirections[control.value]?.label ?? "Neutral";
  }
  return "";
}

/**
 * The pad direction for the drive keys held down, or null. W and S are forward and reverse, A and D left and right,
 * R and F up and down. Two keys make a diagonal when the pad offers it; otherwise the key pressed last wins.
 * `keys` lists the held keys, oldest first.
 */
export function keyDirection(keys, directions) {
  const single = { w: "forward", s: "reverse", a: "left", d: "right", r: "up", f: "down" };
  const held = keys.map(key => single[key]).filter(direction => direction && directions.includes(direction));
  if (!held.length) return null;
  const latest = held[held.length - 1];
  const along = held.findLast(direction => direction === "forward" || direction === "reverse");
  const across = held.findLast(direction => direction === "left" || direction === "right");
  const diagonal = along && across ? along + "-" + across : null;
  return diagonal && directions.includes(diagonal) && latest !== "up" && latest !== "down" ? diagonal : latest;
}

function editingTarget(target) {
  return target instanceof Element
    && target.closest("input, select, textarea, [contenteditable]:not([contenteditable='false'])") !== null;
}

const elementId = name => uniqueId("ship-" + name);

function setOptions(select, entries, placeholder, selected) {
  const signature = JSON.stringify([placeholder, entries]);
  if (select.dataset.options !== signature) {
    const options = entries.map(([value, label]) => new Option(label, value));
    if (placeholder) options.unshift(new Option(placeholder, ""));
    select.replaceChildren(...options);
    select.dataset.options = signature;
  }
  const value = entries.some(([candidate]) => candidate === selected) ? selected : "";
  if (select.value !== value) select.value = value;
  return value;
}

function chip(status) {
  const [label, description] = statusText[status] ?? [status, ""];
  return h("span", { className: "ship-chip", dataset: { status }, title: description, text: label });
}

/** The ship control panel. app.js constructs it once and calls `show` whenever the selection or its pose changes. */
export class ShipControls {
  /**
   * @param {HTMLElement} container the panel's element, which this module fills
   * @param {object} options
   * @param options.session the map's feed session
   * @param {() => string} options.managementKey the management key, or ""
   * @param {() => void} options.onKeyLost the server rejected the management key
   * @param [options.navigation] the map's MapNavigation, whose waypoint, approach and zone lists the intents name
   * @param {import("./map-pick.js").MapPick} [options.picker] picks Go to targets and survey areas on the map
   * @param {() => void} [options.invalidated] redraws the map, for what `draw` shows
   * @param {typeof fetch} [options.fetch]
   */
  constructor(container, { session, managementKey, onKeyLost = () => {}, navigation = null, picker = null,
    invalidated = () => {}, fetch = (...args) => globalThis.fetch(...args) }) {
    Object.assign(this, { container, session, managementKey, onKeyLost, navigation, picker, invalidated, fetch });
    this.ship = null;
    this.marker = null;
    this.ready = false;
    this.reduced = false;
    this.status = null;
    this.etag = null;
    this.etagKey = "";
    this.run = null;
    this.clockOffset = 0;
    this.delayed = false;
    this.unavailable = false;
    this.key = managementKey();
    this.local = new Map();
    this.drafts = new Map();
    // Controls seen in this craft's manifests, by ID, so older commands keep readable labels.
    this.known = new Map();
    this.confirming = null;
    this.problem = null;
    this.systemsSignature = "";
    this.historySignature = "";
    this.rows = new Map();
    // The pad hold this tab keeps in force: {control, direction, entry, timer, renewedAt}.
    this.holding = null;
    this.driveKeys = [];
    this.cruise = new Set();
    this.readoutSignature = "";
    this.drawer = container.closest("details");
    this.feed = createFeed(session, {
      name: "shipControls", cycle: request => this.poll(request), interval: () => this.interval(), timeout: 5000,
      backoff: 4, wanted: () => this.visible(), failed: () => {
        this.delayed = true;
        this.render();
      }
    });
    this.areaSurvey = new AreaSurvey(this, picker, invalidated);
    this.build();
    this.drawer?.addEventListener("toggle", () => {
      this.render();
      this.sync(0);
    });
    document.addEventListener("visibilitychange", () => {
      if (document.hidden) this.letGo();
      this.sync(0);
    });
    document.addEventListener("keydown", event => this.keydown(event));
    document.addEventListener("keyup", event => this.keyup(event));
    // A hold must not outlive the pointer or keys that made it.
    globalThis.addEventListener?.("blur", () => this.letGo());
    globalThis.addEventListener?.("pagehide", () => this.letGo());
  }

  /**
   * Shows the panel for craft `id` and its marker, or hides it for null.
   * @param {string|null} id the selected craft's lowercase UUID
   * @param [marker] the displayed marker: `label`, `y`, `velocity` and `live` (whether it has a fresh telemetry pose)
   * @param {object} [context]
   * @param {boolean} [context.ready] whether the world is live
   * @param {boolean} [context.reduced] whether live updates are reduced
   */
  show(id, marker = null, { ready = false, reduced = false } = {}) {
    const changed = (id ?? null) !== this.ship;
    const key = this.managementKey();
    this.ship = id ?? null;
    this.marker = id ? marker : null;
    this.ready = ready;
    this.reduced = reduced;
    if (changed) {
      this.letGo();
      this.cruise.clear();
      this.feed.stop();
      Object.assign(this, { status: null, etag: null, delayed: false, unavailable: false, confirming: null, problem: null });
      this.drafts.clear();
      this.known.clear();
      if (this.picker?.active(this)) this.picker.stop();
      for (const axis of ["X", "Y", "Z"]) this.ui["point" + axis + "Input"].value = "";
      this.areaSurvey.select(this.ship);
      this.invalidated();
    }
    if (key !== this.key) {
      // The read uses the management key when there is one, so its access changes with it.
      this.key = key;
      this.etag = null;
      this.feed.stop();
    }
    if (this.session.denied) this.status = null;
    setHidden(this.container, !this.ship || this.session.denied);
    this.render();
    this.sync(changed ? 0 : this.interval());
  }

  /** Whether the panel is on screen: a craft is selected, the world is live, the drawer is open and the page shown. */
  visible() {
    return !!this.ship && this.ready && !this.container.hidden && (this.drawer?.open ?? true) && !this.unavailable
      && !this.session.paused();
  }

  sync(delay) {
    this.feed.sync(delay);
    this.areaSurvey.sync(delay);
  }

  interval() {
    const pending = (this.status?.pendingCount ?? 0) > 0
      || [...this.local.values()].some(entry => entry.ship === this.ship && !isFinished(this.entryStatus(entry)));
    if (pending) return this.reduced ? 1000 : 500;
    return this.reduced ? 4000 : 2000;
  }

  commandable() {
    return this.status?.state === "connected" && this.status.canCommand && !!this.managementKey();
  }

  usable(intent) {
    return this.commandable() && this.status.intents.get(intent)?.enabled === true;
  }

  serverNow() {
    return Date.now() + this.clockOffset;
  }

  observeClock(date) {
    // The Date header has one-second resolution, so its midpoint is the closest estimate of the server's clock.
    const sent = Date.parse(date ?? "");
    if (Number.isFinite(sent)) this.clockOffset = sent + 500 - Date.now();
  }

  entryStatus(entry) {
    if (entry.state !== "sent") return entry.state;
    return entry.command ? displayStatus(entry.command) : "queued";
  }

  charts() {
    const state = this.navigation?.state ?? {};
    return flightTargets({ waypoints: state.markers ?? [], approaches: state.approaches ?? [], zones: state.zones ?? [] });
  }

  /** Whether the Navigation drawer's list `name` has loaded. It refreshes while an airship is selected. */
  chartsLoaded(name) {
    return this.navigation?.lists?.[name]?.status === 200;
  }

  async poll(request) {
    const ship = this.ship;
    const manage = this.managementKey();
    const token = manage || this.session.key;
    const etagKey = token + "\n" + ship;
    const headers = { Authorization: "Bearer " + token, Accept: "application/json" };
    if (this.etag && this.etagKey === etagKey) headers["If-None-Match"] = this.etag;
    const response = await this.fetch("/api/v1/airships/" + ship + "/controls", {
      headers, signal: request.signal, cache: "no-store", credentials: "omit", redirect: "error", referrerPolicy: "no-referrer"
    });
    if (!request.current() || this.ship !== ship) return null;
    if (response.status === 401 || response.status === 403) {
      if (!manage) {
        this.session.deny();
        return null;
      }
      // Read again with the map key; the panel becomes view-only.
      this.onKeyLost();
      this.etag = null;
      return 0;
    }
    const run = response.headers.get("X-Observatory-Run");
    if (run && this.session.run && run !== this.session.run) return undefined;
    this.observeClock(response.headers.get("Date"));
    if (response.status === 404) {
      this.unavailable = true;
      this.render();
      return null;
    }
    if (response.status !== 304) {
      if (!response.ok) throw new Error("Ship controls returned HTTP " + response.status);
      const data = await response.json();
      if (!request.current() || this.ship !== ship) return null;
      const status = readControls(data, ship);
      if (!status) throw new Error("Malformed ship controls");
      if (run && this.run && run !== this.run) this.forgetSent();
      this.run = run ?? this.run;
      this.status = status;
      // Commands keep their control's label after the controller disconnects or drops it from its manifest.
      for (const control of status.controls) this.known.set(control.id, control);
      while (this.known.size > 128) this.known.delete(this.known.keys().next().value);
      this.etag = response.headers.get("ETag");
      this.etagKey = etagKey;
      this.reconcile();
    }
    this.delayed = false;
    this.render();
    return undefined;
  }

  /** Copies the relay's latest status onto this tab's commands and announces their changes. */
  reconcile() {
    const history = new Map(this.status.history.map(command => [command.requestId, command]));
    for (const entry of this.local.values()) {
      if (entry.ship !== this.ship) continue;
      const command = history.get(entry.requestId);
      if (!command) continue;
      // A request whose response was lost still reached the relay.
      if (entry.state !== "sent") Object.assign(entry, { state: "sent", error: null });
      entry.command = command;
      this.announceChange(entry);
    }
  }

  /** Commands from a previous listener run are gone from the relay; drop this tab's copies. */
  forgetSent() {
    for (const [requestId, entry] of this.local) if (entry.state === "sent") this.local.delete(requestId);
  }

  log() {
    const local = [...this.local.values()].filter(entry => entry.ship === this.ship);
    return commandLog(this.status?.history ?? [], local);
  }

  /**
   * Sends one intended command. Problems the contract defines are reported here before anything is sent.
   * @returns {boolean} whether the command was sent
   */
  send(control, action, value = null) {
    const problem = this.managementKey() ? commandProblem(this.status, control, action, value) : viewOnlyReason;
    if (problem) {
      this.reportProblem(control, problem);
      return false;
    }
    if (this.problem?.control === control) this.problem = null;
    const created = sendTime(this.serverNow(), this.lastCreated);
    this.lastCreated = created;
    const entry = { requestId: newRequestId(), ship: this.ship, control, action, value, state: "sending", error: null,
      command: null, created, announced: null };
    this.local.set(entry.requestId, entry);
    this.trimLocal();
    this.sent = entry;
    this.post(entry);
    return true;
  }

  /**
   * Starts driving pad `control` in `direction` and keeps the hold in force until `endHold`. A hold already running
   * in another direction is replaced; the relay ends the earlier one.
   */
  startHold(control, direction) {
    if (this.holding?.control === control && this.holding.direction === direction) return;
    this.stopRenewing();
    const pad = this.status?.controls.find(candidate => candidate.id === control);
    if (!pad || !this.send(control, "hold", direction)) return;
    const holding = { control, direction, entry: this.sent, renewedAt: Date.now(), holdMillis: pad.holdMillis };
    holding.timer = setInterval(() => this.renewHold(holding), Math.max(150, Math.floor(pad.holdMillis / 3)));
    this.holding = holding;
    this.render();
  }

  stopRenewing() {
    if (!this.holding) return null;
    const holding = this.holding;
    clearInterval(holding.timer);
    this.holding = null;
    return holding;
  }

  /** Ends the hold on `control` and tells the controller to stop. */
  endHold(control = this.holding?.control) {
    const holding = this.holding?.control === control ? this.stopRenewing() : null;
    if (!holding) return;
    // The release is sent even when the hold itself never arrived, so a stop is never skipped.
    this.send(holding.control, "release");
    this.render();
  }

  /** Releases every key and any hold, as when the window loses focus. */
  letGo() {
    this.driveKeys = [];
    this.endHold();
  }

  /** Repeats the hold's request, which keeps it in force on the relay. Stops when the relay or controller ended it. */
  async renewHold(holding) {
    const entry = holding.entry;
    if (this.holding !== holding || entry.state === "sending") return;
    const lost = message => {
      if (this.holding !== holding) return;
      this.stopRenewing();
      this.driveKeys = [];
      if (message) this.reportProblem(holding.control, message);
      else this.render();
    };
    if (entry.state !== "sent" || isFinished(this.entryStatus(entry))) {
      lost(entry.state === "sent" ? entry.command?.message ?? "The controller ended the hold." : entry.error);
      return;
    }
    const abort = new AbortController();
    const timeout = setTimeout(() => abort.abort(), holding.holdMillis);
    try {
      const response = await this.fetch("/api/v1/airships/" + entry.ship + "/commands", {
        method: "POST", signal: abort.signal, cache: "no-store", credentials: "omit", redirect: "error",
        referrerPolicy: "no-referrer",
        headers: { Authorization: "Bearer " + this.managementKey(), "Content-Type": "application/json",
          Accept: "application/json" },
        body: JSON.stringify({ control: entry.control, action: entry.action, value: entry.value,
          requestId: entry.requestId })
      });
      if (!response.ok) throw new Error("HTTP " + response.status);
      const command = readCommand(await response.json());
      if (!command || command.requestId !== entry.requestId) throw new Error("Unexpected command response");
      entry.command = command;
      holding.renewedAt = Date.now();
      if (isFinished(command.status)) lost(command.message ?? "The controller ended the hold.");
    } catch {
      // The relay ends a hold nobody renews, so the ship has stopped by the time this is shown.
      if (Date.now() - holding.renewedAt > holding.holdMillis) lost("Lost contact with Observatory, so the hold ended.");
    } finally {
      clearTimeout(timeout);
    }
  }

  /** The first pad the controller declares, which the drive keys operate. */
  keyPad() {
    return this.status?.controls.find(control => control.type === "pad") ?? null;
  }

  /** Applies the held drive keys to the pad: hold the direction they make, or let go. */
  applyDriveKeys() {
    const pad = this.keyPad();
    if (!pad) return;
    const direction = keyDirection(this.driveKeys, pad.directions);
    if (this.cruise.has(pad.id)) {
      if (direction) this.request(pad.id, "set", direction, `Cruise ${padDirections[direction].label.toLowerCase()}?`, "Cruise");
    } else if (direction) this.startHold(pad.id, direction);
    else this.endHold(pad.id);
  }

  keyup(event) {
    const key = event.key.length === 1 ? event.key.toLowerCase() : event.key;
    if (!this.driveKeys.includes(key)) return;
    this.driveKeys = this.driveKeys.filter(held => held !== key);
    if (!this.cruise.has(this.keyPad()?.id)) this.applyDriveKeys();
  }

  /** Stops the pad: ends a hold, and clears a latched direction. */
  neutral(pad) {
    this.driveKeys = [];
    if (this.holding?.control === pad.id) this.endHold(pad.id);
    else if (pad.latch) this.send(pad.id, "set", "neutral");
    else this.send(pad.id, "release");
  }

  /** Sends a request that Observatory didn't receive again, with the same requestId. */
  retry(requestId) {
    const entry = this.local.get(requestId);
    if (!entry || entry.state !== "unsent" || entry.ship !== this.ship || !this.commandable()) return;
    entry.announced = null;
    this.post(entry);
  }

  trimLocal() {
    for (const [requestId, entry] of this.local) {
      if (this.local.size <= maximumLocal) break;
      if (isFinished(this.entryStatus(entry))) this.local.delete(requestId);
    }
  }

  async post(entry) {
    const key = this.managementKey();
    entry.state = "sending";
    entry.error = null;
    this.render();
    const abort = new AbortController();
    const timeout = setTimeout(() => abort.abort(), sendTimeout);
    try {
      const response = await this.fetch("/api/v1/airships/" + entry.ship + "/commands", {
        method: "POST", signal: abort.signal, cache: "no-store", credentials: "omit", redirect: "error",
        referrerPolicy: "no-referrer",
        headers: { Authorization: "Bearer " + key, "Content-Type": "application/json", Accept: "application/json" },
        body: JSON.stringify({ control: entry.control, action: entry.action, value: entry.value,
          requestId: entry.requestId })
      });
      if (response.ok) {
        const command = readCommand(await response.json());
        if (!command || command.requestId !== entry.requestId) throw new Error("Unexpected command response");
        Object.assign(entry, { state: "sent", command });
      } else if (response.status === 401 || response.status === 403) {
        Object.assign(entry, { state: "refused", error: viewOnlyReason });
        this.onKeyLost();
      } else {
        const reason = line((await response.text()).trim().slice(0, 200), 200);
        const retryable = response.status === 429 || response.status === 503;
        Object.assign(entry, { state: retryable ? "unsent" : "refused",
          error: reason ?? `Observatory answered HTTP ${response.status}.` });
      }
    } catch {
      Object.assign(entry, { state: "unsent", error: "Couldn’t reach Observatory." });
    } finally {
      clearTimeout(timeout);
    }
    this.announceChange(entry);
    this.render();
    if (entry.state === "sent") this.feed.expedite(250);
  }

  announceChange(entry) {
    const status = this.entryStatus(entry);
    if (entry.announced === status || status === "sending" || status === "delivered") return;
    entry.announced = status;
    const description = this.describe(entry);
    const message = entry.state === "sent" ? entry.command?.message : entry.error;
    this.announce(`${description}: ${statusText[status]?.[0].toLowerCase() ?? status}${message ? ". " + message : ""}`);
  }

  /** Shows why a command for `control` wasn't sent on that control's row, and announces it. */
  reportProblem(control, message) {
    this.problem = { control, message, at: Date.now() };
    this.announce(message);
    this.render();
  }

  /** The unsent command problem to show on `control`'s row, if it is recent. */
  problemFor(control) {
    if (this.problem && Date.now() - this.problem.at > problemMillis) this.problem = null;
    return this.problem?.control === control ? this.problem.message : "";
  }

  describe(entry, targets = this.charts()) {
    return describeCommand(entry, { controls: [...this.known.values()], targets });
  }

  announce(message) {
    // Repeating the same text would not be announced again, so alternate a trailing space.
    const live = this.ui.live;
    live.textContent = live.textContent === message ? message + "\u00a0" : message;
  }

  /** The base for climbing and descending. */
  plan() {
    const altitude = this.marker?.live ? this.marker.y : null;
    return verticalPlan(this.status, this.log(), altitude);
  }

  step(amount) {
    const plan = this.plan();
    if (!plan.mode) return;
    this.send(plan.mode === "altitude" ? "flight.altitude" : "flight.vertical", "set", stepValue(plan, amount));
  }

  keydown(event) {
    if (event.defaultPrevented || event.ctrlKey || event.metaKey || event.altKey || event.shiftKey) return;
    const key = event.key.length === 1 ? event.key.toLowerCase() : event.key;
    const pad = "wasdrf ".includes(key) && this.visible() && this.commandable() && !editingTarget(event.target)
      && !(event.target instanceof Element && event.target.closest("button, a, summary") && key === " ") ? this.keyPad() : null;
    if (pad && key === " ") {
      event.preventDefault();
      if (!event.repeat) this.neutral(pad);
      return;
    }
    if (pad && keyDirection([key], pad.directions)) {
      event.preventDefault();
      if (!event.repeat && !this.driveKeys.includes(key)) {
        this.driveKeys.push(key);
        this.applyDriveKeys();
      }
      return;
    }
    if (event.key !== "PageUp" && event.key !== "PageDown") return;
    if (!this.visible() || !this.commandable() || editingTarget(event.target) || !this.plan().mode) return;
    event.preventDefault();
    // Holding the key would repeat it many times a second, so each press moves one step.
    if (!event.repeat) this.step(event.key === "PageUp" ? keyboardStep : -keyboardStep);
  }

  /**
   * Asks before sending when the control declares `confirm`, otherwise sends at once. A sent command clears the
   * control's draft value `draft`.
   */
  request(control, action, value, question, confirmLabel, draft = null) {
    const declared = this.status?.controls.find(candidate => candidate.id === control);
    if (!declared?.confirm) {
      const sent = this.send(control, action, value);
      if (sent && draft) this.drafts.delete(draft);
      return sent;
    }
    this.confirming = { control, action, value, question, confirmLabel, draft, returnFocus: document.activeElement };
    this.render();
    this.rows.get(control)?.confirm.querySelector("button")?.focus();
    return false;
  }

  closeConfirm(send) {
    const pending = this.confirming;
    if (!pending) return;
    this.confirming = null;
    const sent = send && this.send(pending.control, pending.action, pending.value);
    if (sent && pending.draft) this.drafts.delete(pending.draft);
    this.render();
    const focus = pending.returnFocus;
    if (focus?.isConnected && !focus.disabled) focus.focus();
    return sent;
  }

  draft(key, fallback = "") {
    return this.drafts.has(key) ? this.drafts.get(key) : fallback;
  }

  build() {
    const ui = this.ui = {};
    const titleId = elementId("title");
    this.container.setAttribute("aria-labelledby", titleId);
    ui.state = h("span", { className: "ship-link", dataset: { state: "pending" } });
    ui.meta = h("p", { className: "ship-meta" });
    ui.notice = h("p", { className: "ship-notice", id: elementId("notice") });
    ui.delayed = h("p", { className: "ship-notice", dataset: { kind: "delayed" }, hidden: true,
      text: "Couldn’t refresh ship controls. Retrying…" });
    ui.live = h("p", { className: "visually-hidden", "aria-live": "polite" });
    ui.statusLine = h("p", { className: "ship-status-line", hidden: true });
    ui.readouts = h("dl", { className: "ship-readouts", hidden: true });
    ui.flight = this.buildFlight();
    ui.systems = h("div", { className: "ship-groups" });
    ui.systemsSection = h("section", { className: "ship-section", "aria-label": "Systems" },
      h("div", { className: "ship-section-heading" }, h("h3", { text: "Systems" }),
        h("small", { text: "Values as last reported" })), ui.systems);
    ui.history = h("ol", { className: "ship-history" });
    ui.historyEmpty = h("p", { className: "ship-caption", text: "No commands yet." });
    ui.historySection = h("section", { className: "ship-section", "aria-label": "Recent commands" },
      h("div", { className: "ship-section-heading" }, h("h3", { text: "Recent commands" }),
        h("small", { text: "As the controller reports" })), ui.historyEmpty, ui.history);
    ui.keysText = h("span");
    ui.keys = h("p", { className: "ship-caption ship-keys" }, h("kbd", { text: "PgUp" }), " ", h("kbd", { text: "PgDn" }),
      " ", ui.keysText);
    ui.driveKeys = h("p", { className: "ship-caption ship-drive-keys", hidden: true });
    ui.body = h("div", { className: "ship-body" }, ui.statusLine, ui.readouts, ui.flight, ui.systemsSection);
    // A survey outlives the controller's connection, so its section stays when the flight controls hide.
    this.container.replaceChildren(
      h("div", { className: "ship-header" }, h("h2", { id: titleId, text: "Ship controls" }), ui.state),
      ui.meta, ui.notice, ui.delayed, ui.body, this.areaSurvey.element, ui.historySection, ui.keys, ui.driveKeys,
      ui.live);
    this.container.addEventListener("keydown", event => {
      if (event.key === "Escape" && this.confirming) {
        event.preventDefault();
        this.closeConfirm(false);
      }
    });
  }

  /** One flight intent's row: its label, its controls, its last command and the reason it is unavailable. */
  intentRow(intent, label, controls, { labelFor = null, className = "" } = {}) {
    const reason = h("p", { className: "ship-reason", id: elementId("reason"), hidden: true });
    const last = h("p", { className: "ship-last", hidden: true });
    const problem = h("p", { className: "ship-problem", hidden: true });
    const heading = labelFor ? h("label", { for: labelFor, text: label }) : h("span", { text: label });
    const row = h("div", { className: "ship-row " + className, dataset: { intent } },
      h("div", { className: "ship-row-label" }, heading), controls, problem, last, reason);
    this.intentRows.set(intent, { row, reason, last, problem });
    return row;
  }

  form(onSubmit, ...children) {
    return h("form", { className: "ship-inline", novalidate: true, onsubmit: event => {
      event.preventDefault();
      onSubmit();
    } }, ...children);
  }

  numberInput(key, { min, max, step = "any", label, placeholder = "" }) {
    const input = h("input", { type: "number", inputmode: "decimal", min, max, step, placeholder, id: elementId(key),
      "aria-label": label, autocomplete: "off", dataset: { focus: key },
      oninput: event => this.drafts.set(key, event.target.value) });
    return input;
  }

  buildFlight() {
    const ui = this.ui;
    this.intentRows = new Map();
    this.intentInputs = new Map(flightIntents.map(intent => [intent, []]));
    const owns = (intent, ...elements) => {
      this.intentInputs.get(intent).push(...elements);
      return elements.length === 1 ? elements[0] : elements;
    };

    ui.stop = owns("flight.stop", h("button", { type: "button", className: "ship-stop", dataset: { focus: "stop" },
      onclick: () => this.send("flight.stop", "press") }, h("span", { className: "ship-stop-icon", "aria-hidden": "true" }), "All stop"));
    ui.hold = owns("flight.hold", h("button", { type: "button", className: "button ship-hold", dataset: { focus: "hold" },
      onclick: () => this.send("flight.hold", "press"), text: "Hold" }));
    const stopRow = this.intentRow("flight.stop", "All stop", h("div", { className: "ship-stop-row" }, ui.stop, ui.hold),
      { className: "ship-stop-group" });
    stopRow.firstElementChild.classList.add("visually-hidden");
    const holdReason = h("p", { className: "ship-reason", id: elementId("reason"), hidden: true });
    const holdLast = h("p", { className: "ship-last", hidden: true });
    const holdProblem = h("p", { className: "ship-problem", hidden: true });
    stopRow.append(holdProblem, holdLast, holdReason);
    this.intentRows.set("flight.hold", { row: stopRow, reason: holdReason, last: holdLast, problem: holdProblem });

    // Climb and descend: altitude targets, or vertical rates when the controller only supports those.
    ui.altitudeNow = h("span", { className: "ship-value" });
    ui.steps = verticalSteps.map(amount => h("button", { type: "button", className: "button ship-step",
      dataset: { step: amount, focus: "step" + amount }, onclick: () => this.step(amount),
      text: (amount > 0 ? "+" : "−") + Math.abs(amount) }));
    ui.stepCaption = h("p", { className: "ship-caption", id: elementId("steps") });
    const stepGroup = h("div", { className: "ship-steps", role: "group", "aria-label": "Climb and descend",
      "aria-describedby": ui.stepCaption.id }, ui.steps);
    ui.altitudeInput = owns("flight.altitude", this.numberInput("altitude", { min: -limits.coordinate,
      max: limits.coordinate, label: "Target altitude, Y", placeholder: "Y" }));
    ui.altitudeGo = owns("flight.altitude", h("button", { type: "submit", className: "button", text: "Go", dataset: { focus: "altitude-go" } }));
    const altitudeForm = this.form(() => this.submitNumber("altitude", "flight.altitude"), ui.altitudeInput, ui.altitudeGo);
    const altitudeRow = this.intentRow("flight.altitude", "Altitude", [
      h("div", { className: "ship-readout" }, ui.altitudeNow), stepGroup, ui.stepCaption, altitudeForm
    ], { labelFor: ui.altitudeInput.id });

    ui.verticalInput = owns("flight.vertical", this.numberInput("vertical", { min: -limits.verticalRate,
      max: limits.verticalRate, label: "Vertical rate, blocks per second", placeholder: "b/s" }));
    ui.verticalSet = owns("flight.vertical", h("button", { type: "submit", className: "button", text: "Set", dataset: { focus: "vertical-set" } }));
    ui.level = owns("flight.vertical", h("button", { type: "button", className: "button", text: "Level", dataset: { focus: "level" },
      title: "Vertical rate 0: hold the current altitude", onclick: () => this.send("flight.vertical", "set", 0) }));
    const verticalRow = this.intentRow("flight.vertical", "Vertical rate (b/s)",
      this.form(() => this.submitNumber("vertical", "flight.vertical"), ui.verticalInput, ui.verticalSet, ui.level),
      { labelFor: ui.verticalInput.id });

    // Any number is accepted and turned into a compass heading from 0 up to 360.
    ui.headingInput = owns("flight.heading", this.numberInput("heading", { label: "Target heading, degrees", placeholder: "°" }));
    ui.headingDown = owns("flight.heading", h("button", { type: "button", className: "button ship-step", text: "−15°",
      "aria-label": "Turn 15 degrees left", dataset: { focus: "heading-down" }, onclick: () => this.turn(-headingStep) }));
    ui.headingUp = owns("flight.heading", h("button", { type: "button", className: "button ship-step", text: "+15°",
      "aria-label": "Turn 15 degrees right", dataset: { focus: "heading-up" }, onclick: () => this.turn(headingStep) }));
    ui.headingSet = owns("flight.heading", h("button", { type: "submit", className: "button", text: "Set", dataset: { focus: "heading-set" } }));
    const headingRow = this.intentRow("flight.heading", "Heading (°)",
      this.form(() => this.submitNumber("heading", "flight.heading"), ui.headingDown, ui.headingInput, ui.headingUp, ui.headingSet),
      { labelFor: ui.headingInput.id });

    ui.speedSlider = owns("flight.speed", h("input", { type: "range", min: 0, max: speedSliderMax, step: .5,
      "aria-label": "Target speed slider, blocks per second", dataset: { focus: "speed-slider" }, oninput: event => {
        this.drafts.set("speed", event.target.value);
        ui.speedInput.value = event.target.value;
      } }));
    ui.speedInput = owns("flight.speed", this.numberInput("speed", { min: 0, max: limits.speed, label: "Target speed, blocks per second",
      placeholder: "b/s" }));
    ui.speedInput.addEventListener("input", () => {
      if (ui.speedInput.value !== "") ui.speedSlider.value = String(Math.min(speedSliderMax, Number(ui.speedInput.value)));
    });
    ui.speedSet = owns("flight.speed", h("button", { type: "submit", className: "button", text: "Set", dataset: { focus: "speed-set" } }));
    ui.speedNow = h("span", { className: "ship-value" });
    const speedRow = this.intentRow("flight.speed", "Speed (b/s)", [
      this.form(() => this.submitNumber("speed", "flight.speed"), ui.speedSlider, ui.speedInput, ui.speedSet),
      h("div", { className: "ship-readout" }, ui.speedNow)
    ], { labelFor: ui.speedInput.id });

    const select = (key, label) => h("select", { id: elementId(key), "aria-label": label, dataset: { focus: key },
      onchange: event => {
        this.drafts.set(key, event.target.value);
        if (key === "approach") this.drafts.delete("gate");
        this.render();
      } });
    ui.waypoint = owns("flight.goto", select("waypoint", "Waypoint"));
    ui.goto = owns("flight.goto", h("button", { type: "submit", className: "button", text: "Go", dataset: { focus: "goto" } }));
    // Or a point: picked on the map, at a cruise height that starts at the craft's altitude.
    ui.pointPick = owns("flight.goto", h("button", { type: "button", className: "button", text: "Pick on map",
      "aria-pressed": "false", dataset: { focus: "point-pick" }, onclick: () => this.pickPoint() }));
    ui.pointXInput = owns("flight.goto", this.numberInput("pointX", { min: -limits.coordinate, max: limits.coordinate,
      label: "Go to point, X", placeholder: "X" }));
    ui.pointYInput = owns("flight.goto", this.numberInput("pointY", { min: -limits.coordinate, max: limits.coordinate,
      label: "Go to point, cruise height Y", placeholder: "Y" }));
    ui.pointZInput = owns("flight.goto", this.numberInput("pointZ", { min: -limits.coordinate, max: limits.coordinate,
      label: "Go to point, Z", placeholder: "Z" }));
    for (const input of [ui.pointXInput, ui.pointYInput, ui.pointZInput]) input.addEventListener("input", () => this.invalidated());
    ui.pointGo = owns("flight.goto", h("button", { type: "submit", className: "button", text: "Go", dataset: { focus: "point-go" } }));
    const gotoRow = this.intentRow("flight.goto", "Go to", [
      this.form(() => this.send("flight.goto", "set", ui.waypoint.value), ui.waypoint, ui.goto),
      this.form(() => this.goToPoint(), ui.pointXInput, ui.pointYInput, ui.pointZInput, ui.pointGo),
      h("div", { className: "ship-inline" }, ui.pointPick)
    ], { labelFor: ui.waypoint.id });

    ui.approach = owns("flight.approach", select("approach", "Approach"));
    ui.gate = owns("flight.approach", select("gate", "Starting gate"));
    ui.fly = owns("flight.approach", h("button", { type: "submit", className: "button", text: "Fly", dataset: { focus: "fly" } }));
    const approachRow = this.intentRow("flight.approach", "Fly approach",
      this.form(() => this.send("flight.approach", "set", { approach: ui.approach.value, gate: Number(ui.gate.value) }),
        ui.approach, ui.gate, ui.fly), { labelFor: ui.approach.id });

    ui.zone = owns("flight.land", select("zone", "Landing zone"));
    ui.land = owns("flight.land", h("button", { type: "submit", className: "button", text: "Land", dataset: { focus: "land" } }));
    const landRow = this.intentRow("flight.land", "Land at zone",
      this.form(() => this.send("flight.land", "set", ui.zone.value), ui.zone, ui.land), { labelFor: ui.zone.id });

    ui.notOffered = h("p", { className: "ship-caption", hidden: true });
    return h("section", { className: "ship-section ship-flight", "aria-label": "Flight" },
      h("div", { className: "ship-section-heading" }, h("h3", { text: "Flight" })),
      stopRow, altitudeRow, verticalRow, headingRow, speedRow, gotoRow, approachRow, landRow, ui.notOffered);
  }

  /** Picks a Go to point on the map: it fills X and Z, and Y when it is empty. Go sends it. */
  pickPoint() {
    const { picker, ui } = this;
    if (!picker) return;
    if (picker.active(this)) {
      picker.stop(true);
      return;
    }
    picker.start({ owner: this, button: ui.pointPick, label: "Click the map to set the Go to point", place: position => {
      for (const [axis, value] of [["X", Math.round(position.x)], ["Z", Math.round(position.z)]]) {
        ui["point" + axis + "Input"].value = String(value);
        this.drafts.set("point" + axis, String(value));
      }
      this.render();
      this.invalidated();
      ui.pointGo.focus();
    } });
  }

  /** The Go to point typed or picked, or null while a coordinate is missing. */
  point() {
    const values = ["X", "Y", "Z"].map(axis => {
      const input = this.ui["point" + axis + "Input"];
      return input.value !== "" && Number.isFinite(input.valueAsNumber) ? input.valueAsNumber : null;
    });
    return values.every(value => value !== null) ? { x: values[0], y: values[1], z: values[2] } : null;
  }

  goToPoint() {
    const point = this.point();
    if (!point) {
      this.reportProblem("flight.goto", "Enter X, Y and Z, or pick a point on the map.");
      return;
    }
    if (this.send("flight.goto", "set", point)) for (const axis of ["X", "Y", "Z"]) this.drafts.delete("point" + axis);
  }

  /**
   * Draws the Go to point being chosen and the survey area on the map.
   * @param {CanvasRenderingContext2D} context
   * @param project world position to viewport point, or null off screen
   * @param {string} dimension the dimension on screen
   */
  draw(context, project, dimension) {
    if (!this.ship || this.container.hidden) return;
    this.areaSurvey.draw(context, project, dimension);
    const point = this.status?.state === "connected" ? this.point() : null;
    const at = point && this.status.dimension === dimension ? project(point) : null;
    if (!at) return;
    context.save();
    context.strokeStyle = "#f2c46d";
    context.lineWidth = 2;
    context.beginPath();
    context.arc(at.x, at.y, 7, 0, Math.PI * 2);
    context.moveTo(at.x - 11, at.y);
    context.lineTo(at.x + 11, at.y);
    context.moveTo(at.x, at.y - 11);
    context.lineTo(at.x, at.y + 11);
    context.stroke();
    context.restore();
  }

  submitNumber(key, intent) {
    const input = this.ui[key + "Input"];
    if (input.value === "" || !Number.isFinite(input.valueAsNumber)) {
      this.reportProblem(intent, "Enter a number first.");
      input.focus();
      return;
    }
    const value = intent === "flight.heading" ? normalizeHeading(input.valueAsNumber) : input.valueAsNumber;
    if (this.send(intent, "set", value)) this.drafts.delete(key);
  }

  turn(degrees) {
    const input = this.ui.headingInput;
    const base = input.value !== "" && Number.isFinite(input.valueAsNumber) ? input.valueAsNumber
      : currentTarget(this.log(), "flight.heading", holdStart(this.status))?.value;
    if (!finite(base)) {
      this.reportProblem("flight.heading", "Enter a heading first.");
      input.focus();
      return;
    }
    const heading = normalizeHeading(base + degrees);
    input.value = String(heading);
    if (this.send("flight.heading", "set", heading)) this.drafts.delete("heading");
  }

  render() {
    const ui = this.ui;
    if (!ui || this.container.hidden || !(this.drawer?.open ?? true)) return;
    const status = this.status;
    const now = this.serverNow();
    const connected = status?.state === "connected";
    const controller = status?.controller;
    const linkState = this.unavailable ? "unavailable" : !status ? "pending" : status.state;
    ui.state.dataset.state = linkState;
    setText(ui.state, { unavailable: "Unavailable", pending: "Checking…", connected: "Connected",
      disconnected: "Disconnected", none: "No controller" }[linkState]);

    const meta = [];
    if (controller && connected) {
      meta.push(controller.label, "Heartbeat " + ago(now - controller.publishedAt));
      if (status.pendingCount) meta.push(status.pendingCount + " pending");
    } else if (controller && status?.state === "disconnected") {
      meta.push(controller.label + " stopped reporting " + ago(now - controller.expiresAt));
    }
    setText(ui.meta, meta.join(" · "));
    setHidden(ui.meta, !meta.length);
    ui.meta.dataset.late = String(!!(connected && controller.ttlSeconds
      && now - controller.publishedAt > controller.ttlSeconds * 667));

    let notice = "";
    let kind = "info";
    if (this.unavailable) notice = "Ship control isn’t available on this server.";
    else if (!status) notice = "Checking for a controller…";
    else if (!connected) {
      kind = "disconnected";
      // The listener serves only the map, so the guide is named rather than linked.
      notice = "No controller is connected to this airship. A controller, such as a CC: Tweaked computer on the ship, "
        + "publishes its controls and carries out commands. To connect one, see “Controller lifecycle” in docs/SHIP_CONTROL.md.";
    } else if (!this.commandable()) {
      kind = "view-only";
      notice = viewOnlyReason;
    }
    setText(ui.notice, notice);
    ui.notice.dataset.kind = kind;
    setHidden(ui.notice, !notice);
    setHidden(ui.delayed, !this.delayed);
    setHidden(ui.body, !connected);
    const plan = this.plan();
    setHidden(ui.keys, !this.commandable() || !plan.mode);
    setText(ui.keysText, plan.mode === "rate" ? `change the climb rate by ${keyboardStep} b/s while this panel is open.`
      : `climb or descend ${keyboardStep} blocks while this panel is open.`);

    const log = this.log();
    if (connected) {
      this.renderReadouts();
      this.renderFlight(log, now);
      this.renderSystems(log, now);
    }
    this.areaSurvey.render();
    this.renderHistory(log);
  }

  /** The controller's status line and display-only readouts. */
  renderReadouts() {
    const { ui, status } = this;
    setText(ui.statusLine, status.statusLine ?? "");
    setHidden(ui.statusLine, !status.statusLine);
    setHidden(ui.readouts, !status.readouts.length);
    const signature = JSON.stringify(status.readouts);
    if (signature === this.readoutSignature) return;
    this.readoutSignature = signature;
    ui.readouts.replaceChildren(...status.readouts.map(readout => h("div", { className: "ship-readout-item",
      dataset: { tone: readout.tone ?? "plain", readout: readout.id }, title: readout.group },
    h("dt", { text: readout.label }), h("dd", { text: readoutText(readout) }))));
  }

  /** Whether the controller's manifest names `intent`. One it leaves out has no row. */
  offered(intent) {
    return this.status?.offered.has(intent) === true;
  }

  renderFlight(log, now) {
    const { ui, status } = this;
    const commandable = this.commandable();
    const targets = this.charts();
    // Only what this controller flies is shown; the rest is named in one line.
    const names = { "flight.vertical": "vertical rate", "flight.altitude": "altitude", "flight.heading": "heading",
      "flight.speed": "speed", "flight.hold": "hold", "flight.stop": "all stop", "flight.goto": "go to",
      "flight.approach": "approaches", "flight.land": "landing" };
    const missing = flightIntents.filter(intent => !this.offered(intent));
    for (const intent of flightIntents) {
      if (intent !== "flight.stop" && intent !== "flight.hold") setHidden(this.intentRows.get(intent).row, !this.offered(intent));
    }
    setHidden(this.intentRows.get("flight.stop").row, !this.offered("flight.stop") && !this.offered("flight.hold"));
    setHidden(ui.stop, !this.offered("flight.stop"));
    setHidden(ui.hold, !this.offered("flight.hold"));
    setHidden(ui.flight, missing.length === flightIntents.length);
    setText(ui.notOffered, missing.length ? "This controller doesn’t offer: " + missing.map(intent => names[intent]).join(", ") + "." : "");
    setHidden(ui.notOffered, !missing.length);
    for (const intent of flightIntents) {
      const usable = this.usable(intent);
      const { row, reason, last, problem } = this.intentRows.get(intent);
      const issue = this.problemFor(intent);
      setText(problem, issue);
      setHidden(problem, !issue);
      for (const element of this.intentInputs.get(intent)) element.disabled = !usable;
      const why = commandable && !usable && this.offered(intent) ? status.intents.get(intent).reason : "";
      setText(reason, why);
      setHidden(reason, !why);
      row.dataset.disabled = String(!usable && !(intent === "flight.stop" && this.usable("flight.hold")));
      for (const element of this.intentInputs.get(intent)) {
        if (why) element.setAttribute("aria-describedby", reason.id);
        else if (!commandable) element.setAttribute("aria-describedby", ui.notice.id);
        else element.removeAttribute("aria-describedby");
      }
      this.renderLast(last, log.find(entry => entry.control === intent), now, targets);
    }

    // Climb and descend.
    const plan = this.plan();
    const altitude = this.marker?.live && finite(this.marker.y) ? this.marker.y : null;
    const target = currentTarget(log, "flight.altitude", holdStart(status));
    setText(ui.altitudeNow, (altitude === null ? "Altitude unknown" : "Y " + formatNumber(Math.round(altitude * 10) / 10) + " now")
      + (target ? " · target Y " + formatNumber(target.value) : ""));
    for (const button of ui.steps) {
      const amount = Number(button.dataset.step);
      button.disabled = !commandable || !plan.mode;
      if (!commandable) button.setAttribute("aria-describedby", ui.notice.id);
      else button.removeAttribute("aria-describedby");
      const label = plan.mode === "rate"
        ? `${amount > 0 ? "Raise" : "Lower"} the vertical rate by ${Math.abs(amount)} blocks per second`
        : `${amount > 0 ? "Climb" : "Descend"} ${Math.abs(amount)} ${Math.abs(amount) === 1 ? "block" : "blocks"}`;
      if (button.getAttribute("aria-label") !== label) button.setAttribute("aria-label", label);
      button.title = label;
    }
    let caption = "";
    if (!commandable) caption = "";
    else if (plan.mode === "altitude") {
      caption = plan.source === "target" ? `Steps from the current target, Y ${formatNumber(plan.base)}.`
        : `Steps from the airship’s altitude, Y ${formatNumber(plan.base)}.`;
    } else if (plan.mode === "rate") {
      caption = `This controller takes climb rates: steps change the rate from ${plan.source === "target"
        ? signed(plan.base, " b/s") : "level"}. Use Level to stop climbing.`;
    } else caption = plan.reason;
    setText(ui.stepCaption, caption);
    setHidden(ui.stepCaption, !caption);
    ui.steps[0].parentElement.dataset.mode = plan.mode ?? "none";

    // Typed targets follow the latest target until edited.
    for (const [key, intent] of [["altitude", "flight.altitude"], ["vertical", "flight.vertical"],
      ["heading", "flight.heading"], ["speed", "flight.speed"]]) {
      const input = ui[key + "Input"];
      if (document.activeElement === input) continue;
      const current = currentTarget(log, intent, holdStart(this.status))?.value;
      const value = this.draft(key, finite(current) ? String(current) : "");
      if (input.value !== value) input.value = value;
    }
    // The Go to point keeps what was typed or picked; its height starts at the craft's altitude.
    for (const axis of ["X", "Y", "Z"]) {
      const input = ui["point" + axis + "Input"];
      if (document.activeElement === input) continue;
      const fallback = axis === "Y" && this.marker?.live && finite(this.marker.y) ? String(Math.round(this.marker.y)) : "";
      const value = this.draft("point" + axis, input.value || fallback);
      if (input.value !== value) input.value = value;
    }
    if (document.activeElement !== ui.speedSlider) {
      const speed = Number(ui.speedInput.value || 0);
      ui.speedSlider.value = String(Math.min(speedSliderMax, Number.isFinite(speed) ? speed : 0));
    }
    const velocity = this.marker?.live ? this.marker.velocity : null;
    setText(ui.speedNow, velocity ? formatNumber(Math.hypot(velocity.x, velocity.z)) + " b/s now (telemetry)" : "");
    setHidden(ui.speedNow.parentElement, !velocity);
    const headingKnown = ui.headingInput.value !== "" || finite(currentTarget(log, "flight.heading", holdStart(this.status))?.value);
    ui.headingDown.disabled = ui.headingUp.disabled = !this.usable("flight.heading") || !headingKnown;

    // Navigation references.
    const choose = (select, entries, placeholder, loaded, empty) => {
      const chosen = setOptions(select, entries, entries.length ? placeholder : loaded ? empty : "Loading…",
        this.draft(select.dataset.focus));
      select.disabled ||= !entries.length;
      return chosen;
    };
    const waypoint = choose(ui.waypoint, targets.waypoints.map(item => [item.id, item.label]), "Select waypoint",
      this.chartsLoaded("markers"), "No shared waypoints");
    ui.goto.disabled ||= !waypoint;
    ui.pointPick.disabled ||= !this.picker;
    const approachId = choose(ui.approach, targets.approaches.map(item => [item.id, item.option]), "Select approach",
      this.chartsLoaded("approaches"), "No approaches");
    const gates = targets.approaches.find(item => item.id === approachId)?.gates ?? [];
    const chosenGate = gates.some(item => String(item.index) === this.draft("gate")) ? this.draft("gate") : "0";
    const gate = setOptions(ui.gate, gates.map(item => [String(item.index), item.label]), gates.length ? null : "Gate",
      chosenGate);
    ui.gate.disabled ||= !gates.length;
    ui.fly.disabled ||= !approachId || gate === "";
    const zone = choose(ui.zone, targets.zones.map(item => [item.id, item.label]), "Select zone",
      this.chartsLoaded("zones"), "No landing zones");
    ui.land.disabled ||= !zone;
    if (this.usable("flight.goto") && !targets.waypoints.length && !this.chartsLoaded("markers")) {
      const { reason } = this.intentRows.get("flight.goto");
      setText(reason, "Waypoints load while the Waypoints layer is on or Navigation is open.");
      setHidden(reason, false);
    }
  }

  renderLast(element, entry, now, targets) {
    const status = entry ? displayStatus(entry) : null;
    const shown = entry && (!isFinished(status) || now - (entry.acknowledgedAt ?? entry.issuedAt ?? entry.created ?? 0) < recentMillis);
    setHidden(element, !shown);
    if (!shown) return;
    const signature = JSON.stringify([entry.requestId, status, entry.message]);
    if (element.dataset.signature === signature) return;
    element.dataset.signature = signature;
    const text = this.describe(entry, targets);
    element.replaceChildren(chip(status), h("span", { text: text + (entry.message ? " · " + entry.message : "") }));
  }

  renderSystems(log, now) {
    const { ui, status } = this;
    const groups = groupControls(status.controls);
    const signature = JSON.stringify([this.commandable(), groups.map(group => [group.name, group.controls.map(control =>
      [control.id, control.type, control.label, control.description, control.confirm, control.min, control.max, control.step,
        control.unit, control.options, control.directions, control.latch])])]);
    setHidden(ui.systemsSection, !status.controls.length);
    if (signature !== this.systemsSignature) {
      const focused = this.container.contains(document.activeElement) ? document.activeElement?.dataset.focus : null;
      this.systemsSignature = signature;
      this.rows.clear();
      ui.systems.replaceChildren(...groups.map(group => h("section", { className: "ship-group",
        "aria-label": group.name || "Controls" }, group.name ? h("h4", { text: group.name }) : null,
      group.controls.map(control => this.buildControl(control)))));
      if (focused) this.container.querySelector(`[data-focus="${CSS.escape(focused)}"]`)?.focus();
    }
    if (this.confirming && !status.controls.some(control => control.id === this.confirming.control)) this.confirming = null;
    const reportedAgo = status.controller ? ago(now - status.controller.publishedAt) : "";
    for (const control of status.controls) this.updateControl(control, log, now, reportedAgo);
    const pad = this.commandable() ? this.keyPad() : null;
    setHidden(ui.driveKeys, !pad);
    if (pad && ui.driveKeys.dataset.pad !== pad.id + pad.directions.join()) {
      ui.driveKeys.dataset.pad = pad.id + pad.directions.join();
      const keys = [["W", "forward"], ["A", "left"], ["S", "reverse"], ["D", "right"], ["R", "up"], ["F", "down"]]
        .filter(([, direction]) => pad.directions.includes(direction));
      ui.driveKeys.replaceChildren(...keys.flatMap(([key]) => [h("kbd", { text: key }), " "]),
        `drive ${pad.label} while held, and `, h("kbd", { text: "Space" }), " stops it, while this panel is open.");
    }
  }

  /** Builds one control's row. Values are filled in by `updateControl`. */
  buildControl(control) {
    const labelId = elementId("label");
    const describedBy = [];
    const description = control.description ? h("p", { className: "ship-description", id: elementId("description"),
      text: control.description }) : null;
    if (description) describedBy.push(description.id);
    const reported = h("p", { className: "ship-reported", id: elementId("reported") });
    describedBy.push(reported.id);
    const last = h("p", { className: "ship-last", hidden: true });
    const problem = h("p", { className: "ship-problem", hidden: true });
    const confirm = h("div", { className: "ship-confirm", role: "group", "aria-label": "Confirm command", hidden: true });
    const row = { control, reported, last, problem, confirm, inputs: [] };
    const own = element => {
      row.inputs.push(element);
      element.setAttribute("aria-describedby", describedBy.join(" "));
      return element;
    };
    const label = h("span", { className: "ship-control-label", id: labelId, text: control.label });
    let body;
    const key = name => control.id + ":" + name;
    switch (control.type) {
      case "toggle":
        row.toggle = own(h("button", { type: "button", role: "switch", className: "ship-switch", "aria-labelledby": labelId,
          dataset: { focus: key("switch") }, onclick: () => {
            const next = !(this.pendingValue(control.id) ?? row.control.value);
            this.request(control.id, "set", next, `Turn ${control.label} ${next ? "on" : "off"}?`, next ? "Turn on" : "Turn off");
          } }, h("span", { className: "ship-switch-knob", "aria-hidden": "true" })));
        body = h("div", { className: "ship-control-head" }, label, row.toggle);
        break;
      case "button":
        row.press = own(h("button", { type: "button", className: "button ship-press", dataset: { focus: key("press") },
          onclick: () => this.request(control.id, "press", null, `Press ${control.label}?`, "Press"), text: control.label }));
        body = h("div", { className: "ship-control-head" }, row.press);
        break;
      case "range":
      case "winch": {
        const winch = control.type === "winch";
        const step = winch ? "any" : control.step ?? "any";
        const unit = control.unit ? ", " + control.unit : "";
        row.slider = own(h("input", { type: "range", min: control.min, max: control.max,
          step: control.step ?? (control.max - control.min) / 100, "aria-labelledby": labelId,
          dataset: { focus: key("slider") }, oninput: event => {
            this.drafts.set(key("value"), event.target.value);
            row.number.value = event.target.value;
          } }));
        row.number = own(h("input", { type: "number", inputmode: "decimal", min: control.min, max: control.max, step,
          "aria-label": control.label + (winch ? " length" : "") + unit, dataset: { focus: key("number") }, autocomplete: "off",
          oninput: event => {
            this.drafts.set(key("value"), event.target.value);
            if (event.target.value !== "") row.slider.value = event.target.value;
          } }));
        row.apply = own(h("button", { type: "submit", className: "button", text: winch ? "Set" : "Apply",
          dataset: { focus: key("apply") } }));
        const form = h("form", { className: "ship-inline ship-range", novalidate: true, onsubmit: event => {
          event.preventDefault();
          this.applyNumber(row);
        } }, row.slider, row.number, row.apply);
        if (winch) {
          row.meter = h("span", { className: "ship-meter", "aria-hidden": "true" }, h("i"));
          const action = (name, text) => own(h("button", { type: "button", className: "button", text,
            dataset: { focus: key(name) }, onclick: () => this.request(control.id, name, null,
              `${text} ${control.label}?`, text) }));
          row.motion = [action("extend", "Extend"), action("stop", "Stop"), action("retract", "Retract")];
          body = [h("div", { className: "ship-control-head" }, label, row.meter),
            h("div", { className: "ship-winch", role: "group", "aria-labelledby": labelId }, row.motion), form];
        } else body = [h("div", { className: "ship-control-head" }, label), form];
        break;
      }
      case "pad": {
        // Pointer capture keeps the release coming even when the pointer leaves the button.
        const press = direction => event => {
          if (event.button > 0) return;
          if (this.cruise.has(control.id)) {
            this.request(control.id, "set", direction, `Cruise ${padDirections[direction].label.toLowerCase()}?`, "Cruise");
            return;
          }
          event.currentTarget.setPointerCapture?.(event.pointerId);
          this.startHold(control.id, direction);
        };
        const lift = () => {
          if (!this.cruise.has(control.id) && !this.driveKeys.length) this.endHold(control.id);
        };
        row.directions = new Map(control.directions.map(direction => {
          const { label: name, arrow, cell } = padDirections[direction];
          const button = own(h("button", { type: "button", className: "button ship-pad-key", text: arrow,
            "aria-label": name, title: name, style: `grid-area: ${cell[0]} / ${cell[1]}`,
            dataset: { focus: key(direction), direction }, onpointerdown: press(direction), onpointerup: lift,
            onpointercancel: lift, onlostpointercapture: lift,
            // Enter and Space on a focused key drive while they are down.
            onkeydown: event => {
              if ((event.key === "Enter" || event.key === " ") && !event.repeat) {
                event.preventDefault();
                event.stopPropagation();
                if (this.cruise.has(control.id)) this.request(control.id, "set", direction, `Cruise ${name.toLowerCase()}?`, "Cruise");
                else this.startHold(control.id, direction);
              }
            },
            onkeyup: event => {
              if (event.key === "Enter" || event.key === " ") lift();
            },
            onblur: lift, oncontextmenu: event => event.preventDefault() }));
          return [direction, button];
        }));
        row.neutral = own(h("button", { type: "button", className: "button ship-pad-key ship-pad-neutral", text: "■",
          "aria-label": "Neutral", title: "Neutral: stop driving", style: "grid-area: 2 / 2",
          dataset: { focus: key("neutral") }, onclick: () => this.neutral(row.control) }));
        const grid = h("div", { className: "ship-pad", role: "group", "aria-labelledby": labelId },
          [...row.directions.values()], row.neutral);
        if (control.latch) {
          row.cruise = own(h("button", { type: "button", role: "switch", className: "ship-switch", "aria-label":
            "Cruise: keep driving after release", "aria-checked": "false", dataset: { focus: key("cruise") },
          onclick: () => {
            if (this.cruise.has(control.id)) this.cruise.delete(control.id);
            else {
              this.cruise.add(control.id);
              this.endHold(control.id);
            }
            this.render();
          } }, h("span", { className: "ship-switch-knob", "aria-hidden": "true" })));
        }
        row.mode = h("span", { className: "ship-caption" });
        body = [h("div", { className: "ship-control-head" }, label,
          row.cruise ? h("span", { className: "ship-inline" }, h("span", { className: "ship-caption", text: "Cruise" }), row.cruise) : null),
        grid, row.mode];
        break;
      }
      case "select":
        row.select = own(h("select", { "aria-labelledby": labelId, dataset: { focus: key("select") },
          onchange: event => this.drafts.set(key("value"), event.target.value) },
        control.options.map(option => new Option(option.label, option.value))));
        row.apply = own(h("button", { type: "submit", className: "button", text: "Set", dataset: { focus: key("apply") } }));
        body = [h("div", { className: "ship-control-head" }, label), h("form", { className: "ship-inline", novalidate: true,
          onsubmit: event => {
          event.preventDefault();
          const option = control.options.find(candidate => candidate.value === row.select.value);
          this.request(control.id, "set", row.select.value, `Set ${control.label} to ${option?.label}?`, "Set", key("value"));
        } }, row.select, row.apply)];
        break;
    }
    row.element = h("div", { className: "ship-control", dataset: { control: control.id, type: control.type } },
      body, reported, description, problem, last, confirm);
    this.rows.set(control.id, row);
    return row.element;
  }

  applyNumber(row) {
    const control = row.control;
    const key = control.id + ":value";
    const value = row.number.valueAsNumber;
    if (row.number.value === "" || !Number.isFinite(value)) {
      this.reportProblem(control.id, "Enter a number first.");
      row.number.focus();
      return;
    }
    const snapped = control.type === "range" ? snapRange(control, value) : value;
    const unit = control.unit ? " " + control.unit : "";
    this.request(control.id, "set", snapped, `Set ${control.label} to ${formatNumber(snapped)}${unit}?`, "Set", key);
  }

  /** The value of an unfinished `set` on a control, which the next toggle press inverts. */
  pendingValue(control) {
    const entry = this.log().find(candidate => candidate.control === control);
    return entry && entry.action === "set" && !isFinished(displayStatus(entry)) ? entry.value : null;
  }

  updateControl(control, log, now, reportedAgo) {
    const row = this.rows.get(control.id);
    if (!row) return;
    row.control = control;
    const unavailable = this.status.unavailable.get(control.id) ?? "";
    const commandable = this.commandable() && !unavailable;
    for (const element of row.inputs) element.disabled = !commandable;
    // Neutral stays live: a stop is never refused.
    if (row.neutral) row.neutral.disabled = !this.commandable();
    row.element.dataset.unavailable = String(!!unavailable);
    // The buttons are now disabled and would never report their release, so the hold ends here.
    if (unavailable && this.holding?.control === control.id) this.endHold(control.id);
    if (row.directions) {
      const cruising = this.cruise.has(control.id);
      const held = this.holding?.control === control.id ? this.holding.direction : null;
      for (const [direction, button] of row.directions) {
        button.dataset.held = String(direction === held);
        button.setAttribute("aria-pressed", String(direction === held || direction === control.value));
      }
      row.neutral.setAttribute("aria-pressed", String(!held && control.value === "neutral"));
      row.cruise?.setAttribute("aria-checked", String(cruising));
      setText(row.mode, unavailable || (cruising ? "Cruise: a press keeps going until Neutral."
        : "Drives only while held. Releasing stops it."));
      row.mode.className = unavailable ? "ship-reason" : "ship-caption";
    }
    const value = reportedValue(control);
    setText(row.reported, control.type === "button" ? "Reported " + reportedAgo
      : `Reported ${value} · ${reportedAgo}`);
    const key = control.id + ":value";
    if (row.toggle) row.toggle.setAttribute("aria-checked", String(control.value));
    if (row.number && document.activeElement !== row.number && document.activeElement !== row.slider) {
      const shown = this.draft(key, String(control.value));
      if (row.number.value !== shown) row.number.value = shown;
      if (row.slider.value !== shown) row.slider.value = shown;
    }
    if (row.select && document.activeElement !== row.select) {
      const shown = this.draft(key, control.value ?? "");
      if (row.select.value !== shown) row.select.value = shown;
    }
    if (row.meter) {
      row.meter.firstElementChild.style.width = (100 * (control.value - control.min) / (control.max - control.min)).toFixed(1) + "%";
      row.meter.dataset.motion = control.motion ?? "unknown";
    }
    // A command newer than the reported values shows next to them until the next report includes its effect.
    const entry = log.find(candidate => candidate.control === control.id);
    const status = entry ? displayStatus(entry) : null;
    const fresh = entry && (!isFinished(status) || (entry.issuedAt ?? Infinity) >= (this.status.controller?.publishedAt ?? 0)
      || now - (entry.acknowledgedAt ?? entry.issuedAt ?? entry.created ?? 0) < recentMillis);
    setHidden(row.last, !fresh);
    if (fresh) {
      const signature = JSON.stringify([entry.requestId, status, entry.message]);
      if (row.last.dataset.signature !== signature) {
        row.last.dataset.signature = signature;
        const text = this.describe(entry);
        row.last.replaceChildren(chip(status), h("span", { text: (entry.mine ? "" : "Other: ") + text
          + (entry.message ? " · " + entry.message : "") }));
      }
    }
    const issue = this.problemFor(control.id) || (row.directions ? "" : unavailable);
    setText(row.problem, issue);
    setHidden(row.problem, !issue);
    const confirming = this.confirming?.control === control.id ? this.confirming : null;
    setHidden(row.confirm, !confirming);
    const confirmSignature = confirming ? JSON.stringify([confirming.question, confirming.confirmLabel]) : "";
    if (row.confirm.dataset.signature !== confirmSignature) {
      row.confirm.dataset.signature = confirmSignature;
      row.confirm.replaceChildren(...(confirming ? [h("span", { text: confirming.question }),
        h("button", { type: "button", className: "button", text: "Cancel", onclick: () => this.closeConfirm(false) }),
        h("button", { type: "button", className: "button ship-confirm-send", text: confirming.confirmLabel,
          onclick: () => this.closeConfirm(true) })] : []));
    }
    if (confirming) for (const button of row.confirm.querySelectorAll("button")) button.disabled = !commandable;
  }

  renderHistory(log) {
    const { ui } = this;
    const targets = this.charts();
    const shown = log.slice(0, 32);
    setHidden(ui.historyEmpty, shown.length > 0 || !this.status);
    const signature = JSON.stringify(shown.map(entry => [entry.requestId, displayStatus(entry), entry.message,
      entry.issuedAt]));
    if (signature === this.historySignature) return;
    const focused = this.container.contains(document.activeElement) ? document.activeElement?.dataset.focus : null;
    this.historySignature = signature;
    ui.history.replaceChildren(...shown.map(entry => {
      const status = displayStatus(entry);
      const time = entry.issuedAt ?? entry.created;
      const retry = entry.mine && status === "unsent" ? h("button", { type: "button", className: "button ship-retry",
        text: "Retry", dataset: { focus: "retry:" + entry.requestId }, title: "Send the same request again",
        onclick: () => this.retry(entry.requestId) }) : null;
      return h("li", { dataset: { status } }, chip(status),
        h("span", { className: "ship-command", text: this.describe(entry, targets) }),
        time ? h("time", { dateTime: new Date(time).toISOString(), text: clock.format(new Date(time)) }) : null,
        entry.message ? h("p", { className: "ship-message", text: entry.message }) : null, retry);
    }));
    if (focused) this.container.querySelector(`[data-focus="${CSS.escape(focused)}"]`)?.focus();
  }
}
