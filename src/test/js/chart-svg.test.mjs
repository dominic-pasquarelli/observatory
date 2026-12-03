// Run with: node --test src/test/js/
import assert from "node:assert/strict";
import test from "node:test";
import {
  ChartDataError, buildChart, chartFileName, chartHeight, chartSvg, chartTitle, chartWidth, cleanText, formatAltitudeWindow,
  formatCourse, formatDistance, formatSpeedLimit, layoutChart, niceStep, renderChartSvg, scaleBarLength, segmentCrossesRect, windowKind
} from "../../main/resources/observatory-map/chart-svg.js";
import {
  airfield, approach, approachGeometryResponse, denseStar, dimension, obstructions, procedureGeometry, sidGeometry,
  sidRecord, starGeometry, starRecord, zones
} from "./fixtures/chart-fixtures.mjs";

const sidInput = { kind: "sid", geometry: sidGeometry, procedure: sidRecord, airfield, zones, obstructions };
const starInput = { kind: "star", geometry: starGeometry, procedure: starRecord, airfield, zones, obstructions };
const approachInput = { kind: "approach", approach, geometry: approachGeometryResponse, airfield, zones, obstructions };

/** Checks that `svg` is one well-formed XML element: balanced tags, quoted attributes, known entities only. */
function assertWellFormed(svg) {
  const stack = [];
  const token = /<(\/?)([A-Za-z][\w:-]*)((?:\s+[\w:-]+="[^"<]*")*)\s*(\/?)>|([^<]+)|(<)/g;
  let match;
  let index = 0;
  while ((match = token.exec(svg))) {
    assert.equal(match.index, index, "nothing unparsed before offset " + match.index);
    index = token.lastIndex;
    const [, closing, name, attributes, empty, text, stray] = match;
    assert.ok(!stray, "a stray < at offset " + match.index + ": " + svg.slice(match.index, match.index + 40));
    for (const value of [text, attributes].filter(Boolean)) {
      assert.doesNotMatch(value, /&(?!(?:amp|lt|gt|quot|#39);)/, "an unescaped & in " + value.slice(0, 60));
    }
    if (attributes) assert.doesNotMatch(attributes, />/, "a > inside an attribute value");
    if (text) {
      assert.ok(stack.length, "text outside the root element");
      continue;
    }
    if (closing) assert.equal(stack.pop(), name, "the closing tag matches");
    else if (!empty) stack.push(name);
    else assert.ok(stack.length || index === svg.length, "a lone empty root");
  }
  assert.equal(index, svg.length, "the whole document parsed");
  assert.deepEqual(stack, [], "every element is closed");
}

const decode = text => text.replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&quot;/g, '"').replace(/&#39;/g, "'")
  .replace(/&amp;/g, "&");

/** The text of every `<text>` element, in document order. */
function texts(svg) {
  return [...svg.matchAll(/<text[^>]*>([\s\S]*?)<\/text>/g)]
    .map(match => decode(match[1].replace(/<[^>]+>/g, " ")).replace(/\s+/g, " ").trim());
}

/** The page's text as one string, with each element's text separated by a space. */
const pageText = svg => texts(svg).join(" ");

/** `<path class="chart-leg" ...>` elements as `{gate, turn, d}`. */
function legPaths(svg) {
  return [...svg.matchAll(/<path class="chart-leg" data-gate="(\d+)"(?: data-turn="(\w+)")? d="([^"]+)"/g)]
    .map(([, gate, turn, d]) => ({ gate: Number(gate), turn: turn ?? null, d }));
}

/** The arc commands of a path's `d`: `{rx, ry, rotation, largeArc, sweep, x, y}`. */
function arcCommands(d) {
  return [...d.matchAll(/A(-?[\d.]+) (-?[\d.]+) (-?[\d.]+) ([01]) ([01]) (-?[\d.]+) (-?[\d.]+)/g)]
    .map(([, rx, ry, rotation, largeArc, sweep, x, y]) => ({ rx: +rx, ry: +ry, rotation: +rotation, largeArc: +largeArc,
      sweep: +sweep, x: +x, y: +y }));
}

const overlaps = (a, b) => a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h;

/** A SID from North Pad through NOVAK and then one arc to `end` about `center`. */
function arcSid(turn, end, center) {
  return procedureGeometry({ id: "arc-" + turn, kind: "sid", zone: zones[0], fixes: [
    { fixId: "novak", name: "NOVAK", x: 10, y: 88, z: -150 },
    { fixId: "turn", name: "TURN", x: end.x, y: 100, z: end.z, leg: { type: "arc", turn, centerX: center.x, centerZ: center.z } }
  ] });
}

test("the plan view is north-up: −Z is up the page and +X is to the right", () => {
  const { plan } = layoutChart(buildChart(sidInput));
  const [pad, novak, kestrel, highway] = plan.symbols;
  // NOVAK is 120 blocks north of the pad; HIGHWAY is 200 blocks east of KESTREL on the same Z.
  assert.ok(novak.y < pad.y, "north is up");
  assert.ok(Math.abs(novak.x - pad.x) < 1e-9, "the same X is the same column");
  assert.ok(highway.x > kestrel.x, "east is right");
  assert.ok(Math.abs(highway.y - kestrel.y) < 1e-9, "the same Z is the same row");
  // One scale on both axes, so courses and arcs keep their shape.
  assert.ok(Math.abs((pad.y - novak.y) / 120 - (highway.x - kestrel.x) / 200) < 1e-9);
  // Every route point is inside the plan view, and the north arrow points up.
  for (const symbol of plan.symbols) {
    assert.ok(symbol.x > plan.box.x && symbol.x < plan.box.x + plan.box.w && symbol.y > plan.box.y && symbol.y < plan.box.y + plan.box.h);
  }
  const svg = renderChartSvg(sidInput);
  const north = svg.match(/<g class="chart-north">(.*?)<\/g>/)[1];
  assert.match(north, />N<\/text>/);
  const tip = north.match(/<path d="M([\d.]+) ([\d.]+)L[\d.]+ ([\d.]+)/);
  assert.ok(+tip[2] < +tip[3], "the arrow's point is its top");
});

test("scale bars and gridlines use round lengths", () => {
  assert.equal(scaleBarLength(237), 200);
  assert.equal(scaleBarLength(99), 50);
  assert.equal(scaleBarLength(1000), 1000);
  assert.equal(scaleBarLength(19.9), 10);
  assert.equal(scaleBarLength(7), 5);
  assert.equal(scaleBarLength(.4), 1, "never shorter than one block");
  assert.equal(niceStep(430, 6), 100);
  assert.equal(niceStep(110, 5), 50);
  assert.equal(niceStep(12, 5), 5);
  for (const input of [sidInput, starInput, approachInput, { kind: "star", geometry: denseStar() }]) {
    const { plan } = layoutChart(buildChart(input));
    const { blocks, length, label } = plan.scaleBar;
    const lead = blocks / 10 ** Math.floor(Math.log10(blocks));
    assert.ok([1, 2, 5].includes(lead), `${blocks} is 1, 2 or 5 × 10ⁿ`);
    assert.ok(Math.abs(length - blocks * plan.scale) < 1e-9, "the bar is drawn to scale");
    assert.ok(length <= plan.box.w * .28 + 1e-9 && length > plan.box.w * .28 / 2.5, "the bar is the largest round length that fits");
    assert.equal(label, blocks + " blocks");
    for (const line of [...plan.grid.x, ...plan.grid.z]) assert.ok(line.value % plan.grid.step === 0, "gridlines are round");
  }
  const svg = renderChartSvg(sidInput);
  const { plan } = layoutChart(buildChart(sidInput));
  assert.match(svg, new RegExp(`<g class="chart-scale" data-blocks="${plan.scaleBar.blocks}">`));
  assert.ok(texts(svg).includes(plan.scaleBar.label));
});

test("arcs are exact SVG arcs whose sweep flag follows the turn: right is clockwise", () => {
  // From NOVAK, heading north, about a centre 120 blocks to the west (left) or east (right).
  const left = buildChart({ kind: "sid", geometry: arcSid("left", { x: -110, z: -270 }, { x: -110, z: -150 }) });
  const right = buildChart({ kind: "sid", geometry: arcSid("right", { x: 130, z: -270 }, { x: 130, z: -150 }) });
  for (const [model, turn, sweep] of [[left, "left", 0], [right, "right", 1]]) {
    const svg = chartSvg(model);
    const leg = legPaths(svg).find(path => path.gate === 2);
    assert.equal(leg.turn, turn);
    const [arc, ...rest] = arcCommands(leg.d);
    assert.deepEqual(rest, [], "a quarter turn is one arc");
    assert.equal(arc.sweep, sweep, `a ${turn} turn has sweep flag ${sweep}`);
    assert.equal(arc.largeArc, 0);
    const { plan } = layoutChart(model);
    assert.ok(Math.abs(arc.rx - 120 * plan.scale) < .01, "the radius is to scale");
    assert.ok(Math.abs(arc.x - plan.symbols[2].x) < .01 && Math.abs(arc.y - plan.symbols[2].y) < .01, "the arc ends at the fix");
    // Independently of the flag: on screen (y down), the centre is right of the course for a clockwise turn.
    const start = plan.symbols[1], centre = plan.project(model.legs[1].centerX, model.legs[1].centerZ);
    // The course at NOVAK is north (up the page), so right of it is +x.
    assert.equal(Math.sign(centre.x - start.x), turn === "right" ? 1 : -1);
  }
  // A turn over 180° is drawn as two halves, so neither is ambiguous.
  const long = buildChart({ kind: "sid", geometry: arcSid("right", { x: -110, z: -270 }, { x: -110, z: -150 }) });
  assert.equal(long.legs[1].sweepDegrees, 270);
  const arcs = arcCommands(legPaths(chartSvg(long)).find(path => path.gate === 2).d);
  assert.deepEqual(arcs.map(arc => [arc.largeArc, arc.sweep]), [[0, 1], [0, 1]]);
  // The fixture's SID turns right from NOVAK to KESTREL.
  assert.deepEqual(legPaths(renderChartSvg(sidInput)).map(path => path.turn), [null, "right", null]);
});

test("constraints read as at or above, at or below, between and at, and speeds as at or below", () => {
  assert.equal(formatAltitudeWindow(120, null), "≥ 120");
  assert.equal(formatAltitudeWindow(null, 150), "≤ 150");
  assert.equal(formatAltitudeWindow(100, 150), "100–150");
  assert.equal(formatAltitudeWindow(120, 120), "120");
  assert.equal(formatAltitudeWindow(-40, undefined), "≥ −40");
  assert.equal(formatAltitudeWindow(null, null), "");
  assert.deepEqual([[120, null], [null, 150], [100, 150], [120, 120], [null, null]].map(([low, high]) => windowKind(low, high)),
    ["above", "below", "between", "at", null]);
  assert.equal(formatSpeedLimit(20), "≤ 20 b/s");
  assert.equal(formatSpeedLimit(2.5), "≤ 2.5 b/s");
  assert.equal(formatSpeedLimit(null), "");
  assert.deepEqual([87, 0, 359.6, 360.4, -90, 5.4, 180].map(formatCourse), ["087°", "360°", "360°", "360°", "270°", "005°", "180°"]);
  assert.deepEqual([1234.4, 12.5, 7.25, 0].map(formatDistance), ["1,234", "13", "7.3", "0"]);

  const sid = pageText(renderChartSvg(sidInput));
  for (const text of ["≥ 80", "100–120", "120–150", "≤ 20 b/s"]) assert.ok(sid.includes(text), text);
  const star = texts(renderChartSvg(starInput));
  for (const text of ["≤ 200", "140–170", "≥ 120", "≤ 30 b/s", "110"]) assert.ok(star.includes(text), text);
  // Each leg's course in three digits and its length: NOVAK is due north of the pad, 120 blocks away.
  assert.ok(texts(renderChartSvg(sidInput)).includes("360° · 120 b"));
  assert.ok(texts(renderChartSvg(sidInput)).some(text => /^R 360°→090°$/.test(text)), "the arc's course runs from north to east");
});

test("the profile shows each window with its own glyph at the right altitudes", () => {
  const model = buildChart(starInput);
  const { profile } = layoutChart(model);
  assert.deepEqual(profile.windows.map(window => [window.index, window.kind, window.text]),
    [[0, "below", "≤ 200"], [1, "between", "140–170"], [2, "above", "≥ 120"], [3, "at", "110"]]);
  const [eastgate, bridge, mills, downwind] = profile.windows;
  assert.equal(eastgate.top, profile.y(200));
  assert.equal(eastgate.bottom, null);
  assert.ok(bridge.top < bridge.bottom, "the higher limit is higher on the page");
  assert.equal(bridge.top, profile.y(170));
  assert.equal(mills.bottom, profile.y(120));
  assert.equal(downwind.top, profile.y(110));
  // Distances run left to right along the route, and the nominal path starts and ends at the first and last points.
  assert.ok(profile.windows.every((window, index) => index === 0 || window.x > profile.windows[index - 1].x));
  assert.ok(Math.abs(profile.path[0].x - profile.plot.x) < 1e-9 && Math.abs(profile.path.at(-1).x - (profile.plot.x + profile.plot.w)) < 1e-6);
  // Round gridlines covering every window.
  const step = profile.axis.altitude[1].value - profile.axis.altitude[0].value;
  assert.ok(profile.axis.altitude.every(tick => tick.value % step === 0));
  assert.ok(profile.low <= 110 && profile.high >= 200);
  assert.ok(profile.axis.distance.every(tick => tick.value <= model.length));

  const svg = renderChartSvg(starInput);
  for (const kind of ["below", "between", "above", "at"]) assert.match(svg, new RegExp(`<g class="chart-window ${kind}" data-index=`));
  assert.match(svg, /<path class="chart-nominal" d="M/);

  // An approach shows each gate's altitude ± its vertical tolerance, as a band.
  const approachProfile = layoutChart(buildChart(approachInput)).profile;
  assert.deepEqual(approachProfile.windows.map(window => [window.kind, window.text]),
    [["tolerance", "110 ±4"], ["tolerance", "96 ±3"], ["tolerance", "80 ±2"], ["tolerance", "66 ±1"]]);
  assert.equal(approachProfile.windows[0].top, approachProfile.y(114));
  assert.equal(approachProfile.windows[0].bottom, approachProfile.y(106));
  assert.match(renderChartSvg(approachInput), /<path class="chart-tolerance" d="M/);
  assert.equal(approachProfile.surface.text, "Touchdown Y 64");

  // Every window is labelled, and no label sits on the nominal path.
  for (const input of [sidInput, starInput, approachInput]) {
    const { windows, path } = layoutChart(buildChart(input)).profile;
    for (const window of windows) {
      assert.ok(window.label, `window ${window.index} of the ${input.kind} is labelled`);
      for (let index = 1; index < path.length; index++) {
        const [from, to] = [path[index - 1], path[index]];
        assert.ok(!segmentCrossesRect(from.x, from.y, to.x, to.y, window.label.rect), `${window.label.lines[0].text} is off the path`);
      }
    }
  }
});

test("names and other text are escaped, and the chart is well-formed XML with no style sheet", () => {
  const hostile = '<script>alert("x")</script> & \'co\'\u0007';
  const geometry = procedureGeometry({ id: "hostile", kind: "star", feeds: [{ id: "next", name: "Next & <last>" }], fixes: [
    { fixId: "one", name: hostile, x: 0, y: 100, z: 0, minAltitude: 90 },
    { fixId: "two", name: "TWO]]>", x: 80, y: 90, z: 40 }
  ] });
  const svg = renderChartSvg({ kind: "star", geometry, procedure: { id: "hostile", name: 'Q&A "arrival" <b>' },
    airfield: { ...airfield, id: "skyhaven", name: "Sky & <Haven>" }, zones, obstructions });
  assertWellFormed(svg);
  assert.doesNotMatch(svg, /<script|<b>|<last>|\u0007/);
  assert.match(svg, /&lt;script&gt;alert\(&quot;x&quot;\)&lt;\/script&gt; &amp; &#39;co&#39;/);
  const page = pageText(svg);
  for (const text of ['Q&A "arrival" <b>', "Sky & <Haven>", "Continues to: Next & <last>."]) assert.ok(page.includes(text), text);
  // Only presentation attributes, which the map's Content-Security-Policy allows.
  assert.doesNotMatch(svg, /<style|\sstyle="/);
  assert.equal(cleanText(" a\u0000b\r\nc\u009f "), "a b c");
  for (const input of [sidInput, starInput, approachInput]) assertWellFormed(renderChartSvg(input));
});

test("labels on a crowded route keep clear of each other", () => {
  const model = buildChart({ kind: "star", geometry: denseStar(), airfield, zones, obstructions });
  const { plan } = layoutChart(model);
  const points = plan.labels.filter(label => label.type === "point");
  assert.equal(points.length, 14, "every fix is labelled");
  assert.ok(points.every(label => !label.overlaps), "no fix label had to overlap");
  for (const [index, label] of plan.labels.entries()) {
    const { rect } = label;
    assert.ok(rect.x >= plan.box.x && rect.y >= plan.box.y && rect.x + rect.w <= plan.box.x + plan.box.w
      && rect.y + rect.h <= plan.box.y + plan.box.h, "inside the plan view");
    for (const other of plan.labels.slice(index + 1)) assert.ok(!overlaps(rect, other.rect), "labels don't overlap");
    // A label covers no fix symbol.
    for (const symbol of plan.symbols) {
      assert.ok(!overlaps(rect, { x: symbol.x - 5, y: symbol.y - 5, w: 10, h: 10 }), "a label doesn't cover a symbol");
    }
  }
  // In the profile, point names are placed or numbered rather than overlapped.
  const { profile } = layoutChart(model);
  for (const [index, name] of profile.names.entries()) {
    for (const other of profile.names.slice(index + 1)) assert.ok(!overlaps(name.rect, other.rect));
  }
});

test("a SID starts at its departure zone, emphasized among the airfield's zones", () => {
  // Cargo Ring moved fully into the plan view, so the departure zone can be compared with another drawn zone.
  const model = buildChart({ ...sidInput, zones: zones.map(zone => zone.id === "cargo-ring" ? { ...zone, x: 150, z: -60 } : zone) });
  assert.equal(model.points[0].role, "zone");
  assert.equal(model.points[0].name, "North Pad");
  assert.deepEqual(model.zones.map(zone => [zone.id, zone.role]),
    [["cargo-ring", "airfield"], ["south-pad", "airfield"], ["north-pad", "departure"]]);
  const { plan } = layoutChart(model);
  assert.equal(plan.symbols[0].shape, "start");
  const svg = chartSvg(model);
  const departure = svg.match(/<circle class="chart-zone departure" cx="([\d.]+)" cy="([\d.]+)" r="([\d.]+)"[^>]*stroke-width="([\d.]+)"/);
  assert.ok(Math.abs(+departure[1] - plan.symbols[0].x) < .01 && Math.abs(+departure[2] - plan.symbols[0].y) < .01, "centred on the start");
  assert.ok(Math.abs(+departure[3] - 6 * plan.scale) < .01, "drawn to its radius");
  const other = svg.match(/<circle class="chart-zone airfield"[^>]*stroke-width="([\d.]+)"/);
  assert.ok(+departure[4] > +other[1], "a heavier outline than the airfield's other zones");
  assert.ok(svg.indexOf("chart-zone departure") > svg.lastIndexOf("chart-zone airfield"), "drawn over them");
  // Obstructions in view are hatched; the one 3,000 blocks away is left out.
  assert.equal([...svg.matchAll(/class="chart-obstruction"[^>]*fill="url\(#chart-hatch\)"/g)].length, 2);
  const page = pageText(svg);
  for (const text of ["Departs from North Pad: radius 6 b, surface Y 64.", "Departure surface Y 64", "Radio mast", "Cliff"]) {
    assert.ok(page.includes(text), text);
  }
  assert.ok(texts(svg).includes("SFC 64"), "the route table starts at the surface");
  assert.ok(!page.includes("Far tower") && !page.includes("Elsewhere"));
  // The title block names the chart, its kind, airfield, dimension and revision.
  for (const text of ["SID", "DEPARTURE", "North One departure", "Standard departure · Skyhaven Field (SKY1)", dimension, "REVISION 3",
    "Observatory chart", "SID north-one · revision 3"]) assert.ok(page.includes(text), text);
  assert.match(svg, /^<svg xmlns="http:\/\/www.w3.org\/2000\/svg" version="1.1" viewBox="0 0 1123 794" width="297mm" height="210mm"/);
  assert.equal(chartWidth / chartHeight > 1.41 && chartWidth / chartHeight < 1.42, true, "A4 landscape");
});

test("the airfield's other zones are drawn only when they fit in the plan view, and are always listed", () => {
  const model = buildChart(sidInput);
  const { plan } = layoutChart(model);
  const { box } = plan;
  // Cargo Ring's centre lies just inside the bottom edge of this plan view; its circle does not.
  const cargo = model.zones.find(zone => zone.id === "cargo-ring");
  assert.ok(cargo, "the model keeps every airfield zone");
  assert.ok(!plan.zones.some(zone => zone.id === "cargo-ring"), "a zone cut by the frame is not drawn");
  for (const zone of plan.zones.filter(entry => entry.role === "airfield")) {
    assert.ok(zone.cx - zone.r >= box.x && zone.cx + zone.r <= box.x + box.w
      && zone.cy - zone.r >= box.y && zone.cy + zone.r <= box.y + box.h, zone.id + " fits");
  }
  assert.ok(plan.zones.some(zone => zone.role === "departure"), "the route's own zone is always drawn");
  assert.ok(pageText(chartSvg(model)).includes("Cargo Ring (r 10, Y 64)"), "the notes still list it");
});

test("a STAR says which approaches it continues to", () => {
  assert.ok(pageText(renderChartSvg(starInput)).includes("Continues to: North Pad Approach."));
  assert.ok(texts(renderChartSvg(starInput)).includes("→ North Pad Approach"), "the last fix carries the hand-off");
  const two = { ...starGeometry, feeds: [{ id: "north-pad-approach", name: "North Pad Approach" }, { id: "south", name: "South Pad Approach" }] };
  assert.ok(pageText(renderChartSvg({ ...starInput, geometry: two })).includes("Continues to: North Pad Approach, South Pad Approach."));
  const none = { ...starGeometry, feeds: [] };
  assert.ok(pageText(renderChartSvg({ ...starInput, geometry: none })).includes("Continues to: no approach starts at DOWNWIND."));
  assert.equal(chartTitle(buildChart(starInput)), "STAR Eastern Arrival");
  assert.ok(chartSvg(buildChart(starInput)).includes("Standard arrival Eastern Arrival at Skyhaven Field (SKY1)"), "the description");
});

test("an approach shows its gates, nose headings and landing zone", () => {
  const model = buildChart(approachInput);
  const { plan } = layoutChart(model);
  assert.deepEqual(plan.symbols.map(symbol => symbol.shape), ["fix", "gate", "gate", "gate"], "a gate on a fix shows the fix");
  // Base's nose points west (left); the pad's points north (up).
  const [, base, , pad] = plan.symbols;
  assert.ok(base.tick.x < base.x && Math.abs(base.tick.y - base.y) < 1e-9);
  assert.ok(pad.tick.y < pad.y && Math.abs(pad.tick.x - pad.x) < 1e-9);
  const svg = chartSvg(model);
  assert.equal([...svg.matchAll(/class="chart-heading"/g)].length, 4);
  assert.match(svg, /<circle class="chart-zone landing"/);
  const page = pageText(svg);
  for (const text of ["APP", "North Pad Approach", "Lands at North Pad: radius 6 b, touchdown Y 64.", "Touchdown Y 64", "Nose"]) {
    assert.ok(page.includes(text), text);
  }
  assert.ok(texts(svg).includes("110 ±4"));
  assert.equal(chartFileName(model), "sky1-approach-north-pad-approach-r7.svg");
});

test("an approach names the fixes its gates use and the STARs that feed it", () => {
  const entry = { ...approach, gates: [{ ...approach.gates[0], name: "Entry" }, ...approach.gates.slice(1)] };
  const fixes = [{ id: "downwind", name: "DOWNWIND", usedBy: [] }, { id: "novak", name: "NOVAK", usedBy: [] }];
  const feeding = { ...starRecord, feeds: starGeometry.feeds };
  const other = { ...starRecord, id: "west-arrival", name: "Western Arrival", feeds: [] };
  const input = { ...approachInput, approach: entry, fixes, arrivals: [other, feeding] };
  const svg = renderChartSvg(input);
  for (const text of ["Fix DOWNWIND", "from Eastern Arrival"]) assert.ok(texts(svg).includes(text), text);
  const page = pageText(svg);
  for (const text of ["Gates on fixes: Entry at DOWNWIND.", "Fed by: Eastern Arrival."]) assert.ok(page.includes(text), text);
  assert.ok(!page.includes("Western Arrival"), "a STAR that ends elsewhere isn't listed");
  assert.ok(chartSvg(buildChart(input)).includes("Fed by Eastern Arrival."), "the description");
  // No STAR feeds it: the chart says so, naming the fix a STAR would have to end at.
  assert.ok(pageText(renderChartSvg({ ...input, arrivals: [other] })).includes("Fed by: no STAR at this airfield ends at DOWNWIND."));
  // A gate already named after its fix isn't labelled twice.
  assert.ok(!texts(renderChartSvg({ ...approachInput, fixes, arrivals: [feeding] })).includes("Fix DOWNWIND"));
  // Lists that couldn't be loaded are named; nothing is guessed.
  const missing = pageText(renderChartSvg({ ...approachInput, approach: entry, unavailable: ["fixes", "arrivals"] }));
  for (const text of ["Fix names could not be loaded.", "STARs could not be loaded"]) assert.ok(missing.includes(text), text);
  assert.ok(!missing.includes("Fed by") && !missing.includes("Gates on fixes"));
});

test("the same data gives the same bytes, whatever order the lists arrive in", () => {
  const first = renderChartSvg(sidInput);
  assert.equal(renderChartSvg(sidInput), first);
  assert.equal(renderChartSvg({ ...sidInput, zones: [...zones].reverse(), obstructions: [...obstructions].reverse() }), first);
  const prefixed = renderChartSvg(sidInput, { idPrefix: "print2" });
  assert.match(prefixed, /id="print2-hatch"/);
  assert.match(prefixed, /url\(#print2-hatch\)/);
  assert.doesNotMatch(prefixed, /chart-hatch/);
  assert.match(renderChartSvg(sidInput, { idPrefix: '"><x' }), /id="chart-hatch"/, "an unusable prefix falls back");
  assert.doesNotMatch(first, /-0[ "]|NaN|undefined|Infinity/);
});

test("explicit nulls for absent fields chart the same as omitted ones", () => {
  const nulls = point => ({ zoneId: null, fixId: null, leg: null, minAltitude: null, maxAltitude: null, maxSpeed: null, ...point });
  for (const [input, extra] of [[sidInput, { feeds: null }], [starInput, { zone: null }]]) {
    const geometry = { ...input.geometry, ...extra, points: input.geometry.points.map(nulls) };
    assert.equal(renderChartSvg({ ...input, geometry }), renderChartSvg(input));
  }
});

test("unreadable data is refused, and missing context is noted rather than guessed", () => {
  assert.throws(() => buildChart({ kind: "plan", geometry: sidGeometry }), ChartDataError);
  assert.throws(() => buildChart({ kind: "sid", geometry: { ...sidGeometry, schemaVersion: 2 } }), ChartDataError);
  assert.throws(() => buildChart({ kind: "sid", geometry: { ...sidGeometry, points: sidGeometry.points.slice(0, 1) } }), ChartDataError);
  assert.throws(() => buildChart({ kind: "sid", geometry: { ...sidGeometry, legs: [{ ...sidGeometry.legs[0], gate: 9 }] } }), ChartDataError);
  assert.throws(() => buildChart({ kind: "approach", approach, geometry: { ...approachGeometryResponse, approachId: "other" } }), ChartDataError);
  assert.throws(() => buildChart({ kind: "approach", approach: { ...approach, gates: [{ name: "x" }, { name: "y" }] },
    geometry: { ...approachGeometryResponse, legs: [] } }), ChartDataError);

  const model = buildChart({ kind: "sid", geometry: sidGeometry, unavailable: ["airfield", "zones", "obstructions"] });
  assert.equal(model.name, "north-one", "without the record, the id stands in for the name");
  const page = pageText(chartSvg(model));
  for (const text of ["Airfield details could not be loaded.", "Landing zones could not be loaded and are not shown.",
    "Obstructions could not be loaded and are not shown.", "Airfield skyhaven"]) assert.ok(page.includes(text), text);
  // Records from another dimension are never drawn.
  const nether = buildChart({ ...sidInput, zones: zones.map(zone => ({ ...zone, dimension: "minecraft:the_nether" })),
    obstructions: obstructions.map(item => ({ ...item, dimension: "minecraft:the_nether" })) });
  assert.deepEqual(nether.zones.map(zone => zone.role), ["departure"]);
  assert.deepEqual(nether.obstructions, []);
});

test("download names come from the airfield, kind, name and revision", () => {
  assert.equal(chartFileName(buildChart(sidInput)), "sky1-sid-north-one-departure-r3.svg");
  assert.equal(chartFileName(buildChart(starInput)), "sky1-star-eastern-arrival-r5.svg");
  assert.equal(chartFileName(buildChart({ kind: "sid", geometry: sidGeometry })), "sid-north-one-r3.svg");
  assert.equal(chartFileName(buildChart({ ...sidInput, procedure: { id: "north-one", name: "Île / Départ ¹" } })),
    "sky1-sid-ile-depart-1-r3.svg");
  assert.equal(chartFileName(buildChart({ ...sidInput, procedure: { id: "north-one", name: "***" } })), "sky1-sid-north-one-r3.svg");
});
