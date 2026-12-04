const assert = require("node:assert/strict");
const { createServer } = require("node:http");
const { readFile, mkdir } = require("node:fs/promises");
const path = require("node:path");
const { pathToFileURL } = require("node:url");
const { createHash } = require("node:crypto");
const { after, before, test } = require("node:test");
const { chromium, expect } = require("playwright/test");

// Airfields, SIDs, STARs and fixes in the browser map against a mocked API that follows ADR 0016's
// JSON contract: list responses, resolved procedure points, fix users and 409 reasons as plain text.
// Procedure geometry for the chart viewer comes from procedures.js, which mirrors the server's.
const resources = path.join(__dirname, "../../main/resources/observatory-map");
let procedureGeometry;
const screenshots = process.env.OBSERVATORY_SCREENSHOTS;
const dimension = "minecraft:overworld";
const zones = [
  { id: "dock-zone", name: "Dock Ring", category: "dock", dimension, revision: 2, x: -10, y: 64, z: 10, radius: 4 },
  { id: "pad-zone", name: "Sky Pad", category: "landing_pad", dimension, revision: 1, x: 12, y: 64, z: 12, radius: 5 },
  { id: "far-zone", name: "Far Field", category: "landing_pad", dimension, revision: 1, x: 34, y: 64, z: -24, radius: 4 }
];
const fixMarkers = [
  { id: "north", source: "manual", label: "North Pier", category: "dock", dimension, x: 7, y: 65, z: -7 },
  { id: "alpha", source: "manual", label: "ALPHA", category: "waypoint", dimension, x: -20, y: 90, z: -10 },
  { id: "bravo", source: "manual", label: "BRAVO", category: "waypoint", dimension, x: 0, y: 100, z: -20 },
  { id: "charlie", source: "manual", label: "CHARLIE", category: "waypoint", dimension, x: 26, y: 85, z: -12 },
  { id: "delta", source: "manual", label: "DELTA", category: "waypoint", dimension, x: 14, y: 75, z: 0 }
];
const harborField = { id: "harbor-field", name: "Harbor Field", ident: "HBR", dimension, landingZoneIds: ["far-zone"], revision: 3 };
const skyport = { id: "skyport", name: "Skyport", ident: "SKY1", dimension, landingZoneIds: ["dock-zone", "pad-zone"], revision: 1 };
const padFinal = { id: "pad-final", name: "Pad Final", dimension, revision: 1, landingZoneId: "pad-zone", gates: [
  { name: "Join", x: 15, y: 76, z: 1, headingDegrees: 180, horizontalTolerance: 4, verticalTolerance: 2, headingToleranceDegrees: 15 },
  { name: "Flare", x: 12, y: 66, z: 10, headingDegrees: 180, horizontalTolerance: 2, verticalTolerance: 1, headingToleranceDegrees: 10 }
] };
// Stored as written (the PUT form); the fixture resolves points the way the server does.
const northOne = { id: "north-one", name: "North One", kind: "sid", airfieldId: "skyport", dimension, revision: 2, zoneId: "dock-zone",
  points: [{ fixId: "alpha", minAltitude: 80 }, { fixId: "bravo", leg: { type: "arc", turn: "right", centerX: -5, centerZ: -5 },
    minAltitude: 95, maxAltitude: 110, maxSpeed: 20 }] };
const padArrival = { id: "pad-arrival", name: "Pad Arrival", kind: "star", airfieldId: "skyport", dimension, revision: 1,
  points: [{ fixId: "charlie" }, { fixId: "delta", maxAltitude: 80 }] };

const rgb = Buffer.alloc(16 * 16 * 3);
const height = Buffer.alloc(16 * 16 * 2);
for (let cell = 0; cell < 256; cell++) {
  rgb.set([72, 98, 74], cell * 3);
  height.writeInt16LE(64, cell * 2);
}
const tiles = [-1, 0].flatMap(x => [-1, 0].map(z => ({ x, z, rgb: rgb.toString("base64"), height: height.toString("base64") })));
const sidPink = [255, 143, 208];
const starViolet = [170, 163, 255];
let browser;
let server;
let origin;
let state;

function clone(value) { return JSON.parse(JSON.stringify(value)); }

function resetFixture({ airfields = [harborField], procedures = [], approaches = [padFinal] } = {}) {
  state = { run: "first-run", worldId: "demo-save", markers: clone(fixMarkers), zones: clone(zones),
    airfields: clone(airfields), procedures: clone(procedures), approaches: clone(approaches), writes: [], listMatches: 0 };
}

