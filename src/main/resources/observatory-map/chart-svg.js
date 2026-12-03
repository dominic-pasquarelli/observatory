/**
 * Printable charts of SIDs, STARs and approaches (ADR 0016, docs/NAVIGATION.md#print-or-save-a-chart).
 *
 * Pure and DOM-free. renderChartSvg() takes the JSON the HTTP API returns (a reference geometry
 * response, the approach or procedure record, the airfield, the dimension's landing zones and
 * obstructions) and returns a standalone SVG document for an A4 or Letter landscape page. The
 * browser's chart viewer (chart-viewer.js) shows, prints and saves it; an external tool can call
 * the same function with the same data and get the same chart.
 *
 * The page holds a north-up plan view (north is −Z, east is +X), a vertical profile along the
 * route, a route table, notes, a legend and a title block. The output is deterministic, so the same
 * input gives the same bytes. It uses presentation attributes only, with no style sheet, so it
 * renders the same inlined under the map's Content-Security-Policy and opened as a file.
 *
 * The steps are separate exports so tools and tests can use them on their own: buildChart()
 * checks and normalizes the API data into a chart model, layoutChart() places everything on the
 * page, and chartSvg() writes the SVG.
 */
import { courseAt, legDrawPoints, normalizeHeading, pointAt } from "./navigation-geometry.js";

/** The page in SVG user units: A4 landscape at 96 units per inch, which also fits Letter when scaled. */
export const chartWidth = 1123;
export const chartHeight = 794;

const fontFamily = "Arial, Helvetica, 'Liberation Sans', sans-serif";
const colors = {
  ink: "#111111", soft: "#444444", faint: "#808080", grid: "#ebebeb", rule: "#c4c4c4", paper: "#ffffff",
  zone: "#1b4f8f", zoneFill: "#e2ebf7", hazard: "#a3241a", window: "#1b4f8f", windowFill: "#dbe6f4",
  band: "#ececec", shade: "#f2f2f2"
};
const regions = {
  header: { x: 14, y: 14, w: 1095, h: 72 },
  plan: { x: 22, y: 94, w: 696, h: 432 },
  profile: { x: 22, y: 534, w: 696, h: 216 },
  side: { x: 734, y: 94, w: 367, h: 656 }
};
const kindNames = {
  sid: { badge: "SID", word: "DEPARTURE", long: "Standard departure" },
  star: { badge: "STAR", word: "ARRIVAL", long: "Standard arrival" },
  approach: { badge: "APP", word: "APPROACH", long: "Approach" }
};
/** The smallest span of the plan view, so a short route isn't magnified without limit. */
const minimumPlanSpan = 16;
const idSyntax = /^[A-Za-z0-9_-]{1,64}$/;

/** Data that can't be charted: a missing field or a value of the wrong type. */
export class ChartDataError extends Error {
  constructor(message) {
    super(message);
    this.name = "ChartDataError";
  }
}

// ---------------------------------------------------------------------------------------------
// Text: cleaning, escaping, measuring and number formats.

/** `text` as a single line of XML-safe characters: no controls, no unpaired surrogates. */
export function cleanText(text) {
  let clean = "";
  for (const character of String(text ?? "")) {
    const code = character.codePointAt(0);
    if (code < 0x20 || code >= 0x7f && code < 0xa0) clean += " ";
    else if (code >= 0xd800 && code <= 0xdfff || code === 0xfffe || code === 0xffff) clean += "�";
    else clean += character;
  }
  return clean.replace(/\s+/g, " ").trim();
}