function send(res, status, value, req, conditional = false) {
  res.setHeader("X-Observatory-Run", state.run);
  const payload = value == null ? "" : JSON.stringify(value);
  if (conditional) {
    const etag = '"' + createHash("sha256").update(payload).digest("hex") + '"';
    res.setHeader("ETag", etag);
    if (req.headers["if-none-match"] === etag) {
      state.listMatches++;
      res.writeHead(304).end();
      return;
    }
  }
  res.writeHead(status, { "Content-Type": "application/json" }).end(payload);
}

function sendText(res, status, text) {
  res.setHeader("X-Observatory-Run", state.run);
  res.writeHead(status, { "Content-Type": "text/plain; charset=utf-8" }).end(text);
}

function fixMarker(id) {
  return state.markers.find(marker => marker.id === id && marker.source === "manual" && marker.dimension === dimension);
}

const nouns = { approaches: "Approach", airfields: "Airfield", procedures: "Procedure" };
const kindOrder = { sid: 0, star: 1, approach: 2 };

function byKind(users) {
  return users.sort((a, b) => kindOrder[a.kind] - kindOrder[b.kind]);
}

/** The routes that use a fix, ordered as the server orders them: SIDs, then STARs, then approaches. */
function usedBy(fixId) {
  const users = state.procedures.filter(procedure => procedure.points.some(point => point.fixId === fixId))
    .map(({ kind, id, name }) => ({ kind, id, name }));
  for (const approach of state.approaches) {
    if (approach.gates.some(gate => gate.fixId === fixId)) users.push({ kind: "approach", id: approach.id, name: approach.name });
  }
  return byKind(users);
}

function airfieldUsers(airfieldId) {
  return byKind([...state.procedures.filter(procedure => procedure.airfieldId === airfieldId)
    .map(({ kind, id, name }) => ({ kind, id, name })), ...state.approaches.filter(approach => approach.airfieldId === airfieldId)
    .map(({ id, name }) => ({ kind: "approach", id, name }))]);
}

/** A stored procedure as GET returns it: points resolved through their fixes, and a STAR's approaches. */
function resolved(procedure) {
  const points = procedure.points.map(point => {
    const fix = fixMarker(point.fixId);
    let nominalAltitude = fix.y;
    if (point.minAltitude != null) nominalAltitude = Math.max(nominalAltitude, point.minAltitude);
    if (point.maxAltitude != null) nominalAltitude = Math.min(nominalAltitude, point.maxAltitude);
    return { ...point, name: fix.label, x: fix.x, y: fix.y, z: fix.z, nominalAltitude };
  });
  const result = { ...procedure, points };
  if (procedure.kind === "star") {
    const last = procedure.points.at(-1).fixId;
    result.feeds = state.approaches.filter(approach => approach.airfieldId === procedure.airfieldId && approach.gates[0]?.fixId === last)
      .map(({ id, name }) => ({ id, name }));
  }
  return result;
}

async function readBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  return chunks.length ? JSON.parse(Buffer.concat(chunks)) : null;
}

async function serve(req, res) {
  const { pathname, searchParams } = new URL(req.url, "http://localhost");
  if (!pathname.startsWith("/api/")) {
    const file = pathname === "/" ? "index.html" : path.basename(pathname);
    const contentType = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css" }[path.extname(file)];
    if (!contentType) return send(res, 404);
    res.writeHead(200, { "Content-Type": contentType }).end(await readFile(path.join(resources, file)));
    return;
  }
  const write = req.method !== "GET";
  if (req.headers.authorization !== `Bearer fixture-${write ? "manage" : "read"}`) return send(res, 401);
  const base = { schemaVersion: 1, worldId: state.worldId, dimension };
  if (!write && searchParams.has("dimension") && searchParams.get("dimension") !== dimension) return send(res, 400);
  switch (pathname) {
    case "/api/v1/map": return send(res, 200, { schemaVersion: 1, sampledAt: Date.now(), dimensions: [{ id: dimension,
      center: { x: 0, z: 0 }, tiles: searchParams.get("part") === "terrain" ? tiles : [], markers: [] }] });
    case "/api/v1/markers": return send(res, 200, { ...base, markers: state.markers }, req, true);
    case "/api/v1/zones": return send(res, 200, { ...base, zones: state.zones }, req, true);
    case "/api/v1/obstructions": return send(res, 200, { ...base, obstructions: [] }, req, true);
    case "/api/v1/approaches": return send(res, 200, { ...base, approaches: state.approaches }, req, true);
    case "/api/v1/airfields": return send(res, 200, { ...base, airfields: state.airfields }, req, true);
    case "/api/v1/procedures": {
      const airfieldId = searchParams.get("airfieldId");
      const kind = searchParams.get("kind");
      const procedures = state.procedures.filter(procedure => (!airfieldId || procedure.airfieldId === airfieldId)
        && (!kind || procedure.kind === kind)).map(resolved);
      return send(res, 200, { ...base, procedures }, req, true);
    }
    case "/api/v1/fixes": return send(res, 200, { ...base, fixes: state.markers
      .filter(marker => marker.source === "manual" && marker.dimension === dimension && marker.expiresAt == null)
      .map(marker => ({ id: marker.id, name: marker.label, category: marker.category, x: marker.x, y: marker.y, z: marker.z,
        usedBy: usedBy(marker.id) })) }, req, true);
  }
  const record = pathname.match(/^\/api\/v1\/(airfields|procedures)\/([\w-]+)(\/geometry)?$/);
  if (record && !write) {
    const [, collection, id, geometry] = record;
    const item = state[collection].find(candidate => candidate.id === id);
    if (!item || geometry && collection !== "procedures") return send(res, 404);
    const single = { schemaVersion: 1, worldId: state.worldId };
    if (collection === "airfields") return send(res, 200, { ...single, ...item });
    if (!geometry) return send(res, 200, { ...single, ...resolved(item) });
    const zone = state.zones.find(candidate => candidate.id === item.zoneId) ?? null;
    return send(res, 200, { ...procedureGeometry(resolved(item), { zone, approaches: state.approaches }), worldId: state.worldId });
  }
  const match = pathname.match(/^\/api\/v1\/(markers|approaches|airfields|procedures)\/([\w-]+)$/);
  if (!match || !write) return send(res, 404);
  const [, collection, id] = match;
  const body = await readBody(req);
  state.writes.push({ method: req.method, collection, id, body, query: Object.fromEntries(searchParams) });
  const existing = state[collection].find(item => item.id === id);
  if (req.method === "DELETE") {
    // The server's reasons name the first user: SIDs, then STARs, then approaches.
    const users = collection === "markers" ? usedBy(id) : collection === "airfields" ? airfieldUsers(id) : [];
    if (users.length) {
      const [{ kind, name }] = users;
      return sendText(res, 409, `The ${kind === "approach" ? kind : kind.toUpperCase()} "${name}" uses this ${
        collection === "markers" ? "waypoint" : "airfield"}.`);
    }
    if (collection !== "markers" && existing && String(existing.revision) !== searchParams.get("expectedRevision")) {
      return sendText(res, 409, `${nouns[collection]} changed. Reload its current revision.`);
    }
    state[collection] = state[collection].filter(item => item.id !== id);
    return send(res, 204);
  }
  if (collection === "markers") {
    const row = { id, source: "manual", ...body };
    state.markers = [...state.markers.filter(item => item.id !== id), row];
    return send(res, 200, row);
  }
  const { expectedRevision, ...fields } = body;
  if ((existing?.revision ?? 0) !== expectedRevision) {
    return sendText(res, 409, `${nouns[collection]} changed. Reload its current revision.`);
  }
  if (collection === "airfields") {
    const taken = state.airfields.find(other => other.id !== id
      && other.landingZoneIds.some(zoneId => fields.landingZoneIds.includes(zoneId)));
    if (taken) return sendText(res, 409, `The landing zone "${fields.landingZoneIds.find(zoneId => taken.landingZoneIds
      .includes(zoneId))}" belongs to the airfield "${taken.name}".`);
  }
  const row = { id, ...fields, revision: expectedRevision + 1 };
  state[collection] = [...state[collection].filter(item => item.id !== id), row];
  // Single airfield and procedure responses also carry the schema version and world, as the server sends them.
  if (collection === "approaches") return send(res, 200, row);
  return send(res, 200, { schemaVersion: 1, worldId: state.worldId, ...(collection === "procedures" ? resolved(row) : row) });
}

before(async () => {
  ({ procedureGeometry } = await import(pathToFileURL(path.join(resources, "procedures.js")).href));
  if (screenshots) await mkdir(screenshots, { recursive: true });
  server = createServer((req, res) => serve(req, res).catch(error => { console.error(error); send(res, 500); }));
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  origin = `http://127.0.0.1:${server.address().port}`;
  browser = await chromium.launch({ executablePath: process.env.OBSERVATORY_CHROMIUM,
    args: ["--no-sandbox", "--use-gl=angle", "--use-angle=swiftshader", "--enable-unsafe-swiftshader"] });
});

after(async () => {
  await browser?.close();
  await new Promise(resolve => server?.close(resolve) ?? resolve());
});

async function openMap(options, management) {
  const page = await browser.newPage({ deviceScaleFactor: 1, ...options });
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  await page.addInitScript(() => {
    window.__charts = [];
    document.addEventListener("observatory:open-chart", event => window.__charts.push(event.detail));
  });
  await page.goto(origin + "/#key=fixture-read" + (management ? "&manage=fixture-manage" : ""));
  await page.locator("#map-navigation summary").click();
  await expect(page.locator("#waypoints-list")).toContainText("North Pier");
  await page.getByRole("tab", { name: "Airfields" }).click();
  return { page, errors };
}