/** `text` cleaned and escaped for SVG character data and attribute values. */
export function escapeXml(text) {
  return cleanText(text).replace(/[&<>"']/g, character =>
    ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[character]);
}

// Arial advance widths in em. Unknown characters count as wide, so estimates err towards more room.
const glyphWidths = new Map(Object.entries({
  " ": .278, "!": .278, '"': .355, "#": .556, "$": .556, "%": .889, "&": .667, "'": .191, "(": .333, ")": .333,
  "*": .389, "+": .584, ",": .278, "-": .333, ".": .278, "/": .278, ":": .278, ";": .278, "<": .584, "=": .584,
  ">": .584, "?": .556, "@": 1.015, "[": .278, "\\": .278, "]": .278, "^": .469, "_": .556, "`": .333, "{": .334,
  "|": .26, "}": .334, "~": .584, "°": .4, "±": .584, "·": .278, "–": .556, "—": 1, "−": .584, "≥": .584,
  "≤": .584, "→": 1, "…": 1, "×": .584
}));
for (const [letters, widths] of [
  ["ABCDEFGHIJKLMNOPQRSTUVWXYZ", [.667, .667, .722, .722, .667, .611, .778, .722, .278, .5, .667, .556, .833, .722, .778,
    .667, .778, .722, .667, .611, .722, .667, .944, .667, .667, .611]],
  ["abcdefghijklmnopqrstuvwxyz", [.556, .556, .5, .556, .556, .278, .556, .556, .222, .222, .5, .222, .833, .556, .556,
    .556, .556, .333, .5, .278, .556, .5, .722, .5, .5, .5]],
  ["0123456789", Array(10).fill(.556)]
]) [...letters].forEach((letter, index) => glyphWidths.set(letter, widths[index]));

/** An estimate of the rendered width of `text` in user units, a little generous for fallback fonts. */
export function textWidth(text, size, bold = false) {
  let em = 0;
  for (const character of text) {
    em += glyphWidths.get(character) ?? (character.codePointAt(0) >= 0x2e80 ? 1 : .62);
  }
  return em * size * (bold ? 1.1 : 1) * 1.04;
}

/** `text`, shortened with an ellipsis to fit `width`. */
export function fitText(text, size, width, bold = false) {
  if (textWidth(text, size, bold) <= width) return text;
  const characters = [...text];
  while (characters.length > 1 && textWidth(characters.join("") + "…", size, bold) > width) characters.pop();
  return characters.join("").trimEnd() + "…";
}

/** Words of `text` in lines no wider than `width`. */
export function wrapText(text, size, width, bold = false) {
  const lines = [];
  let line = "";
  for (const word of text.split(" ")) {
    const next = line ? line + " " + word : word;
    if (!line || textWidth(next, size, bold) <= width) line = next;
    else {
      lines.push(line);
      line = word;
    }
  }
  if (line) lines.push(line);
  return lines.map(entry => fitText(entry, size, width, bold));
}

const tenths = new Intl.NumberFormat("en-US", { maximumFractionDigits: 1 });
const wholes = new Intl.NumberFormat("en-US", { maximumFractionDigits: 0 });

/** A value in blocks to at most one decimal, with a true minus sign: `120`, `120.5`, `−40`, `1,200`. */
export function formatNumber(value) {
  const rounded = Math.round(value * 10) / 10;
  return tenths.format(rounded === 0 ? 0 : rounded).replace("-", "−");
}

/** A distance in whole blocks, or tenths below ten blocks. */
export function formatDistance(value) {
  return value < 10 ? formatNumber(value) : wholes.format(Math.round(value));
}

/** A compass course in three digits, `087°`. North is `360°`, as on aeronautical charts. */
export function formatCourse(degrees) {
  const rounded = Math.round(normalizeHeading(degrees));
  return String(rounded === 0 ? 360 : rounded).padStart(3, "0") + "°";
}

/**
 * An altitude window: `≥ 120` (at or above), `≤ 150` (at or below), `100–150` (between) or `120`
 * (at). An empty string without either limit.
 */
export function formatAltitudeWindow(minimum, maximum) {
  const low = Number.isFinite(minimum) ? formatNumber(minimum) : null;
  const high = Number.isFinite(maximum) ? formatNumber(maximum) : null;
  if (low !== null && high !== null) return low === high ? low : `${low}–${high}`;
  if (low !== null) return "≥ " + low;
  if (high !== null) return "≤ " + high;
  return "";
}

/** The kind of an altitude window: `above`, `below`, `between`, `at`, or null without limits. */
export function windowKind(minimum, maximum) {
  const low = Number.isFinite(minimum), high = Number.isFinite(maximum);
  if (low && high) return formatNumber(minimum) === formatNumber(maximum) ? "at" : "between";
  return low ? "above" : high ? "below" : null;
}

/** A speed limit, at or below: `≤ 20 b/s`. */
export function formatSpeedLimit(speed) {
  return Number.isFinite(speed) ? `≤ ${formatNumber(speed)} b/s` : "";
}

/** The largest round length (1, 2 or 5 × 10ⁿ blocks, at least 1) no longer than `maximum`. */
export function scaleBarLength(maximum) {
  if (!(maximum >= 1)) return 1;
  let power = 1;
  while (power * 10 <= maximum) power *= 10;
  return maximum >= 5 * power ? 5 * power : maximum >= 2 * power ? 2 * power : power;
}

/** The smallest round step (1, 2 or 5 × 10ⁿ, at least 1) that divides `span` into at most `count` parts. */
export function niceStep(span, count) {
  const raw = span / count;
  let power = 1;
  while (power * 10 <= raw) power *= 10;
  return [1, 2, 5, 10].find(factor => factor * power >= raw) * power;
}

/** Round values from `low` to `high` in `step`s. */
function ticks(low, high, step) {
  const values = [];
  for (let index = Math.ceil(low / step - 1e-9); index * step <= high + 1e-9; index++) values.push(index * step);
  return values;
}

// ---------------------------------------------------------------------------------------------
// The chart model: API data checked and normalized for drawing.

function finite(...values) {
  return values.every(Number.isFinite);
}

function optional(value) {
  return Number.isFinite(value) ? value : null;
}

function idOf(value) {
  return typeof value === "string" && idSyntax.test(value) ? value : null;
}

function checkLegs(legs, count) {
  if (!Array.isArray(legs)) throw new ChartDataError("The geometry has no legs");
  const checked = [];
  for (const leg of legs) {
    const ends = [leg?.start, leg?.end];
    if (!Number.isInteger(leg?.gate) || leg.gate < 1 || leg.gate >= count || !ends.every(end => finite(end?.x, end?.y, end?.z))
        || !finite(leg.length) || leg.length < 0) throw new ChartDataError("A leg in the geometry can't be read");
    const shape = { gate: leg.gate, type: "straight", start: { ...leg.start }, end: { ...leg.end }, length: leg.length,
      startCourseDegrees: optional(leg.startCourseDegrees), endCourseDegrees: optional(leg.endCourseDegrees) };
    if (leg.type === "arc") {
      if (leg.turn !== "left" && leg.turn !== "right" || !finite(leg.centerX, leg.centerZ, leg.radius, leg.startBearingDegrees,
        leg.sweepDegrees) || !(leg.radius > 0) || !(leg.sweepDegrees > 0 && leg.sweepDegrees < 360)) {
        throw new ChartDataError("An arc in the geometry can't be read");
      }
      Object.assign(shape, { type: "arc", turn: leg.turn, centerX: leg.centerX, centerZ: leg.centerZ, radius: leg.radius,
        startBearingDegrees: leg.startBearingDegrees, sweepDegrees: leg.sweepDegrees });
    }
    checked.push(shape);
  }
  return checked.sort((a, b) => a.gate - b.gate);
}

function checkPath(path) {
  if (!Array.isArray(path)) throw new ChartDataError("The geometry has no path");
  return path.filter(point => finite(point?.x, point?.y, point?.z, point?.distance))
    .map(({ x, y, z, distance }) => ({ x, y, z, distance }));
}

function checkZones(zones, dimension) {
  return (Array.isArray(zones) ? zones : []).filter(zone => idOf(zone?.id) && zone.dimension === dimension
    && finite(zone.x, zone.y, zone.z, zone.radius) && zone.radius > 0)
    .map(zone => ({ id: zone.id, name: cleanText(zone.name) || zone.id, x: zone.x, y: zone.y, z: zone.z, radius: zone.radius }));
}

function checkObstructions(obstructions, dimension) {
  const checked = [];
  for (const item of Array.isArray(obstructions) ? obstructions : []) {
    const shape = item?.shape;
    if (!idOf(item?.id) || item.dimension !== dimension || !shape) continue;
    const buffer = Number.isFinite(item.buffer) && item.buffer >= 0 ? item.buffer : 4;
    const base = { id: item.id, name: cleanText(item.name) || item.id, buffer };
    if (shape.type === "cylinder" && finite(shape.x, shape.z, shape.radius, shape.minY, shape.maxY) && shape.radius > 0) {
      checked.push({ ...base, type: "cylinder", x: shape.x, z: shape.z, radius: shape.radius, minY: shape.minY, maxY: shape.maxY });
    } else if (shape.type === "box" && finite(shape.minX, shape.minY, shape.minZ, shape.maxX, shape.maxY, shape.maxZ)) {
      checked.push({ ...base, type: "box", minX: shape.minX, minZ: shape.minZ, maxX: shape.maxX, maxZ: shape.maxZ,
        minY: shape.minY, maxY: shape.maxY });
    }
  }
  return checked.sort((a, b) => a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
}

function checkAirfield(airfield, id, dimension) {
  if (!airfield || airfield.id !== id || airfield.dimension !== dimension) return id ? { id, name: null, ident: null, zoneIds: [] } : null;
  const ident = typeof airfield.ident === "string" && /^[A-Z0-9]{2,8}$/.test(airfield.ident) ? airfield.ident : null;
  return { id, name: cleanText(airfield.name) || id, ident,
    zoneIds: Array.isArray(airfield.landingZoneIds) ? airfield.landingZoneIds.filter(idOf) : [] };
}

/** The landing zones a chart shows: the airfield's, plus the route's own zone with its `role`. */
function shownZones(zones, airfield, own, role) {
  const listed = new Set(airfield?.zoneIds ?? []);
  const shown = zones.filter(zone => listed.has(zone.id)).map(zone => ({ ...zone, role: "airfield" }));
  if (own) {
    const index = shown.findIndex(zone => zone.id === own.id);
    if (index !== -1) shown.splice(index, 1);
    shown.push({ ...own, role });
  }
  // The route's own zone comes last, so it is drawn over the airfield's other zones.
  return shown.sort((a, b) => (b.role === "airfield") - (a.role === "airfield") || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
}

/** The parts of the data the caller couldn't load, as notes for the chart. */
function unavailableNotes(unavailable) {
  const notes = [];
  const missing = new Set(Array.isArray(unavailable) ? unavailable : []);
  if (missing.has("airfield")) notes.push("Airfield details could not be loaded.");
  if (missing.has("zones")) notes.push("Landing zones could not be loaded and are not shown.");
  if (missing.has("obstructions")) notes.push("Obstructions could not be loaded and are not shown.");
  if (missing.has("fixes")) notes.push("Fix names could not be loaded.");
  if (missing.has("arrivals")) notes.push("STARs could not be loaded, so the arrivals that feed this approach are not shown.");
  return notes;
}

/** Fix names by ID from `/api/v1/fixes`, or null when the list wasn't given. */
function fixNames(fixes) {
  if (!Array.isArray(fixes)) return null;
  return new Map(fixes.filter(fix => idOf(fix?.id) && cleanText(fix.name)).map(fix => [fix.id, cleanText(fix.name)]));
}

/**
 * The names of the STARs that feed an approach, sorted, from a STAR list whose entries carry the
 * server's `feeds`. Null when the list wasn't given or no STAR can feed it: one needs the
 * approach's airfield and a fix on its first gate.
 */
function feedingNames(approach, arrivals) {
  if (!Array.isArray(arrivals) || !idOf(approach.airfieldId) || !idOf(approach.gates[0]?.fixId)) return null;
  return arrivals.filter(star => star?.kind === "star" && Array.isArray(star.feeds) && star.feeds.some(feed => feed?.id === approach.id))
    .map(star => cleanText(star.name) || String(star.id)).sort((a, b) => a < b ? -1 : a > b ? 1 : 0);
}

function procedureModel(input) {
  const geometry = input.geometry;
  if (geometry?.schemaVersion !== 1 || !idOf(geometry.procedureId) || typeof geometry.dimension !== "string"
      || !Array.isArray(geometry.points) || geometry.points.length < 2) {
    throw new ChartDataError("The procedure geometry can't be read");
  }
  const kind = geometry.kind === "sid" || geometry.kind === "star" ? geometry.kind : input.kind;
  const { dimension } = geometry;
  const departure = kind === "sid" && geometry.zone && idOf(geometry.zone.id) && finite(geometry.zone.x, geometry.zone.y,
    geometry.zone.z, geometry.zone.radius) ? { id: geometry.zone.id, name: cleanText(geometry.zone.name) || geometry.zone.id,
      x: geometry.zone.x, y: geometry.zone.y, z: geometry.zone.z, radius: geometry.zone.radius } : null;
  const points = geometry.points.map((point, index) => {
    if (!finite(point?.x, point?.y, point?.z, point?.distance)) throw new ChartDataError("A route point can't be read");
    const zone = index === 0 && kind === "sid" && typeof point.zoneId === "string";
    return { index, role: zone ? "zone" : "fix", id: zone ? point.zoneId : idOf(point.fixId),
      name: cleanText(point.name) || (zone ? departure?.name ?? "Departure" : `Fix ${index + 1}`),
      x: point.x, y: point.y, z: point.z, distance: point.distance,
      nominal: Number.isFinite(point.nominalAltitude) ? point.nominalAltitude : point.y,
      minimum: optional(point.minAltitude), maximum: optional(point.maxAltitude), speed: optional(point.maxSpeed) };
  });
  const airfield = checkAirfield(input.airfield, idOf(geometry.airfieldId), dimension);
  const zones = checkZones(input.zones, dimension);
  const named = (input.procedure?.id === geometry.procedureId ? cleanText(input.procedure.name) : "") || cleanText(input.name);
  return {
    kind, id: geometry.procedureId, name: named || geometry.procedureId, revision: optional(geometry.revision), dimension,
    airfield, points, legs: checkLegs(geometry.legs, points.length), path: checkPath(geometry.path),
    length: Number.isFinite(geometry.length) ? geometry.length : points.at(-1).distance,
    zones: shownZones(zones, airfield, departure, "departure"), routeZone: departure,
    obstructions: checkObstructions(input.obstructions, dimension),
    feeds: kind === "star" && Array.isArray(geometry.feeds)
      ? geometry.feeds.filter(feed => idOf(feed?.id)).map(feed => ({ id: feed.id, name: cleanText(feed.name) || feed.id })) : null,
    notes: unavailableNotes(input.unavailable)
  };
}

function approachModel(input) {
  const { approach, geometry } = input;
  if (!approach || !idOf(approach.id) || typeof approach.dimension !== "string" || !Array.isArray(approach.gates)
      || approach.gates.length < 2) throw new ChartDataError("The approach can't be read");
  if (geometry?.schemaVersion !== 1 || geometry.approachId !== approach.id) throw new ChartDataError("The approach geometry can't be read");
  const { dimension } = approach;
  const legs = checkLegs(geometry.legs, approach.gates.length);
  const lengths = new Map(legs.map(leg => [leg.gate, leg.length]));
  const names = fixNames(input.fixes);
  let travelled = 0;
  const points = approach.gates.map((gate, index) => {
    if (!finite(gate?.x, gate?.y, gate?.z)) throw new ChartDataError("A gate can't be read");
    if (index > 0) {
      const previous = approach.gates[index - 1];
      travelled += lengths.get(index) ?? Math.hypot(gate.x - previous.x, gate.z - previous.z);
    }
    const name = cleanText(gate.name) || `Gate ${index + 1}`;
    const fix = idOf(gate.fixId) ? names?.get(gate.fixId) ?? null : null;
    return { index, role: "gate", id: idOf(gate.fixId), name, fix: fix === name ? null : fix,
      x: gate.x, y: gate.y, z: gate.z, distance: travelled, nominal: gate.y, minimum: null, maximum: null,
      speed: optional(gate.maxSpeed), heading: optional(gate.headingDegrees), headingTolerance: optional(gate.headingToleranceDegrees),
      horizontalTolerance: optional(gate.horizontalTolerance), verticalTolerance: optional(gate.verticalTolerance) };
  });
  const airfield = checkAirfield(input.airfield, idOf(approach.airfieldId), dimension);
  const zones = checkZones(input.zones, dimension);
  const landingId = idOf(approach.landingZoneId);
  const landing = landingId ? zones.find(zone => zone.id === landingId) ?? null : null;
  const notes = unavailableNotes(input.unavailable);
  if (landingId && !landing && !notes.some(note => note.startsWith("Landing zones"))) {
    notes.push("The approach's landing zone is not in this dimension's zone list.");
  }
  return {
    kind: "approach", id: approach.id, name: cleanText(approach.name) || approach.id, revision: optional(approach.revision),
    dimension, airfield, points, legs, path: checkPath(geometry.path),
    length: Number.isFinite(geometry.length) ? geometry.length : travelled,
    zones: shownZones(zones, airfield, landing, "landing"), routeZone: landing, landingZoneId: landingId,
    obstructions: checkObstructions(input.obstructions, dimension), feeds: null, fedBy: feedingNames(approach, input.arrivals), notes
  };
}

/**
 * Checks and normalizes chart data.
 *
 * @param {object} input
 * @param {"sid"|"star"|"approach"} input.kind
 * @param {object} input.geometry `/api/v1/procedures/{id}/geometry` or `/api/v1/approaches/{id}/geometry`
 * @param {object} [input.procedure] `/api/v1/procedures/{id}`, for the procedure's name
 * @param {object} [input.approach] `/api/v1/approaches/{id}`, required for an approach
 * @param {object} [input.airfield] `/api/v1/airfields/{id}`
 * @param {object[]} [input.zones] the `zones` of `/api/v1/zones?dimension=`
 * @param {object[]} [input.obstructions] the `obstructions` of `/api/v1/obstructions?dimension=`
 * @param {object[]} [input.fixes] the `fixes` of `/api/v1/fixes?dimension=`, to name an approach's gates on fixes
 * @param {object[]} [input.arrivals] the `procedures` of `/api/v1/procedures?kind=star&airfieldId=` for an approach's
 *   airfield, to name the STARs that feed it
 * @param {string[]} [input.unavailable] `airfield`, `zones`, `obstructions`, `fixes` or `arrivals` that could not be loaded
 * @throws {ChartDataError}
 */
export function buildChart(input) {
  if (input?.kind === "approach") return approachModel(input);
  if (input?.kind === "sid" || input?.kind === "star") return procedureModel(input);
  throw new ChartDataError("Choose a SID, STAR or approach");
}

/** The chart's display title: `SID North One`. */
export function chartTitle(model) {
  return `${kindNames[model.kind].badge} ${model.name}`;
}

/** A download name: `sky1-sid-north-one-r3.svg`, from the airfield, kind, name and revision. */
export function chartFileName(model) {
  const slug = text => cleanText(text).normalize("NFKD").replace(/[̀-ͯ]/g, "").toLowerCase()
    .replace(/[^a-z0-9]+/g, "-").replace(/^-+|-+$/g, "").slice(0, 48).replace(/-+$/, "");
  const parts = [slug(model.airfield?.ident ?? model.airfield?.name ?? ""), model.kind, slug(model.name) || slug(model.id) || "chart"];
  if (model.revision != null) parts.push("r" + model.revision);
  return parts.filter(Boolean).join("-") + ".svg";
}

// ---------------------------------------------------------------------------------------------
// Layout.

function rectsOverlap(a, b, gap = 0) {
  return a.x < b.x + b.w + gap && b.x < a.x + a.w + gap && a.y < b.y + b.h + gap && b.y < a.y + a.h + gap;
}

/** Whether the segment from (x1, y1) to (x2, y2) crosses rectangle `r` (Liang–Barsky clipping). */
export function segmentCrossesRect(x1, y1, x2, y2, r) {
  let enter = 0, leave = 1;
  const dx = x2 - x1, dy = y2 - y1;
  for (const [p, q] of [[-dx, x1 - r.x], [dx, r.x + r.w - x1], [-dy, y1 - r.y], [dy, r.y + r.h - y1]]) {
    if (p === 0) {
      if (q < 0) return false;
      continue;
    }
    const t = q / p;
    if (p < 0) {
      if (t > leave) return false;
      if (t > enter) enter = t;
    } else {
      if (t < enter) return false;
      if (t < leave) leave = t;
    }
  }
  return true;
}

function circleMeetsRect(circle, rect) {
  const x = Math.max(rect.x, Math.min(circle.x, rect.x + rect.w)), y = Math.max(rect.y, Math.min(circle.y, rect.y + rect.h));
  return Math.hypot(x - circle.x, y - circle.y) < circle.r;
}

function inside(rect, bounds) {
  return rect.x >= bounds.x && rect.y >= bounds.y && rect.x + rect.w <= bounds.x + bounds.w && rect.y + rect.h <= bounds.y + bounds.h;
}

/**
 * Places labels one at a time at the first good candidate: inside the bounds, clear of labels
 * already placed and of reserved symbols, and crossing as few route segments as possible. Earlier
 * candidates win ties, so the result depends only on the input order.
 */
class LabelPlacer {
  constructor(bounds) {
    this.bounds = bounds;
    this.labels = [];
    this.obstacles = [];
    this.segments = [];
    /** Areas a label may cover if it must, such as landing zones and obstruction footprints. */
    this.areas = [];
  }

  score(rect, order) {
    let score = order;
    if (!inside(rect, this.bounds)) score += 1e6;
    for (const label of this.labels) if (rectsOverlap(rect, label.rect, 1.5)) score += 1e4;
    for (const obstacle of this.obstacles) if (rectsOverlap(rect, obstacle, 1)) score += 5e3;
    const padded = { x: rect.x - 1, y: rect.y - 1, w: rect.w + 2, h: rect.h + 2 };
    for (const [x1, y1, x2, y2] of this.segments) if (segmentCrossesRect(x1, y1, x2, y2, padded)) score += 40;
    for (const area of this.areas) if (area.r != null ? circleMeetsRect(area, rect) : rectsOverlap(rect, area)) score += 60;
    return score;
  }

  /** Places the best of `candidates`; a label that isn't `required` is dropped rather than overlap. */
  place(label, candidates, required = false) {
    let best = null, bestScore = Infinity;
    candidates.forEach((candidate, order) => {
      const score = this.score(candidate.rect, order * .5);
      if (score < bestScore) {
        best = candidate;
        bestScore = score;
      }
    });
    if (!best || !required && bestScore >= 5e3) return null;
    const placed = { ...label, ...best, overlaps: bestScore >= 5e3 };
    this.labels.push(placed);
    if (best.leader) this.segments.push([best.leader.x1, best.leader.y1, best.leader.x2, best.leader.y2]);
    return placed;
  }
}

/** A label's lines measured: `[{text, size, bold}]` with its box width and height. */
function measure(lines) {
  const sized = lines.filter(line => line.text).map(line => ({ ...line, height: line.size * 1.16 }));
  return { lines: sized, w: Math.max(...sized.map(line => textWidth(line.text, line.size, line.bold))) + 2,
    h: sized.reduce((sum, line) => sum + line.height, 0) };
}

/** Rectangles of size w × h around a symbol at (x, y): eight positions close by, then eight further out with a leader. */
function aroundPoint(x, y, w, h, gap) {
  const candidates = [];
  for (const [distance, leader] of [[gap, false], [gap + 26, true]]) {
    const diagonal = distance * .72;
    for (const [dx, dy, align] of [
      [distance, -h / 2, "start"], [diagonal, -diagonal - h, "start"], [diagonal, diagonal, "start"],
      [-distance - w, -h / 2, "end"], [-diagonal - w, -diagonal - h, "end"], [-diagonal - w, diagonal, "end"],
      [-w / 2, -distance - h, "middle"], [-w / 2, distance, "middle"]
    ]) {
      const rect = { x: x + dx, y: y + dy, w, h };
      const candidate = { rect, align };
      if (leader) {
        const nearX = Math.max(rect.x, Math.min(x, rect.x + rect.w)), nearY = Math.max(rect.y, Math.min(y, rect.y + rect.h));
        const length = Math.hypot(nearX - x, nearY - y);
        candidate.leader = { x1: x + (nearX - x) / length * (gap - 2), y1: y + (nearY - y) / length * (gap - 2), x2: nearX, y2: nearY };
      }
      candidates.push(candidate);
    }
  }
  return candidates;
}

/** The direction of travel on screen for a compass course: north is up. */
function screenDirection(course) {
  const radians = course * Math.PI / 180;
  return { x: Math.sin(radians), y: -Math.cos(radians) };
}

function legLabelLines(leg) {
  if (leg.type === "arc") {
    return [{ text: `${leg.turn === "right" ? "R" : "L"} ${formatCourse(leg.startCourseDegrees)}→${formatCourse(leg.endCourseDegrees)}`,
      size: 8.5, bold: false }, { text: `${formatDistance(leg.length)} b · r ${formatDistance(leg.radius)}`, size: 8.5, bold: false }];
  }
  return [{ text: `${formatCourse(leg.startCourseDegrees)} · ${formatDistance(leg.length)} b`, size: 8.5, bold: false }];
}

function pointLabelLines(point, model) {
  const name = { text: fitText(point.name, 10, 150, true), size: 10, bold: true };
  if (point.role === "zone") return [name, { text: "Surface Y " + formatNumber(point.y), size: 8.5 }];
  if (point.role === "gate") {
    const tolerance = point.verticalTolerance != null ? " ±" + formatNumber(point.verticalTolerance) : "";
    const lines = [name];
    if (point.fix) lines.push({ text: fitText("Fix " + point.fix, 8.5, 150), size: 8.5 });
    lines.push({ text: "Y " + formatNumber(point.y) + tolerance, size: 8.5 }, { text: formatSpeedLimit(point.speed), size: 8.5 });
    if (point.index === 0 && model.fedBy?.length) {
      lines.push({ text: fitText("from " + model.fedBy.join(", "), 8.5, 150), size: 8.5, italic: true });
    }
    return lines;
  }
  const lines = [name, { text: formatAltitudeWindow(point.minimum, point.maximum), size: 9, bold: true },
    { text: formatSpeedLimit(point.speed), size: 8.5 }];
  if (model.kind === "star" && point.index === model.points.length - 1 && model.feeds?.length) {
    lines.push({ text: fitText("→ " + model.feeds.map(feed => feed.name).join(", "), 8.5, 150), size: 8.5, italic: true });
  }
  return lines;
}

function planLayout(model) {
  const box = regions.plan;
  const extent = { minX: Infinity, maxX: -Infinity, minZ: Infinity, maxZ: -Infinity };
  const add = (x, z) => {
    extent.minX = Math.min(extent.minX, x);
    extent.maxX = Math.max(extent.maxX, x);
    extent.minZ = Math.min(extent.minZ, z);
    extent.maxZ = Math.max(extent.maxZ, z);
  };
  for (const point of [...model.points, ...model.path]) add(point.x, point.z);
  for (const leg of model.legs) for (const point of legDrawPoints(leg)) add(point.x, point.z);
  if (model.routeZone) {
    add(model.routeZone.x - model.routeZone.radius, model.routeZone.z - model.routeZone.radius);
    add(model.routeZone.x + model.routeZone.radius, model.routeZone.z + model.routeZone.radius);
  }
  // Room around the route for labels, the north arrow, the scale bar and the grid values.
  const pad = { x: 70, y: 58 };
  const spanX = Math.max(extent.maxX - extent.minX, minimumPlanSpan), spanZ = Math.max(extent.maxZ - extent.minZ, minimumPlanSpan);
  const scale = Math.min((box.w - 2 * pad.x) / spanX, (box.h - 2 * pad.y) / spanZ);
  const centreX = (extent.minX + extent.maxX) / 2, centreZ = (extent.minZ + extent.maxZ) / 2;
  const project = (x, z) => ({ x: box.x + box.w / 2 + (x - centreX) * scale, y: box.y + box.h / 2 + (z - centreZ) * scale });
  const view = { minX: centreX - box.w / 2 / scale, maxX: centreX + box.w / 2 / scale,
    minZ: centreZ - box.h / 2 / scale, maxZ: centreZ + box.h / 2 / scale };
  const inner = { x: box.x + 4, y: box.y + 4, w: box.w - 8, h: box.h - 8 };
  const placer = new LabelPlacer(inner);

  // Grid values along the top and left edges, every round number of blocks.
  const gridStep = niceStep(view.maxX - view.minX, 6);
  const grid = { step: gridStep, x: [], z: [] };
  for (const x of ticks(view.minX, view.maxX, gridStep)) {
    const at = project(x, 0).x;
    if (at < box.x + 26 || at > box.x + box.w - 60) continue;
    const text = "X " + formatNumber(x);
    const rect = { x: at - textWidth(text, 7.5) / 2, y: box.y + 3, w: textWidth(text, 7.5), h: 9 };
    grid.x.push({ value: x, at, text, rect });
    placer.obstacles.push(rect);
  }
  for (const z of ticks(view.minZ, view.maxZ, gridStep)) {
    const at = project(0, z).y;
    if (at < box.y + 20 || at > box.y + box.h - 44) continue;
    const text = "Z " + formatNumber(z);
    const rect = { x: box.x + 7, y: at - 5, w: textWidth(text, 7.5), h: 9 };
    grid.z.push({ value: z, at, text, rect });
    placer.obstacles.push(rect);
  }

  // North arrow at the top right and a scale bar at the bottom left.
  const north = { x: box.x + box.w - 26, y: box.y + 10 };
  placer.obstacles.push({ x: north.x - 12, y: north.y - 2, w: 24, h: 44 });
  const barBlocks = scaleBarLength(box.w * .28 / scale);
  const lead = Math.round(barBlocks / 10 ** Math.floor(Math.log10(barBlocks) + 1e-9));
  const scaleBar = { x: box.x + 14, y: box.y + box.h - 26, blocks: barBlocks, length: barBlocks * scale,
    segments: lead === 5 ? 5 : 2, label: formatDistance(barBlocks) + (barBlocks === 1 ? " block" : " blocks") };
  placer.obstacles.push({ x: scaleBar.x - 4, y: scaleBar.y - 4, w: scaleBar.length + 12 + textWidth(scaleBar.label, 8), h: 24 });

  // Legs: exact SVG arcs, direction arrows, and the route's segments for label placement.
  const legs = [];
  const legByGate = new Map(model.legs.map(leg => [leg.gate, leg]));
  for (let index = 1; index < model.points.length; index++) {
    const from = model.points[index - 1], to = model.points[index];
    const leg = legByGate.get(index) ?? { gate: index, type: "straight", start: from, end: to,
      length: Math.hypot(to.x - from.x, to.z - from.z), startCourseDegrees: null, endCourseDegrees: null, missing: true };
    const start = project(leg.start.x, leg.start.z), end = project(leg.end.x, leg.end.z);
    const drawn = legDrawPoints(leg).map(point => project(point.x, point.z));
    for (let step = 1; step < drawn.length; step++) {
      placer.segments.push([drawn[step - 1].x, drawn[step - 1].y, drawn[step].x, drawn[step].y]);
    }
    const shape = { gate: index, type: leg.type, start, end, length: leg.length, screenLength: leg.length * scale, leg, missing: !!leg.missing };
    if (leg.type === "arc") {
      // An arc longer than a half turn is drawn as two halves, so neither half is ambiguous.
      const radius = leg.radius * scale;
      const sweep = leg.turn === "right" ? 1 : 0;
      const pieces = leg.sweepDegrees > 180 ? [pointAt(leg, .5), leg.end] : [leg.end];
      shape.turn = leg.turn;
      shape.sweepFlag = sweep;
      shape.arcs = pieces.map(point => {
        const target = point === leg.end ? end : project(point.x, point.z);
        return { radius, largeArc: 0, sweep, x: target.x, y: target.y };
      });
    }
    if (leg.length * scale >= 34 && leg.startCourseDegrees != null) {
      const middle = pointAt(leg, .5);
      const at = project(middle.x, middle.z);
      shape.arrow = { x: at.x, y: at.y, course: leg.type === "arc" ? courseAt(leg, .5) : leg.startCourseDegrees };
      placer.obstacles.push({ x: at.x - 6, y: at.y - 6, w: 12, h: 12 });
    }
    legs.push(shape);
  }

  // Fix, gate and departure symbols.
  const symbols = model.points.map(point => {
    const at = project(point.x, point.z);
    const shape = point.role === "zone" ? "start" : point.role === "gate" && !point.id ? "gate" : "fix";
    const symbol = { index: point.index, x: at.x, y: at.y, shape, heading: point.heading ?? null };
    placer.obstacles.push({ x: at.x - 7, y: at.y - 7, w: 14, h: 14 });
    if (point.role === "gate" && point.heading != null) {
      const direction = screenDirection(point.heading);
      const tip = { x: at.x + direction.x * 17, y: at.y + direction.y * 17 };
      symbol.tick = tip;
      placer.segments.push([at.x, at.y, tip.x, tip.y]);
    }
    return symbol;
  });

  const zones = model.zones.map(zone => {
    const at = project(zone.x, zone.z);
    return { ...zone, cx: at.x, cy: at.y, r: Math.max(zone.radius * scale, 2.5) };
  }).filter(zone => zone.role === "airfield"
    // The airfield's other zones are context, listed in the notes: draw them only when they fit, not as fragments at the edge.
    ? zone.cx - zone.r >= box.x && zone.cx + zone.r <= box.x + box.w && zone.cy - zone.r >= box.y && zone.cy + zone.r <= box.y + box.h
    : zone.cx + zone.r > box.x && zone.cx - zone.r < box.x + box.w && zone.cy + zone.r > box.y && zone.cy - zone.r < box.y + box.h);

  const obstructions = [];
  for (const item of model.obstructions) {
    const reach = item.buffer;
    const bounds = item.type === "cylinder"
      ? { minX: item.x - item.radius - reach, maxX: item.x + item.radius + reach, minZ: item.z - item.radius - reach, maxZ: item.z + item.radius + reach }
      : { minX: item.minX - reach, maxX: item.maxX + reach, minZ: item.minZ - reach, maxZ: item.maxZ + reach };
    if (bounds.maxX < view.minX || bounds.minX > view.maxX || bounds.maxZ < view.minZ || bounds.minZ > view.maxZ) continue;
    if (item.type === "cylinder") {
      const at = project(item.x, item.z);
      obstructions.push({ ...item, cx: at.x, cy: at.y, r: Math.max(item.radius * scale, 1.5), buffered: (item.radius + reach) * scale });
    } else {
      const low = project(item.minX, item.minZ), high = project(item.maxX, item.maxZ);
      obstructions.push({ ...item, rect: { x: low.x, y: low.y, w: Math.max(high.x - low.x, 1.5), h: Math.max(high.y - low.y, 1.5) },
        bufferRect: { x: low.x - reach * scale, y: low.y - reach * scale, w: high.x - low.x + 2 * reach * scale,
          h: high.y - low.y + 2 * reach * scale } });
    }
  }

  for (const zone of zones) placer.areas.push({ x: zone.cx, y: zone.cy, r: zone.r + 2 });
  for (const item of obstructions) placer.areas.push(item.rect ?? { x: item.cx, y: item.cy, r: item.r + 1 });

  // Labels in priority order: route points, legs, zones, then obstructions.
  const labels = [];
  for (const [index, point] of model.points.entries()) {
    const symbol = symbols[index];
    const measured = measure(pointLabelLines(point, model));
    const placed = placer.place({ type: "point", index, ...measured },
      aroundPoint(symbol.x, symbol.y, measured.w, measured.h, 10), true);
    labels.push(placed);
  }
  for (const shape of legs) {
    if (shape.missing || shape.leg.startCourseDegrees == null || shape.screenLength < 40) continue;
    const measured = measure(legLabelLines(shape.leg));
    const candidates = [];
    for (const fraction of [.5, .32, .68, .2, .8]) {
      const point = pointAt(shape.leg, fraction);
      const at = project(point.x, point.z);
      let normal;
      if (shape.type === "arc") {
        const centre = project(shape.leg.centerX, shape.leg.centerZ);
        const length = Math.hypot(at.x - centre.x, at.y - centre.y) || 1;
        normal = { x: (at.x - centre.x) / length, y: (at.y - centre.y) / length };
      } else {
        const direction = screenDirection(shape.leg.startCourseDegrees);
        normal = { x: -direction.y, y: direction.x };
      }
      for (const side of [1, -1]) {
        const offset = 5 + Math.abs(normal.x) * measured.w / 2 + Math.abs(normal.y) * measured.h / 2;
        const cx = at.x + normal.x * side * offset, cy = at.y + normal.y * side * offset;
        candidates.push({ rect: { x: cx - measured.w / 2, y: cy - measured.h / 2, w: measured.w, h: measured.h }, align: "middle" });
      }
    }
    const placed = placer.place({ type: "leg", gate: shape.gate, ...measured }, candidates);
    if (placed) labels.push(placed);
  }
  for (const zone of zones) {
    if (zone.role === "departure") continue;
    const measured = measure([{ text: fitText(zone.name, 8.5, 130, true), size: 8.5, bold: true },
      { text: zone.role === "landing" ? "Touchdown Y " + formatNumber(zone.y) : "", size: 8 }]);
    const reach = zone.r + 4;
    const placed = placer.place({ type: "zone", id: zone.id, color: colors.zone, ...measured }, [
      { rect: { x: zone.cx - measured.w / 2, y: zone.cy + reach, w: measured.w, h: measured.h }, align: "middle" },
      { rect: { x: zone.cx - measured.w / 2, y: zone.cy - reach - measured.h, w: measured.w, h: measured.h }, align: "middle" },
      { rect: { x: zone.cx + reach * .75, y: zone.cy + reach * .6, w: measured.w, h: measured.h }, align: "start" },
      { rect: { x: zone.cx - reach * .75 - measured.w, y: zone.cy + reach * .6, w: measured.w, h: measured.h }, align: "end" },
      { rect: { x: zone.cx + reach, y: zone.cy - measured.h / 2, w: measured.w, h: measured.h }, align: "start" },
      { rect: { x: zone.cx - reach - measured.w, y: zone.cy - measured.h / 2, w: measured.w, h: measured.h }, align: "end" }
    ]);
    if (placed) labels.push(placed);
  }
  for (const item of obstructions) {
    const measured = measure([{ text: fitText(item.name, 8.5, 120, true), size: 8.5, bold: true },
      { text: `Y ${formatNumber(item.minY)}–${formatNumber(item.maxY)}`, size: 8 }]);
    const area = item.rect ?? { x: item.cx - item.r, y: item.cy - item.r, w: 2 * item.r, h: 2 * item.r };
    const outer = item.bufferRect ?? { x: item.cx - item.buffered, y: item.cy - item.buffered, w: 2 * item.buffered, h: 2 * item.buffered };
    const middleX = area.x + area.w / 2 - measured.w / 2;
    const placed = placer.place({ type: "obstruction", id: item.id, color: colors.hazard, ...measured }, [
      { rect: { x: middleX, y: outer.y + outer.h + 2, w: measured.w, h: measured.h }, align: "middle" },
      { rect: { x: middleX, y: outer.y - 2 - measured.h, w: measured.w, h: measured.h }, align: "middle" },
      { rect: { x: outer.x + outer.w + 3, y: area.y + area.h / 2 - measured.h / 2, w: measured.w, h: measured.h }, align: "start" },
      { rect: { x: outer.x - 3 - measured.w, y: area.y + area.h / 2 - measured.h / 2, w: measured.w, h: measured.h }, align: "end" }
    ]);
    if (placed) labels.push(placed);
  }
  return { box, scale, project, view, grid, north, scaleBar, legs, symbols, zones, obstructions, labels };
}

function profileLayout(model) {
  const box = regions.profile;
  const plot = { x: box.x + 54, y: box.y + 44, w: box.w - 54 - 18, h: box.h - 44 - 40 };
  const values = [];
  for (const point of model.points) {
    values.push(point.nominal);
    if (point.minimum != null) values.push(point.minimum);
    if (point.maximum != null) values.push(point.maximum);
    if (point.verticalTolerance != null) values.push(point.y - point.verticalTolerance, point.y + point.verticalTolerance);
  }
  for (const point of model.path) values.push(point.y);
  if (model.routeZone) values.push(model.routeZone.y);
  let low = Math.min(...values), high = Math.max(...values);
  if (high - low < 12) {
    const middle = (high + low) / 2;
    low = middle - 6;
    high = middle + 6;
  }
  const altitudeStep = niceStep(high - low, 5);
  low = Math.floor(low / altitudeStep - 1e-9) * altitudeStep;
  high = Math.ceil(high / altitudeStep + 1e-9) * altitudeStep;
  const length = Math.max(model.length, ...model.points.map(point => point.distance), 0);
  const span = length > 0 ? length : 1;
  const x = distance => plot.x + distance / span * plot.w;
  const y = altitude => plot.y + (high - altitude) / (high - low) * plot.h;
  const distanceStep = niceStep(span, 7);
  const axis = {
    altitude: ticks(low, high, altitudeStep).map(value => ({ value, at: y(value), text: formatNumber(value) })),
    distance: ticks(0, span, distanceStep).filter(value => value <= length || length === 0 && value === 0)
      .map(value => ({ value, at: x(value), text: formatNumber(value) }))
  };
  const placer = new LabelPlacer({ x: box.x + 2, y: box.y + 14, w: box.w - 4, h: box.h - 16 });
  for (const tick of axis.altitude) placer.obstacles.push({ x: plot.x - 30, y: tick.at - 5, w: 26, h: 10 });

  // Point names above the plot, in two rows; a number stands in where a name doesn't fit.
  const names = [];
  // The panel's title holds the top left corner.
  const taken = [{ rect: { x: box.x + 4, y: box.y + 3, w: textWidth("VERTICAL PROFILE", 7.5, true) + 10, h: 10 } }];
  const rows = [box.y + 20, box.y + 32];
  for (const point of model.points) {
    const at = x(point.distance);
    let placed = null;
    for (const text of [fitText(point.name, 8, 92, true), String(point.index + 1)]) {
      const width = textWidth(text, 8, true);
      for (const row of rows) {
        const rect = { x: Math.min(Math.max(at - width / 2, box.x + 4), box.x + box.w - 4 - width), y: row - 8, w: width, h: 10 };
        if (![...taken, ...names].some(name => rectsOverlap(rect, name.rect, 3))) {
          placed = { index: point.index, text, x: rect.x + width / 2, baseline: row, rect };
          break;
        }
      }
      if (placed) break;
    }
    if (placed) names.push(placed);
  }
  for (const name of names) placer.obstacles.push(name.rect);

  const markers = model.points.map(point => ({ index: point.index, x: x(point.distance), y: y(point.nominal) }));
  for (const marker of markers) placer.obstacles.push({ x: marker.x - 3, y: marker.y - 3, w: 6, h: 6 });
  const path = (model.path.length >= 2 ? model.path : model.points.map(point => ({ distance: point.distance, y: point.nominal })))
    .map(point => ({ x: x(point.distance), y: y(point.y) }));
  for (let index = 1; index < path.length; index++) {
    placer.segments.push([path[index - 1].x, path[index - 1].y, path[index].x, path[index].y]);
  }

  let surface = null;
  if (model.routeZone && model.routeZone.y >= low && model.routeZone.y <= high) {
    const text = (model.kind === "sid" ? "Departure surface Y " : "Touchdown Y ") + formatNumber(model.routeZone.y);
    const width = textWidth(text, 8);
    // At the end of the plot where the route is higher above the surface, clear of the route's points.
    const first = model.points[0].nominal, last = model.points.at(-1).nominal;
    const left = Math.abs(first - model.routeZone.y) > Math.abs(last - model.routeZone.y);
    surface = { y: y(model.routeZone.y), text, x: left ? plot.x + 6 : plot.x + plot.w - 6 - width, baseline: y(model.routeZone.y) - 3 };
    placer.obstacles.push({ x: surface.x, y: surface.baseline - 8, w: width, h: 10 });
  }

  // Altitude windows at the route's points, or each gate's altitude ± its vertical tolerance.
  const windows = [];
  const band = [];
  for (const point of model.points) {
    const at = x(point.distance);
    let window = null;
    if (point.role === "gate" && point.verticalTolerance != null) {
      window = { index: point.index, kind: "tolerance", x: at, top: y(point.y + point.verticalTolerance),
        bottom: y(point.y - point.verticalTolerance), level: y(point.y),
        text: formatNumber(point.y) + " ±" + formatNumber(point.verticalTolerance) };
      band.push(window);
    } else {
      const kind = windowKind(point.minimum, point.maximum);
      if (kind) {
        window = { index: point.index, kind, x: at, text: formatAltitudeWindow(point.minimum, point.maximum),
          top: point.maximum != null ? y(point.maximum) : null, bottom: point.minimum != null ? y(point.minimum) : null };
      }
    }
    if (!window) continue;
    const top = window.top ?? window.bottom, bottom = window.bottom ?? window.top;
    placer.obstacles.push({ x: at - 7, y: top - 9, w: 14, h: bottom - top + 18 });
    windows.push(window);
  }
  for (const window of windows) {
    const width = textWidth(window.text, 8.5, true) + 2;
    const level = window.kind === "below" ? window.top : window.kind === "above" ? window.bottom
      : window.kind === "tolerance" ? window.level : ((window.top + window.bottom) / 2);
    const label = { type: "window", index: window.index, lines: [{ text: window.text, size: 8.5, bold: true, height: 10 }], w: width, h: 10 };
    const candidates = [[window.x + 9, level - 5, "start"], [window.x - 9 - width, level - 5, "end"],
      [window.x - width / 2, Math.min(window.top ?? level, level) - 22, "middle"],
      [window.x - width / 2, Math.max(window.bottom ?? level, level) + 12, "middle"],
      // Beside the glyph's top or bottom, clear of a path that passes through its middle.
      [window.x + 9, Math.min(window.top ?? level, level) - 12, "start"],
      [window.x + 9, Math.max(window.bottom ?? level, level) + 2, "start"]]
      .map(([left, top, align]) => ({ rect: { x: left, y: top, w: width, h: 10 }, align }));
    window.label = placer.place(label, candidates);
  }
  return { box, plot, low, high, length, x, y, axis, names, markers, path, windows, band, surface };
}

/** Positions of every chart element on the page, for drawing and for tests. */
export function layoutChart(model) {
  return { plan: planLayout(model), profile: profileLayout(model) };
}

// ---------------------------------------------------------------------------------------------
// SVG output.

/** A number for an SVG attribute: at most two decimals, never `-0`. */
function n(value) {
  const rounded = Math.round(value * 100) / 100;
  return String(rounded === 0 ? 0 : rounded);
}

function attributes(map) {
  let text = "";
  for (const [name, value] of Object.entries(map)) {
    if (value == null || value === false) continue;
    text += ` ${name}="${typeof value === "number" ? n(value) : escapeXml(value)}"`;
  }
  return text;
}

function tag(name, map, ...children) {
  const content = children.flat().filter(child => child != null && child !== "").join("");
  return content ? `<${name}${attributes(map)}>${content}</${name}>` : `<${name}${attributes(map)}/>`;
}

const halo = { stroke: colors.paper, "stroke-width": 2.6, "stroke-linejoin": "round", "paint-order": "stroke" };

function textElement(x, y, text, { size = 9, bold = false, italic = false, anchor = "start", fill = colors.ink, haloed = false,
  extra = {} } = {}) {
  if (!text) return "";
  return `<text${attributes({ x, y, "font-size": size, "font-weight": bold ? "bold" : null, "font-style": italic ? "italic" : null,
    "text-anchor": anchor === "start" ? null : anchor, fill, ...(haloed ? halo : {}), ...extra })}>${escapeXml(text)}</text>`;
}

/** A placed label's lines inside its box, aligned to the side facing its symbol. */
function labelElement(label, fill = colors.ink) {
  if (!label) return "";
  const { rect, align = "start" } = label;
  const x = align === "start" ? rect.x + 1 : align === "end" ? rect.x + rect.w - 1 : rect.x + rect.w / 2;
  let top = rect.y;
  const parts = [];
  if (label.leader) {
    parts.push(tag("line", { x1: label.leader.x1, y1: label.leader.y1, x2: label.leader.x2, y2: label.leader.y2,
      stroke: colors.soft, "stroke-width": .6 }));
  }
  for (const line of label.lines) {
    parts.push(textElement(x, top + line.size * .9, line.text, { size: line.size, bold: line.bold, italic: line.italic,
      anchor: align, fill: label.color ?? fill, haloed: true }));
    top += line.height;
  }
  return parts.join("");
}

function headerElements(model) {
  const { header } = regions;
  const names = kindNames[model.kind];
  const right = header.x + header.w - 12;
  const facts = [["DIMENSION", fitText(model.dimension, 10, 260, true)],
    ["REVISION", model.revision == null ? "—" : String(model.revision)],
    ["ROUTE LENGTH", formatDistance(model.length) + " blocks"]];
  const factWidth = Math.max(...facts.map(([label, value]) => textWidth(label + "  ", 7.5) + textWidth(value, 10, true)));
  const airfield = model.airfield
    ? (model.airfield.name ?? `Airfield ${model.airfield.id}`) + (model.airfield.ident ? ` (${model.airfield.ident})` : "")
    : "No airfield";
  const nameWidth = right - factWidth - 30 - (header.x + 96);
  return [
    tag("rect", { x: header.x + 10, y: header.y + 10, width: 72, height: 52, fill: colors.ink }),
    textElement(header.x + 46, header.y + 39, names.badge, { size: names.badge.length > 3 ? 18 : 20, bold: true, anchor: "middle", fill: colors.paper }),
    textElement(header.x + 46, header.y + 54, names.word, { size: 7.5, bold: true, anchor: "middle", fill: colors.paper,
      extra: { "letter-spacing": .6 } }),
    textElement(header.x + 96, header.y + 34, fitText(model.name, 22, nameWidth, true), { size: 22, bold: true }),
    textElement(header.x + 96, header.y + 56, fitText(`${names.long} · ${airfield}`, 12, nameWidth), { size: 12, fill: colors.soft }),
    ...facts.map(([label, value], index) => `<text${attributes({ x: right, y: header.y + 24 + index * 17, "text-anchor": "end" })}>`
      + `<tspan${attributes({ "font-size": 7.5, fill: colors.faint, "letter-spacing": .4 })}>${escapeXml(label)}</tspan>`
      + `<tspan${attributes({ dx: 6, "font-size": 10, "font-weight": "bold", fill: colors.ink })}>${escapeXml(value)}</tspan></text>`),
    tag("line", { x1: header.x, y1: header.y + header.h, x2: header.x + header.w, y2: header.y + header.h, stroke: colors.ink, "stroke-width": 1 })
  ];
}

function planElements(model, plan, prefix) {
  const { box } = plan;
  const parts = [tag("rect", { x: box.x, y: box.y, width: box.w, height: box.h, fill: colors.paper })];
  const clipped = [];
  for (const line of plan.grid.x) {
    clipped.push(tag("line", { x1: line.at, y1: box.y, x2: line.at, y2: box.y + box.h, stroke: colors.grid, "stroke-width": .6 }));
  }
  for (const line of plan.grid.z) {
    clipped.push(tag("line", { x1: box.x, y1: line.at, x2: box.x + box.w, y2: line.at, stroke: colors.grid, "stroke-width": .6 }));
  }
  for (const item of plan.obstructions) {
    const common = { fill: `url(#${prefix}-hatch)`, stroke: colors.hazard, "stroke-width": 1.1 };
    const buffer = { fill: "none", stroke: colors.hazard, "stroke-width": .7, "stroke-dasharray": "4 3" };
    if (item.type === "cylinder") {
      if (item.buffer > 0) clipped.push(tag("circle", { cx: item.cx, cy: item.cy, r: item.buffered, ...buffer }));
      clipped.push(tag("circle", { class: "chart-obstruction", cx: item.cx, cy: item.cy, r: item.r, ...common }));
    } else {
      if (item.buffer > 0) {
        clipped.push(tag("rect", { x: item.bufferRect.x, y: item.bufferRect.y, width: item.bufferRect.w, height: item.bufferRect.h, ...buffer }));
      }
      clipped.push(tag("rect", { class: "chart-obstruction", x: item.rect.x, y: item.rect.y, width: item.rect.w, height: item.rect.h, ...common }));
    }
  }
  for (const zone of plan.zones) {
    const own = zone.role !== "airfield";
    clipped.push(tag("circle", { class: `chart-zone ${zone.role}`, cx: zone.cx, cy: zone.cy, r: zone.r,
      fill: own ? colors.zoneFill : "none", stroke: colors.zone, "stroke-width": own ? 2.2 : 1.1 }));
    const arm = Math.min(4, zone.r * .6);
    clipped.push(tag("path", { d: `M${n(zone.cx - arm)} ${n(zone.cy)}H${n(zone.cx + arm)}M${n(zone.cx)} ${n(zone.cy - arm)}V${n(zone.cy + arm)}`,
      stroke: colors.zone, "stroke-width": .9 }));
  }
  for (const leg of plan.legs) {
    let d = `M${n(leg.start.x)} ${n(leg.start.y)}`;
    if (leg.arcs) for (const arc of leg.arcs) d += `A${n(arc.radius)} ${n(arc.radius)} 0 ${arc.largeArc} ${arc.sweep} ${n(arc.x)} ${n(arc.y)}`;
    else d += `L${n(leg.end.x)} ${n(leg.end.y)}`;
    clipped.push(tag("path", { class: "chart-leg", "data-gate": leg.gate, "data-turn": leg.turn ?? null, d, fill: "none",
      stroke: colors.ink, "stroke-width": 1.8, "stroke-linejoin": "round", "stroke-dasharray": leg.missing ? "5 3" : null }));
    if (leg.arrow) {
      const direction = screenDirection(leg.arrow.course);
      const side = { x: -direction.y, y: direction.x };
      const { x, y } = leg.arrow;
      clipped.push(tag("path", { d: `M${n(x + direction.x * 5.5)} ${n(y + direction.y * 5.5)}L${n(x - direction.x * 4 + side.x * 3.6)} `
        + `${n(y - direction.y * 4 + side.y * 3.6)}L${n(x - direction.x * 4 - side.x * 3.6)} ${n(y - direction.y * 4 - side.y * 3.6)}Z`,
      fill: colors.ink }));
    }
  }
  for (const symbol of plan.symbols) {
    if (symbol.tick) {
      // The nose heading: a thin tick with an open head, unlike the filled arrows along the route.
      const direction = { x: (symbol.tick.x - symbol.x) / 17, y: (symbol.tick.y - symbol.y) / 17 };
      const side = { x: -direction.y, y: direction.x };
      const { x, y } = symbol.tick;
      clipped.push(tag("path", { class: "chart-heading", d: `M${n(symbol.x + direction.x * 5)} ${n(symbol.y + direction.y * 5)}L${n(x)} ${n(y)}`
        + `M${n(x - direction.x * 3.5 + side.x * 3)} ${n(y - direction.y * 3.5 + side.y * 3)}L${n(x)} ${n(y)}`
        + `L${n(x - direction.x * 3.5 - side.x * 3)} ${n(y - direction.y * 3.5 - side.y * 3)}`,
      fill: "none", stroke: colors.window, "stroke-width": 1.2, "stroke-linecap": "round", "stroke-linejoin": "round" }));
    }
    const shared = { class: `chart-point ${symbol.shape}`, "data-index": symbol.index };
    if (symbol.shape === "fix") {
      clipped.push(tag("path", { ...shared, d: `M${n(symbol.x)} ${n(symbol.y - 6.5)}L${n(symbol.x + 5.8)} ${n(symbol.y + 3.6)}`
        + `L${n(symbol.x - 5.8)} ${n(symbol.y + 3.6)}Z`, fill: colors.paper, stroke: colors.ink, "stroke-width": 1.4 }));
    } else if (symbol.shape === "gate") {
      clipped.push(tag("circle", { ...shared, cx: symbol.x, cy: symbol.y, r: 4.6, fill: colors.paper, stroke: colors.ink, "stroke-width": 1.4 }));
    } else {
      clipped.push(tag("circle", { ...shared, cx: symbol.x, cy: symbol.y, r: 3.4, fill: colors.ink }));
    }
  }
  for (const label of plan.labels) clipped.push(labelElement(label));
  parts.push(tag("g", { "clip-path": `url(#${prefix}-plan)` }, clipped));
  for (const line of plan.grid.x) {
    parts.push(tag("line", { x1: line.at, y1: box.y, x2: line.at, y2: box.y + 3, stroke: colors.faint, "stroke-width": .8 }),
      textElement(line.at, box.y + 11, line.text, { size: 7.5, anchor: "middle", fill: colors.faint, haloed: true }));
  }
  for (const line of plan.grid.z) {
    parts.push(tag("line", { x1: box.x, y1: line.at, x2: box.x + 4, y2: line.at, stroke: colors.faint, "stroke-width": .8 }),
      textElement(box.x + 7, line.at + 2.7, line.text, { size: 7.5, fill: colors.faint, haloed: true }));
  }
  const { north, scaleBar } = plan;
  parts.push(tag("g", { class: "chart-north" },
    textElement(north.x, north.y + 9, "N", { size: 11, bold: true, anchor: "middle" }),
    tag("path", { d: `M${n(north.x)} ${n(north.y + 13)}L${n(north.x - 7)} ${n(north.y + 38)}L${n(north.x)} ${n(north.y + 32)}Z`, fill: colors.ink }),
    tag("path", { d: `M${n(north.x)} ${n(north.y + 13)}L${n(north.x + 7)} ${n(north.y + 38)}L${n(north.x)} ${n(north.y + 32)}Z`,
      fill: colors.paper, stroke: colors.ink, "stroke-width": .9, "stroke-linejoin": "round" })));
  const segment = scaleBar.length / scaleBar.segments;
  const bar = [];
  for (let index = 0; index < scaleBar.segments; index++) {
    bar.push(tag("rect", { x: scaleBar.x + index * segment, y: scaleBar.y, width: segment, height: 4.5,
      fill: index % 2 ? colors.paper : colors.ink, stroke: colors.ink, "stroke-width": .7 }));
  }
  parts.push(tag("g", { class: "chart-scale", "data-blocks": scaleBar.blocks },
    tag("rect", { x: scaleBar.x - 6, y: scaleBar.y - 5, width: scaleBar.length + 12 + textWidth(scaleBar.label, 8) / 2, height: 24,
      fill: colors.paper }), bar,
    textElement(scaleBar.x, scaleBar.y + 15, "0", { size: 8, anchor: "middle" }),
    textElement(scaleBar.x + scaleBar.length, scaleBar.y + 15, scaleBar.label, { size: 8, anchor: "middle" })));
  parts.push(tag("rect", { x: box.x, y: box.y, width: box.w, height: box.h, fill: "none", stroke: colors.ink, "stroke-width": 1 }));
  return parts;
}

function windowGlyph(window) {
  const { x } = window;
  const bar = level => tag("line", { x1: x - 6, y1: level, x2: x + 6, y2: level, stroke: colors.window, "stroke-width": 2 });
  const chevron = (level, up) => tag("path", { d: `M${n(x - 4.5)} ${n(level + (up ? -2.5 : 2.5))}L${n(x)} ${n(level + (up ? -7 : 7))}`
    + `L${n(x + 4.5)} ${n(level + (up ? -2.5 : 2.5))}`, fill: "none", stroke: colors.window, "stroke-width": 1.4 });
  const shared = { class: `chart-window ${window.kind}`, "data-index": window.index };
  switch (window.kind) {
    case "above": return tag("g", shared, bar(window.bottom), chevron(window.bottom, true));
    case "below": return tag("g", shared, bar(window.top), chevron(window.top, false));
    case "between": return tag("g", shared, tag("rect", { x: x - 6, y: window.top, width: 12, height: window.bottom - window.top,
      fill: colors.windowFill }), tag("line", { x1: x, y1: window.top, x2: x, y2: window.bottom, stroke: colors.window, "stroke-width": 1 }),
    bar(window.top), bar(window.bottom));
    case "at": return tag("g", shared, bar(window.top), chevron(window.top - 12, false), chevron(window.top + 12, true));
    default: return tag("g", shared, tag("line", { x1: x, y1: window.top, x2: x, y2: window.bottom, stroke: colors.soft, "stroke-width": 1 }),
      tag("line", { x1: x - 4, y1: window.top, x2: x + 4, y2: window.top, stroke: colors.soft, "stroke-width": 1 }),
      tag("line", { x1: x - 4, y1: window.bottom, x2: x + 4, y2: window.bottom, stroke: colors.soft, "stroke-width": 1 }));
  }
}

function profileElements(model, profile) {
  const { box, plot } = profile;
  const parts = [tag("rect", { x: box.x, y: box.y, width: box.w, height: box.h, fill: colors.paper, stroke: colors.ink, "stroke-width": 1 }),
    textElement(box.x + 8, box.y + 11, "VERTICAL PROFILE", { size: 7.5, bold: true, fill: colors.soft, extra: { "letter-spacing": .6 } })];
  for (const tick of profile.axis.altitude) {
    parts.push(tag("line", { x1: plot.x, y1: tick.at, x2: plot.x + plot.w, y2: tick.at, stroke: colors.grid, "stroke-width": .7 }),
      textElement(plot.x - 5, tick.at + 3, tick.text, { size: 8, anchor: "end", fill: colors.soft }));
  }
  for (const tick of profile.axis.distance) {
    parts.push(tag("line", { x1: tick.at, y1: plot.y, x2: tick.at, y2: plot.y + plot.h, stroke: colors.grid, "stroke-width": .7 }),
      textElement(tick.at, plot.y + plot.h + 12, tick.text, { size: 8, anchor: "middle", fill: colors.soft }));
  }
  parts.push(tag("path", { d: `M${n(plot.x)} ${n(plot.y)}V${n(plot.y + plot.h)}H${n(plot.x + plot.w)}`, fill: "none", stroke: colors.ink,
    "stroke-width": .9 }));
  parts.push(textElement(plot.x + plot.w / 2, plot.y + plot.h + 27, "Distance along route (blocks)", { size: 8.5, anchor: "middle", fill: colors.soft }),
    textElement(0, 0, "Altitude (Y)", { size: 8.5, anchor: "middle", fill: colors.soft,
      extra: { transform: `translate(${n(box.x + 14)} ${n(plot.y + plot.h / 2)}) rotate(-90)` } }));
  for (const name of profile.names) {
    const marker = profile.markers[name.index];
    parts.push(tag("line", { x1: marker.x, y1: name.baseline + 3, x2: marker.x, y2: plot.y + plot.h, stroke: colors.rule,
      "stroke-width": .7, "stroke-dasharray": "2 2" }), textElement(name.x, name.baseline, name.text, { size: 8, bold: true, anchor: "middle" }));
  }
  if (profile.band.length >= 2) {
    const upper = profile.band.map(window => `${n(window.x)} ${n(window.top)}`);
    const lower = profile.band.map(window => `${n(window.x)} ${n(window.bottom)}`).reverse();
    parts.push(tag("path", { class: "chart-tolerance", d: `M${upper.join("L")}L${lower.join("L")}Z`, fill: colors.band }));
  }
  if (profile.surface) {
    parts.push(tag("line", { x1: plot.x, y1: profile.surface.y, x2: plot.x + plot.w, y2: profile.surface.y, stroke: colors.zone,
      "stroke-width": 1, "stroke-dasharray": "6 3" }), textElement(profile.surface.x, profile.surface.baseline, profile.surface.text,
      { size: 8, fill: colors.zone, haloed: true }));
  }
  for (const window of profile.windows) parts.push(windowGlyph(window));
  parts.push(tag("path", { class: "chart-nominal", d: "M" + profile.path.map(point => `${n(point.x)} ${n(point.y)}`).join("L"),
    fill: "none", stroke: colors.ink, "stroke-width": 1.6, "stroke-linejoin": "round" }));
  for (const marker of profile.markers) parts.push(tag("circle", { cx: marker.x, cy: marker.y, r: 2.6, fill: colors.ink }));
  for (const window of profile.windows) {
    if (window.label) parts.push(labelElement(window.label, window.kind === "tolerance" ? colors.soft : colors.window));
  }
  return parts;
}

function routeColumns(model) {
  const approach = model.kind === "approach";
  return approach
    ? [["#", 18, "middle"], ["Gate", 96, "start"], ["Course", 70, "start"], ["Dist", 34, "end"], ["Altitude", 54, "end"],
      ["Nose", 40, "end"], ["b/s", 36, "end"]]
    : [["#", 18, "middle"], ["Fix", 116, "start"], ["Course", 72, "start"], ["Dist", 38, "end"], ["Altitude", 68, "end"],
      ["b/s", 38, "end"]];
}

function routeRows(model) {
  const legByGate = new Map(model.legs.map(leg => [leg.gate, leg]));
  return model.points.map((point, index) => {
    const leg = legByGate.get(index);
    const course = !leg ? "" : leg.endCourseDegrees == null ? "—" : leg.type === "arc"
      ? `${leg.turn === "right" ? "R" : "L"} ${formatCourse(leg.startCourseDegrees)}→${formatCourse(leg.endCourseDegrees)}`
      : formatCourse(leg.endCourseDegrees);
    const distance = leg ? formatDistance(leg.length) : "";
    const speed = point.speed != null ? "≤ " + formatNumber(point.speed) : "—";
    if (point.role === "gate") {
      const altitude = formatNumber(point.y) + (point.verticalTolerance != null ? " ±" + formatNumber(point.verticalTolerance) : "");
      return [String(index + 1), point.name, course, distance, altitude, point.heading != null ? formatCourse(point.heading) : "—", speed];
    }
    const altitude = point.role === "zone" ? "SFC " + formatNumber(point.y) : formatAltitudeWindow(point.minimum, point.maximum) || "—";
    return [String(index + 1), point.name, course, distance, altitude, point.role === "zone" ? "" : speed];
  });
}

function noteLines(model) {
  const notes = [];
  const zone = model.routeZone;
  if (model.kind === "sid") {
    notes.push(zone ? `Departs from ${zone.name}: radius ${formatNumber(zone.radius)} b, surface Y ${formatNumber(zone.y)}.`
      : "Departure zone unavailable.");
  }
  if (model.kind === "star") {
    if (!model.feeds) notes.push("Continues to: unknown.");
    else if (!model.feeds.length) notes.push(`Continues to: no approach starts at ${model.points.at(-1).name}.`);
    else notes.push("Continues to: " + model.feeds.map(feed => feed.name).join(", ") + ".");
  }
  if (model.kind === "approach") {
    notes.push(zone ? `Lands at ${zone.name}: radius ${formatNumber(zone.radius)} b, touchdown Y ${formatNumber(zone.y)}.`
      : model.landingZoneId ? "Landing zone unavailable." : "No landing zone.");
    notes.push("Gate altitudes are shown ± their vertical tolerance; Nose is the gate's desired heading.");
    const onFixes = model.points.filter(point => point.fix);
    if (onFixes.length) notes.push("Gates on fixes: " + onFixes.map(point => `${point.name} at ${point.fix}`).join(", ") + ".");
    const entry = model.points[0];
    if (model.fedBy?.length) notes.push("Fed by: " + model.fedBy.join(", ") + ".");
    else if (model.fedBy) notes.push(`Fed by: no STAR at this airfield ends at ${entry.fix ?? entry.name}.`);
  }
  const others = model.zones.filter(entry => entry.role === "airfield");
  if (others.length && model.airfield?.name) {
    notes.push(`Other landing zones at ${model.airfield.name}: ` + others.map(entry =>
      `${entry.name} (r ${formatNumber(entry.radius)}, Y ${formatNumber(entry.y)})`).join(", ") + ".");
  }
  notes.push(...model.notes);
  notes.push("Constraints are reference data. Observatory doesn't check them in flight.");
  return notes;
}

function sideElements(model, prefix) {
  const { side } = regions;
  const parts = [];
  let y = side.y;
  const heading = text => {
    parts.push(textElement(side.x, y + 9, text, { size: 8, bold: true, fill: colors.soft, extra: { "letter-spacing": .7 } }),
      tag("line", { x1: side.x, y1: y + 13, x2: side.x + side.w, y2: y + 13, stroke: colors.ink, "stroke-width": .8 }));
    y += 18;
  };

  heading("ROUTE");
  const columns = routeColumns(model);
  const rows = routeRows(model);
  const legend = legendItems(model);
  const notes = noteLines(model).flatMap(note => wrapText(note, 8.5, side.w));
  // Rows shrink to leave room for the notes and legend below them.
  const reserved = 18 + notes.length * 11 + 8 + 18 + Math.ceil(legend.length / 2) * 15;
  const rowHeight = Math.max(10, Math.min(17, (side.h - 18 - 14 - reserved - 6) / Math.max(rows.length, 1)));
  const rowSize = rowHeight >= 16 ? 9.5 : rowHeight >= 13 ? 9 : 8;
  parts.push(tag("rect", { x: side.x, y, width: side.w, height: 13, fill: colors.shade }));
  let x = side.x;
  const anchors = columns.map(([title, width, align]) => {
    const anchor = align === "middle" ? x + width / 2 : align === "end" ? x + width - 3 : x + 3;
    parts.push(textElement(anchor, y + 9.5, title, { size: 7.5, bold: true, anchor: align, fill: colors.soft }));
    x += width;
    return { anchor, width, align };
  });
  y += 13;
  for (const [rowIndex, row] of rows.entries()) {
    if (rowIndex % 2 === 1) parts.push(tag("rect", { x: side.x, y, width: side.w, height: rowHeight, fill: colors.shade }));
    row.forEach((value, column) => {
      const { anchor, width, align } = anchors[column];
      const bold = column === 1;
      parts.push(textElement(anchor, y + rowHeight / 2 + rowSize * .35, fitText(value, rowSize, width - 4, bold),
        { size: rowSize, bold, anchor: align }));
    });
    y += rowHeight;
  }
  parts.push(tag("line", { x1: side.x, y1: y, x2: side.x + side.w, y2: y, stroke: colors.rule, "stroke-width": .7 }));
  y += 10;

  heading("NOTES");
  for (const line of notes) {
    parts.push(textElement(side.x, y + 8, line, { size: 8.5, fill: colors.ink }));
    y += 11;
  }
  y = Math.max(y + 8, side.y + side.h - 18 - Math.ceil(legend.length / 2) * 15);
  heading("LEGEND");
  legend.forEach(([symbol, text], index) => {
    const left = side.x + (index % 2) * (side.w / 2), top = y + Math.floor(index / 2) * 15;
    parts.push(legendSymbol(symbol, left + 10, top + 5, prefix), textElement(left + 24, top + 8, fitText(text, 8, side.w / 2 - 28), { size: 8 }));
  });
  return parts;
}

function legendItems(model) {
  const items = [["route", "Route, direction of flight"]];
  if (model.kind === "approach") items.push(["gate", "Gate, nose heading"]);
  if (model.points.some(point => point.role === "fix" || point.role === "gate" && point.id)) items.push(["fix", "Fix (shared waypoint)"]);
  if (model.kind === "sid") items.push(["departure", "Departure zone"]);
  if (model.kind === "approach" && model.routeZone) items.push(["departure", "Landing zone of this approach"]);
  if (model.zones.some(zone => zone.role === "airfield")) items.push(["zone", "Airfield landing zone"]);
  if (model.obstructions.length) items.push(["obstruction", "Obstruction"], ["buffer", "Obstruction warning buffer"]);
  if (model.kind === "approach") items.push(["tolerance", "Gate altitude ± tolerance"]);
  else items.push(["above", "≥ at or above · ≤ at or below"], ["between", "100–150 between · 120 at"]);
  if (model.legs.some(leg => leg.type === "arc")) items.push(["arc", "R/L: arc turning right/left"]);
  return items;
}

function legendSymbol(symbol, x, y, prefix) {
  switch (symbol) {
    case "route": return tag("g", {}, tag("line", { x1: x - 9, y1: y, x2: x + 9, y2: y, stroke: colors.ink, "stroke-width": 1.8 }),
      tag("path", { d: `M${n(x + 4)} ${n(y)}L${n(x - 3)} ${n(y - 3.4)}L${n(x - 3)} ${n(y + 3.4)}Z`, fill: colors.ink }));
    case "gate": return tag("g", {}, tag("path", { d: `M${n(x + 2)} ${n(y)}H${n(x + 10)}M${n(x + 7)} ${n(y - 2.6)}L${n(x + 10)} ${n(y)}`
      + `L${n(x + 7)} ${n(y + 2.6)}`, fill: "none", stroke: colors.window, "stroke-width": 1.2, "stroke-linecap": "round" }),
    tag("circle", { cx: x - 3, cy: y, r: 4, fill: colors.paper, stroke: colors.ink, "stroke-width": 1.3 }));
    case "fix": return tag("path", { d: `M${n(x)} ${n(y - 5.5)}L${n(x + 5)} ${n(y + 3)}L${n(x - 5)} ${n(y + 3)}Z`, fill: colors.paper,
      stroke: colors.ink, "stroke-width": 1.3 });
    case "departure": return tag("circle", { cx: x, cy: y, r: 5.5, fill: colors.zoneFill, stroke: colors.zone, "stroke-width": 2 });
    case "zone": return tag("circle", { cx: x, cy: y, r: 5.5, fill: "none", stroke: colors.zone, "stroke-width": 1.1 });
    case "obstruction": return tag("rect", { x: x - 7, y: y - 4.5, width: 14, height: 9, fill: `url(#${prefix}-hatch)`, stroke: colors.hazard,
      "stroke-width": 1 });
    case "buffer": return tag("rect", { x: x - 8, y: y - 5, width: 16, height: 10, fill: "none", stroke: colors.hazard, "stroke-width": .8,
      "stroke-dasharray": "4 3" });
    case "tolerance": return tag("g", {}, tag("rect", { x: x - 9, y: y - 5, width: 18, height: 10, fill: colors.band }),
      tag("line", { x1: x, y1: y - 5, x2: x, y2: y + 5, stroke: colors.soft, "stroke-width": 1 }));
    case "above": return windowGlyph({ kind: "above", x, bottom: y + 3, index: -1 });
    case "between": return windowGlyph({ kind: "between", x, top: y - 4, bottom: y + 4, index: -1 });
    default: return tag("path", { d: `M${n(x - 8)} ${n(y + 4)}A9 9 0 0 1 ${n(x + 8)} ${n(y + 4)}`, fill: "none", stroke: colors.ink, "stroke-width": 1.6 });
  }
}

function footerElements(model) {
  const y = chartHeight - 14;
  return [
    textElement(regions.header.x, y, "Observatory chart", { size: 8.5, bold: true }),
    textElement(regions.header.x + 82, y, "Altitudes are Minecraft Y in blocks. Courses are degrees clockwise from north (−Z); north is 360°. "
      + "Distances are horizontal, in blocks.", { size: 8, fill: colors.soft }),
    textElement(regions.header.x + regions.header.w, y, `${kindNames[model.kind].badge} ${model.id}`
      + (model.revision == null ? "" : ` · revision ${model.revision}`), { size: 8, anchor: "end", fill: colors.soft })
  ];
}

/** A one-paragraph text description of the chart for screen readers. */
export function chartDescription(model) {
  const names = kindNames[model.kind];
  const airfield = model.airfield?.name ? ` at ${model.airfield.name}${model.airfield.ident ? ` (${model.airfield.ident})` : ""}` : "";
  const route = model.points.map(point => {
    const limits = [point.role === "gate" ? "Y " + formatNumber(point.y) : formatAltitudeWindow(point.minimum, point.maximum),
      formatSpeedLimit(point.speed)].filter(Boolean).join(", ");
    return point.name + (limits ? ` (${limits})` : "");
  }).join(", then ");
  const feeds = model.feeds?.length ? ` Continues to ${model.feeds.map(feed => feed.name).join(", ")}.`
    : model.fedBy?.length ? ` Fed by ${model.fedBy.join(", ")}.` : "";
  return `${names.long} ${model.name}${airfield}, ${model.dimension}, revision ${model.revision ?? "unknown"}. `
    + `${formatDistance(model.length)} blocks: ${route}.${feeds}`;
}

/**
 * The chart as a standalone SVG document string, sized for A4 landscape.
 *
 * @param {object} model from buildChart()
 * @param {object} [options]
 * @param {string} [options.idPrefix] prefix for element IDs, unique within a page that inlines several charts
 */
export function chartSvg(model, { idPrefix = "chart" } = {}) {
  const prefix = /^[A-Za-z][A-Za-z0-9_-]{0,31}$/.test(idPrefix) ? idPrefix : "chart";
  const layout = layoutChart(model);
  const { plan, profile } = layout;
  const defs = tag("defs", {},
    tag("pattern", { id: `${prefix}-hatch`, width: 5, height: 5, patternUnits: "userSpaceOnUse", patternTransform: "rotate(45)" },
      tag("rect", { width: 5, height: 5, fill: "#fbeceb" }),
      tag("line", { x1: 0, y1: 0, x2: 0, y2: 5, stroke: colors.hazard, "stroke-width": 1.2 })),
    tag("clipPath", { id: `${prefix}-plan` }, tag("rect", { x: plan.box.x, y: plan.box.y, width: plan.box.w, height: plan.box.h })));
  const body = [
    tag("rect", { width: chartWidth, height: chartHeight, fill: colors.paper }),
    tag("rect", { x: 8, y: 8, width: chartWidth - 16, height: chartHeight - 16, fill: "none", stroke: colors.ink, "stroke-width": 1.2 }),
    ...headerElements(model),
    ...planElements(model, plan, prefix),
    ...profileElements(model, profile),
    ...sideElements(model, prefix),
    ...footerElements(model)
  ];
  return `<svg${attributes({ xmlns: "http://www.w3.org/2000/svg", version: "1.1", viewBox: `0 0 ${chartWidth} ${chartHeight}`,
    width: "297mm", height: "210mm", "font-family": fontFamily, role: "img", "aria-labelledby": `${prefix}-title ${prefix}-desc`,
    "data-chart-kind": model.kind, "data-chart-id": model.id })}>`
    + tag("title", { id: `${prefix}-title` }, escapeXml(`${chartTitle(model)} · Observatory chart`))
    + tag("desc", { id: `${prefix}-desc` }, escapeXml(chartDescription(model)))
    + defs + body.join("") + "</svg>";
}

/** buildChart() then chartSvg(): API data in, SVG document out. Throws a ChartDataError for unreadable data. */
export function renderChartSvg(input, options) {
  return chartSvg(buildChart(input), options);
}