async function capture(page, name) {
  if (screenshots) await page.screenshot({ path: path.join(screenshots, name + ".png") });
}

/** Counts opaque overlay pixels of one RGB colour, as drawn by a full-strength stroke. */
async function countPixels(page, [red, green, blue]) {
  return page.locator("#map").evaluate((canvas, colour) => {
    const { data } = canvas.getContext("2d").getImageData(0, 0, canvas.width, canvas.height);
    let count = 0;
    for (let index = 0; index < data.length; index += 4) {
      if (data[index] === colour[0] && data[index + 1] === colour[1] && data[index + 2] === colour[2] && data[index + 3] === 255) count++;
    }
    return count;
  }, [red, green, blue]);
}

test("managed map creates an airfield, a SID with an arc and constraints, and a STAR with a new fix", { timeout: 60000 }, async () => {
  resetFixture();
  const { page, errors } = await openMap({ viewport: { width: 1280, height: 860 } }, true);
  // The map fits 32 blocks around the origin at 8 pixels per block, so world X/Z map to these pixels.
  const at = (x, z) => page.mouse.click(640 + x * 8, 430 + z * 8);
  try {
    await page.locator("#view-2d").click();
    await expect(page.locator("#airfield-list")).toContainText("Harbor Field");
    await page.getByRole("button", { name: "＋ Airfield" }).click();
    const airfieldForm = page.locator("#airfield-form");
    await airfieldForm.getByLabel("Name").fill("Skyport");
    await airfieldForm.getByLabel("Ident").fill("sky1");
    await expect(airfieldForm.getByLabel("Ident")).toHaveValue("SKY1");
    // A zone already at another airfield is shown but can't be chosen.
    await expect(airfieldForm.locator(".airfield-zone").filter({ hasText: "Far Field" })).toContainText("In Harbor Field");
    await expect(airfieldForm.getByRole("checkbox", { name: /Far Field/ })).toBeDisabled();
    await airfieldForm.getByRole("checkbox", { name: /Dock Ring/ }).check();
    await airfieldForm.getByRole("checkbox", { name: /Sky Pad/ }).check();
    await airfieldForm.getByRole("button", { name: "Save airfield" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText("Airfield saved");
    const airfieldWrite = state.writes.at(-1);
    assert.equal(airfieldWrite.collection, "airfields");
    assert.deepEqual(airfieldWrite.body, { name: "Skyport", ident: "SKY1", dimension, landingZoneIds: ["dock-zone", "pad-zone"],
      expectedRevision: 0 });
    const airfieldId = airfieldWrite.id;
    await expect(page.locator("#airfield-title")).toHaveText("SKY1 · Skyport · v1");
    await expect(page.locator("#airfield-description")).toHaveText("Landing zones: Dock Ring, Sky Pad");

    // A SID from Dock Ring: straight to ALPHA at or above 80, then an arc right to BRAVO between 95 and 110 at 20 b/s.
    await page.getByRole("button", { name: "＋ SID" }).click();
    const form = page.locator("#procedure-form");
    await expect(page.locator("#procedure-airfield")).toHaveValue(airfieldId);
    await expect(page.locator("#procedure-zone")).toHaveValue("dock-zone");
    await expect(page.locator("#procedure-problems")).toContainText("Point 1: Choose a fix");
    await form.getByLabel("Name", { exact: true }).fill("North One");
    await page.locator("#procedure-fix").selectOption("alpha");
    await form.getByLabel("Min altitude").fill("80");
    await expect(page.locator("#procedure-point-summary")).toHaveText("Nominal Y 90 · ≥ 80");
    await page.getByRole("button", { name: "＋ Point" }).click();
    await page.locator("#procedure-fix").selectOption("bravo");
    await form.getByLabel("Min altitude").fill("115");
    await form.getByLabel("Max altitude").fill("110");
    await expect(page.locator("#procedure-problems")).toContainText("Point 2: The minimum altitude must not be above the maximum");
    await expect(form.getByRole("button", { name: "Save SID" })).toBeVisible();
    await form.getByLabel("Min altitude").fill("95");
    await form.getByLabel("Max speed (b/s)").fill("20");
    await form.getByLabel("Shape").selectOption("right");
    await form.locator("[name=legCentre]").selectOption("custom");
    await form.getByLabel("Centre X").fill("-5");
    await form.getByLabel("Centre Z").fill("0");
    // The centre must be the same distance from both fixes.
    await expect(page.locator("#procedure-problems")).toContainText("Point 2:");
    await form.getByLabel("Centre Z").fill("-5");
    await expect(page.locator("#procedure-problems")).toBeHidden();
    await expect(page.locator("#procedure-point-summary")).toHaveText("Nominal Y 100 · 95–110 · ≤ 20 b/s");
    await expect(page.locator("#procedure-point-list")).toContainText("95–110 · ≤ 20 b/s · ↷ arc");
    await capture(page, "sid-editor-1280");
    await form.getByRole("button", { name: "Save SID" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText("SID saved");
    const sidWrite = state.writes.at(-1);
    assert.equal(sidWrite.collection, "procedures");
    assert.deepEqual(sidWrite.body, { name: "North One", kind: "sid", airfieldId, dimension, zoneId: "dock-zone",
      points: [{ fixId: "alpha", minAltitude: 80 },
        { fixId: "bravo", leg: { type: "arc", turn: "right", centerX: -5, centerZ: -5 }, minAltitude: 95, maxAltitude: 110, maxSpeed: 20 }],
      expectedRevision: 0 });
    await expect(page.locator("#procedure-title")).toHaveText("North One");
    await expect(page.locator("#procedure-description")).toHaveText("SID · SKY1 · Skyport · v1");
    await expect(page.locator("#procedure-points")).toContainText("Dock Ring");
    await expect(page.locator("#procedure-points")).toContainText("≥ 80 · Y 90");
    await expect(page.locator("#procedure-points")).toContainText("95–110 · ≤ 20 b/s · Y 100");
    await expect(page.locator("#airfield-sids")).toContainText("North One");
    await expect.poll(() => countPixels(page, sidPink)).toBeGreaterThan(60);

    // A STAR from CHARLIE through a new fix placed on the map to DELTA at or below 80.
    await page.getByRole("button", { name: "＋ STAR" }).click();
    await form.getByLabel("Name", { exact: true }).fill("Pad Arrival");
    await expect(page.locator("#procedure-zone")).toBeHidden();
    await page.locator("#procedure-fix").selectOption("charlie");
    await expect(page.locator("#procedure-leg-first")).toBeVisible();
    await page.getByRole("button", { name: "＋ Point" }).click();
    await page.getByRole("button", { name: "＋ New fix" }).click();
    await expect(page.locator("#navigation-placement-label")).toHaveText("Click the map to place the new fix");
    await at(22, -4);
    await form.getByLabel("Fix name").fill("ECHO");
    await form.getByLabel("Y", { exact: true }).fill("82");
    await page.getByRole("button", { name: "Save fix" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText("Fix ECHO saved");
    const fixWrite = state.writes.at(-1);
    assert.equal(fixWrite.collection, "markers");
    assert.deepEqual(fixWrite.body, { label: "ECHO", category: "waypoint", dimension, x: 22, y: 82, z: -4 });
    await expect(page.locator("#procedure-fix")).toHaveValue(fixWrite.id);
    await page.getByRole("button", { name: "＋ Point" }).click();
    await page.locator("#procedure-fix").selectOption("delta");
    await form.getByLabel("Max altitude").fill("80");
    // Reordering: DELTA moves before ECHO and back again.
    await page.getByRole("button", { name: "Move point earlier" }).click();
    await expect(page.locator("#procedure-point-list li").nth(1)).toContainText("DELTA");
    await page.getByRole("button", { name: "Move point later" }).click();
    await expect(page.locator("#procedure-point-list li").nth(2)).toContainText("DELTA");
    await form.getByRole("button", { name: "Save STAR" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText("STAR saved");
    assert.deepEqual(state.writes.at(-1).body, { name: "Pad Arrival", kind: "star", airfieldId, dimension,
      points: [{ fixId: "charlie" }, { fixId: fixWrite.id }, { fixId: "delta", maxAltitude: 80 }], expectedRevision: 0 });
    await expect(page.locator("#procedure-description")).toHaveText("STAR · SKY1 · Skyport · v1");
    await expect(page.locator("#procedure-feeds")).toHaveText(
      "Feeds no approach yet. An approach at this airfield whose first gate uses DELTA continues it.");
    await expect.poll(() => countPixels(page, starViolet)).toBeGreaterThan(30);
    await capture(page, "star-detail-2d-1280");
    // Both procedures draw in the tilted view too.
    await page.locator("#view-3d").click();
    await expect(page.locator("#viewport")).toHaveAttribute("data-mode", "3d");
    await expect.poll(() => countPixels(page, starViolet)).toBeGreaterThan(20);
    await capture(page, "star-detail-3d-1280");
    // The SIDs and STARs layer toggle hides them.
    await page.locator("#view-2d").click();
    await page.locator("#map-drawer > summary").click();
    await page.getByLabel("SIDs and STARs").uncheck();
    await expect.poll(() => countPixels(page, starViolet)).toBe(0);
    assert.equal(await countPixels(page, sidPink), 0);
    await page.getByLabel("SIDs and STARs").check();
    await expect.poll(() => countPixels(page, starViolet)).toBeGreaterThan(30);
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("an approach gate follows its fix, a STAR feeds the approach, and Chart asks for each chart", { timeout: 45000 }, async () => {
  resetFixture({ airfields: [harborField, skyport], procedures: [northOne, padArrival] });
  const { page, errors } = await openMap({ viewport: { width: 1280, height: 860 } }, true);
  try {
    await page.locator("#airfield-list").getByRole("button", { name: /Skyport/ }).click();
    await page.locator("#airfield-stars").getByRole("button", { name: /Pad Arrival/ }).click();
    await expect(page.locator("#procedure-feeds")).toContainText("Feeds no approach yet");
    // Chart opens the chart viewer on the procedure's geometry, and closing it returns to the map.
    const viewer = page.locator("#chart-viewer");
    await page.locator("#procedure-chart").click();
    await expect(viewer).toBeVisible();
    await expect(page.locator("#chart-sheet svg")).toBeVisible();
    await expect(page.locator("#chart-sheet")).toContainText("Pad Arrival");
    await capture(page, "star-chart-1280");
    await page.locator("#chart-close").click();
    await expect(viewer).toBeHidden();
    await page.locator("#airfield-sids").getByRole("button", { name: /North One/ }).click();
    await page.locator("#procedure-chart").click();
    await expect(page.locator("#chart-sheet")).toContainText("North One");
    await expect(page.locator("#chart-sheet")).toContainText("≤ 20 b/s");
    await capture(page, "sid-chart-1280");
    await page.locator("#chart-close").click();
    await expect(viewer).toBeHidden();
    assert.deepEqual(await page.evaluate(() => window.__charts),
      [{ kind: "star", id: "pad-arrival" }, { kind: "sid", id: "north-one" }]);

    // Pad Final belongs to Skyport, and its first gate follows DELTA, the STAR's last fix.
    await page.getByRole("tab", { name: "Approaches" }).click();
    await page.locator("#approach-select").selectOption("pad-final");
    await page.locator("#approach-edit").click();
    const form = page.locator("#approach-form");
    await form.getByLabel("Airfield").selectOption("skyport");
    await page.locator("#gate-editor-list").getByRole("button", { name: /Join/ }).click();
    await page.locator("#gate-fix").selectOption("delta");
    await expect(form.getByLabel("X", { exact: true })).toHaveValue("14");
    await expect(form.getByLabel("Z", { exact: true })).toHaveValue("0");
    await expect(form.getByLabel("X", { exact: true })).toBeDisabled();
    await expect(form.getByLabel("Y", { exact: true })).toHaveValue("76");
    await expect(form.getByLabel("Y", { exact: true })).toBeEnabled();
    await expect(page.locator("#gate-fix-note")).toHaveText("X and Z follow the fix. Y is this gate's own.");
    await expect(page.locator("#gate-editor-list")).toContainText("◇ DELTA");
    await capture(page, "approach-fix-gate-1280");
    await form.getByRole("button", { name: "Save approach" }).click();
    await expect(page.locator("#approach-title")).toContainText("Pad Final");
    const write = state.writes.at(-1);
    assert.equal(write.body.airfieldId, "skyport");
    assert.equal(write.body.landingZoneId, "pad-zone");
    assert.deepEqual({ fixId: write.body.gates[0].fixId, x: write.body.gates[0].x, y: write.body.gates[0].y, z: write.body.gates[0].z },
      { fixId: "delta", x: 14, y: 76, z: 0 });
    assert.equal(write.body.gates[1].fixId, undefined);
    await expect(page.locator("#approach-description")).toHaveText("SKY1 · Skyport · Fed by Pad Arrival");
    await page.locator("#approach-chart").click();
    assert.deepEqual((await page.evaluate(() => window.__charts)).at(-1), { kind: "approach", id: "pad-final" });
    // This fixture serves no approach chart data; the viewer's own tests cover approach charts.
    await expect(viewer).toBeVisible();
    await page.locator("#chart-close").click();
    await expect(viewer).toBeHidden();

    // Moving DELTA moves the gate's X and Z; the gate keeps its own Y.
    state.markers = state.markers.map(marker => marker.id === "delta" ? { ...marker, x: 16, z: 2, y: 90 } : marker);
    await page.locator("#approach-edit").click();
    await expect(form.getByLabel("X", { exact: true })).toHaveValue("16");
    await expect(form.getByLabel("Z", { exact: true })).toHaveValue("2");
    await expect(form.getByLabel("Y", { exact: true })).toHaveValue("76");
    await form.getByRole("button", { name: "Cancel" }).click();

    await page.getByRole("tab", { name: "Airfields" }).click();
    await page.locator("#airfield-stars").getByRole("button", { name: /Pad Arrival/ }).click();
    await expect(page.locator("#procedure-feeds")).toHaveText("Feeds Pad Final");
    await expect(page.locator("#airfield-approaches")).toContainText("Pad Final");
    await expect(page.locator("#airfield-approaches")).toContainText("from Pad Arrival");
    await page.getByRole("tab", { name: "Waypoints" }).click();
    await page.locator("#waypoints-list").getByRole("button", { name: /DELTA/ }).click();
    await expect(page.locator("#waypoint-usage")).toContainText("Pad Arrival (STAR)");
    await expect(page.locator("#waypoint-usage")).toContainText("Pad Final (approach)");
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("the server's 409 reasons show as written for a stale SID and blocked deletes", { timeout: 45000 }, async () => {
  resetFixture({ airfields: [harborField, skyport], procedures: [northOne, padArrival] });
  const { page, errors } = await openMap({ viewport: { width: 1280, height: 860 } }, true);
  try {
    await page.locator("#airfield-list").getByRole("button", { name: /Skyport/ }).click();
    await page.locator("#airfield-sids").getByRole("button", { name: /North One/ }).click();
    await page.locator("#procedure-edit").click();
    const form = page.locator("#procedure-form");
    await expect(form.getByLabel("Name", { exact: true })).toHaveValue("North One");
    // A saved arc keeps its centre.
    await page.locator("#procedure-point-list").getByRole("button", { name: /BRAVO/ }).click();
    await expect(form.getByLabel("Shape")).toHaveValue("right");
    await expect(form.getByLabel("Centre X")).toHaveValue("-5");
    // Someone else saves the SID meanwhile.
    state.procedures = state.procedures.map(procedure => procedure.id === "north-one" ? { ...procedure, revision: 3 } : procedure);
    await form.getByLabel("Name", { exact: true }).fill("North Two");
    await form.getByRole("button", { name: "Save SID" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText("Procedure changed. Reload its current revision.");
    assert.equal(state.writes.at(-1).body.expectedRevision, 2);
    await expect(form).toBeVisible();
    await form.getByRole("button", { name: "Cancel" }).click();

    // An airfield with procedures can't be deleted; the reason names them.
    await page.locator("#airfield-edit").click();
    await page.locator("#airfield-delete").click();
    await page.getByRole("dialog").getByRole("button", { name: "Delete" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText(
      'The SID "North One" uses this airfield. Used by North One (SID), Pad Arrival (STAR).');
    await expect(page.locator("#airfield-form")).toBeVisible();
    await page.locator("#airfield-cancel").click();

    // A fix in use can't be deleted either.
    await page.getByRole("tab", { name: "Waypoints" }).click();
    await page.locator("#waypoints-list").getByRole("button", { name: /ALPHA/ }).click();
    await expect(page.locator("#waypoint-usage")).toHaveText("Fix for North One (SID)");
    await page.locator("#waypoint-edit").click();
    await expect(page.locator("#waypoint-form-usage")).toContainText("It can't be deleted while they use it.");
    await page.locator("#waypoint-delete").click();
    await page.getByRole("dialog").getByRole("button", { name: "Delete" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText(
      'The SID "North One" uses this waypoint. Used by North One (SID).');
    assert.ok(state.markers.some(marker => marker.id === "alpha"));

    // A STAR deletes with its revision.
    await page.getByRole("tab", { name: "Airfields" }).click();
    await page.locator("#airfield-stars").getByRole("button", { name: /Pad Arrival/ }).click();
    await page.locator("#procedure-edit").click();
    await page.locator("#procedure-delete").click();
    await page.getByRole("dialog").getByRole("button", { name: "Delete" }).click();
    await expect(page.locator("#navigation-feedback")).toHaveText("STAR deleted");
    assert.deepEqual(state.writes.at(-1).query, { expectedRevision: "1" });
    await expect(page.locator("#airfield-stars")).not.toContainText("Pad Arrival");
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("a view-only phone sees airfields, procedures and fixes without editing, and the idle map doesn't redraw", { timeout: 45000 },
  async () => {
    resetFixture({ airfields: [harborField, skyport], procedures: [northOne, padArrival],
      approaches: [{ ...padFinal, airfieldId: "skyport", gates: [{ ...padFinal.gates[0], x: 14, z: 0, fixId: "delta" }, padFinal.gates[1]] }] });
    const { page, errors } = await openMap({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true }, false);
    try {
      const panel = page.locator(".navigation-panel");
      const fits = async () => {
        const box = await panel.boundingBox();
        assert.ok(box.x >= 0 && box.x + box.width <= 390 && box.y >= 0 && box.y + box.height <= 844, JSON.stringify(box));
        // No tab label is cut off and nothing scrolls sideways.
        const clipped = await page.locator(".navigation-tabs button").evaluateAll(buttons =>
          buttons.filter(button => button.scrollWidth > button.clientWidth).map(button => button.textContent));
        assert.deepEqual(clipped, []);
        assert.ok(await panel.evaluate(element => element.scrollWidth <= element.clientWidth));
      };
      await fits();
      await expect(page.locator("#airfield-new")).toBeHidden();
      await expect(page.locator("#airfield-list")).toContainText("SKY1 · 2 zones · 1 SID · 1 STAR");
      await capture(page, "viewer-airfields-390");
      await page.locator("#airfield-list").getByRole("button", { name: /Skyport/ }).click();
      await expect(page.locator("#airfield-edit")).toBeHidden();
      await expect(page.locator("#sid-new")).toBeHidden();
      await expect(page.locator("#star-new")).toBeHidden();
      await expect(page.locator("#airfield-approaches")).toContainText("Pad Final");
      await page.locator("#airfield-stars").getByRole("button", { name: /Pad Arrival/ }).click();
      await expect(page.locator("#procedure-edit")).toBeHidden();
      await expect(page.locator("#procedure-feeds")).toHaveText("Feeds Pad Final");
      // A view-only link opens charts too.
      await page.locator("#procedure-chart").click();
      assert.deepEqual(await page.evaluate(() => window.__charts), [{ kind: "star", id: "pad-arrival" }]);
      await expect(page.locator("#chart-sheet")).toContainText("Pad Arrival");
      await capture(page, "viewer-star-chart-390");
      await page.locator("#chart-close").click();
      await expect(page.locator("#chart-viewer")).toBeHidden();
      await fits();
      await capture(page, "viewer-star-390");
      await page.getByRole("tab", { name: "Approaches" }).click();
      await page.locator("#approach-select").selectOption("pad-final");
      await expect(page.locator("#approach-description")).toHaveText("SKY1 · Skyport · Fed by Pad Arrival");
      await expect(page.locator("#approach-edit")).toBeHidden();
      await page.getByRole("tab", { name: "Waypoints" }).click();
      await page.locator("#waypoints-list").getByRole("button", { name: /DELTA/ }).click();
      await expect(page.locator("#waypoint-usage")).toHaveText("Fix for Pad Arrival (STAR), Pad Final (approach)");
      assert.equal(state.writes.length, 0);

      // Once the lists are current, polling revalidates them and the map draws nothing new.
      await page.locator("#map-navigation summary").click();
      await expect.poll(() => countPixels(page, starViolet)).toBeGreaterThan(10);
      await page.evaluate(() => {
        window.__frames = [];
        const request = window.requestAnimationFrame.bind(window);
        window.requestAnimationFrame = callback => {
          const stack = new Error().stack;
          return request(time => {
            window.__frames.push(stack);
            callback(time);
          });
        };
      });
      await page.waitForTimeout(800);
      const matches = state.listMatches;
      const frames = await page.evaluate(() => window.__frames.length);
      await page.waitForTimeout(3500);
      assert.ok(state.listMatches > matches, "the lists were revalidated while idle");
      // The map's own marker feed repaints its overlay on each snapshot; Navigation must add nothing while idle.
      const idle = await page.evaluate(start => window.__frames.slice(start), frames);
      const navigation = /(navigation|airfields-panel|procedure-editor|procedure-draw|map-edit|map-editor)\.js/;
      assert.deepEqual(idle.filter(stack => navigation.test(stack)), [], "an idle map with procedures must not redraw");
      assert.deepEqual(errors, []);
    } finally { await page.close(); }
  });

test("the procedure editor fits a managed phone", { timeout: 30000 }, async () => {
  resetFixture({ airfields: [harborField, skyport], procedures: [northOne] });
  const { page, errors } = await openMap({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true }, true);
  try {
    await page.locator("#airfield-list").getByRole("button", { name: /Skyport/ }).click();
    await page.locator("#airfield-sids").getByRole("button", { name: /North One/ }).click();
    await page.locator("#procedure-edit").click();
    await page.locator("#procedure-point-list").getByRole("button", { name: /BRAVO/ }).click();
    const panel = page.locator(".navigation-panel");
    const box = await panel.boundingBox();
    assert.ok(box.x >= 0 && box.x + box.width <= 390 && box.y >= 0 && box.y + box.height <= 844, JSON.stringify(box));
    assert.ok(await panel.evaluate(element => element.scrollWidth <= element.clientWidth));
    for (const label of ["Min altitude", "Max altitude", "Max speed (b/s)", "Centre X"]) {
      const field = await page.locator("#procedure-form").getByLabel(label).boundingBox();
      assert.ok(field.width >= 60 && field.x + field.width <= 390, label);
    }
    await capture(page, "sid-editor-390");
    await page.locator("#procedure-form").getByRole("button", { name: "Cancel" }).click();
    await page.locator("#airfield-edit").click();
    await capture(page, "airfield-form-390");
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});
