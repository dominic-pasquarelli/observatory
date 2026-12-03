// The chart viewer against a mocked Observatory listener that sends the real Content-Security-Policy.
const assert = require("node:assert/strict");
const { createHash } = require("node:crypto");
const { createServer } = require("node:http");
const { readFile } = require("node:fs/promises");
const { readFileSync } = require("node:fs");
const path = require("node:path");
const { after, before, test } = require("node:test");
const { chromium, expect } = require("playwright/test");

const resources = path.join(__dirname, "../../main/resources/observatory-map");
// The listener's policy, read from its source so this test follows any change to it.
const policy = [...readFileSync(path.join(__dirname, "../../main/java/dev/observatory/map/MapHttp.java"), "utf8")
  .match(/String POLICY = ([\s\S]*?);\n/)[1].matchAll(/"([^"]*)"/g)].map(match => match[1]).join("");
const rgb = Buffer.alloc(16 * 16 * 3);
const height = Buffer.alloc(16 * 16 * 2);
for (let cell = 0; cell < 256; cell++) {
  rgb.set([72, 98, 74], cell * 3);
  height.writeInt16LE(64, cell * 2);
}
const tiles = [-1, 0].flatMap(x => [-1, 0].map(z => ({ x, z, rgb: rgb.toString("base64"), height: height.toString("base64") })));
let fixtures;
let browser;
let server;
let origin;
let state;

function resetFixture() {
  state = { run: "first-run", sampledAt: Date.now(), requests: [], missing: new Set(), conflicts: new Map(), drop: false,
    deny: false, failObstructions: false };
}

/** Sends JSON; with `req`, answers an unchanged list with 304 as the listener does, so polling doesn't redraw. */
function send(res, status, value, req) {
  res.setHeader("X-Observatory-Run", state.run);
  const payload = value == null ? "" : JSON.stringify(value);
  if (req) {
    const etag = '"' + createHash("sha256").update(payload).digest("hex") + '"';
    res.setHeader("ETag", etag);
    if (req.headers["if-none-match"] === etag) return res.writeHead(304).end();
  }
  res.writeHead(status, { "Content-Type": "application/json" }).end(payload);
}

/** The chart's records by path, as the listener would return them. */
function chartRecord(pathname) {
  const { sidRecord, sidGeometry, starRecord, starGeometry, approach, approachGeometryResponse, airfield } = fixtures;
  const records = {
    "/api/v1/procedures/north-one": sidRecord, "/api/v1/procedures/north-one/geometry": sidGeometry,
    "/api/v1/procedures/east-arrival": starRecord, "/api/v1/procedures/east-arrival/geometry": starGeometry,
    "/api/v1/approaches/north-pad-approach": approach, "/api/v1/approaches/north-pad-approach/geometry": approachGeometryResponse,
    "/api/v1/airfields/skyhaven": airfield
  };
  return records[pathname];
}

async function serve(req, res) {
  res.setHeader("Content-Security-Policy", policy);
  const { pathname, searchParams } = new URL(req.url, "http://localhost");
  if (!pathname.startsWith("/api/")) {
    const file = pathname === "/" ? "index.html" : path.basename(pathname);
    const contentType = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css" }[path.extname(file)];
    if (!contentType) return send(res, 404);
    res.writeHead(200, { "Content-Type": contentType }).end(await readFile(path.join(resources, file)));
    return;
  }
  // A chart reads single records; the Navigation drawer's airfield and procedure lists aren't chart reads.
  const chart = /^\/api\/v1\/(procedures|airfields|approaches)\/[\w-]+/.test(pathname);
  if (chart) state.requests.push({ path: pathname, query: Object.fromEntries(searchParams), auth: req.headers.authorization });
  if (chart && state.drop) return req.socket.destroy();
  if (req.headers.authorization !== "Bearer fixture-read" || chart && state.deny) return send(res, 401);
  const { dimension, zones, obstructions, approach } = fixtures;
  const base = { schemaVersion: 1, worldId: "demo-save", dimension };
  if (pathname === "/api/v1/map") {
    const part = searchParams.get("part");
    return send(res, 200, { schemaVersion: 1, sampledAt: state.sampledAt, dimensions: [{ id: dimension, center: { x: 0, z: 0 },
      tiles: part === "terrain" ? tiles : [], markers: [] }] }, req);
  }
  if (pathname === "/api/v1/zones") {
    if (searchParams.get("dimension") !== dimension) return send(res, 400);
    return send(res, 200, { ...base, zones }, req);
  }
  if (pathname === "/api/v1/obstructions") {
    if (state.failObstructions) return send(res, 500);
    return send(res, 200, { ...base, obstructions }, req);
  }
  if (pathname === "/api/v1/markers") return send(res, 200, { ...base, markers: [] }, req);
  if (pathname === "/api/v1/approaches") return send(res, 200, { ...base, approaches: [approach] }, req);
  if (pathname === "/api/v1/fixes") {
    return send(res, 200, { ...base, fixes: [{ id: "downwind", name: "DOWNWIND", category: "waypoint", x: 140, y: 110, z: 40,
      usedBy: [] }] }, req);
  }
  if (pathname === "/api/v1/procedures") {
    const { starRecord, starGeometry } = fixtures;
    const stars = [{ ...starRecord, feeds: starGeometry.feeds }].filter(star => !searchParams.has("kind") || searchParams.get("kind") === "star");
    return send(res, 200, { ...base, procedures: stars }, req);
  }
  if (state.conflicts.has(pathname)) {
    // The listener answers a route it can't resolve with 409 and a plain-text reason.
    res.setHeader("X-Observatory-Run", state.run);
    return res.writeHead(409, { "Content-Type": "text/plain; charset=utf-8" }).end(state.conflicts.get(pathname));
  }
  const record = chartRecord(pathname);
  if (!record || state.missing.has(pathname)) return send(res, 404);
  return send(res, 200, record);
}

before(async () => {
  fixtures = await import("../js/fixtures/chart-fixtures.mjs");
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

/** Opens the map with the viewer link, or the management link with `management`, and waits for it to go live. */
async function openMap(page, management = false) {
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  // Failed fetches the map expects (unsupported feeds, 401 and 404 answers) aren't errors here; policy violations are.
  page.on("console", message => {
    if (message.type() === "error" && /Content.Security.Policy|Refused to/i.test(message.text())) errors.push(message.text());
  });
  await page.goto(origin + "/#key=fixture-read" + (management ? "&manage=fixture-manage" : ""));
  await expect(page.locator("#connection")).toHaveText("Live");
  return errors;
}

function openChart(page, detail) {
  return page.evaluate(value => document.dispatchEvent(new CustomEvent("observatory:open-chart", { detail: value })), detail);
}

const dialog = page => page.locator("#chart-viewer");
const sheet = page => page.locator("#chart-sheet svg");

test("the map link opens SID, STAR and approach charts, keeps map keys out, and returns focus", { timeout: 40000 }, async () => {
  resetFixture();
  const page = await browser.newPage({ viewport: { width: 1280, height: 860 } });
  try {
    const errors = await openMap(page);
    await page.locator("#map-navigation summary").click();
    await page.locator("#map-navigation summary").focus();
    await openChart(page, { kind: "sid", id: "north-one" });
    await expect(page.getByRole("dialog", { name: "SID North One departure" })).toBeVisible();
    await expect(sheet(page)).toContainText("NOVAK");
    await expect(sheet(page)).toContainText("Departs from North Pad");
    await expect(page.locator("#chart-viewer-status")).toHaveText("Ready to print or save.");
    await expect(page.getByRole("button", { name: "Print" })).toBeEnabled();
    await expect(page.getByRole("button", { name: "Close chart" })).toBeFocused();
    // Every read used the map key, and the zones and obstructions are the procedure's dimension.
    assert.deepEqual([...new Set(state.requests.map(request => request.auth))], ["Bearer fixture-read"]);
    assert.deepEqual(state.requests.map(request => request.path).sort(), ["/api/v1/airfields/skyhaven", "/api/v1/procedures/north-one",
      "/api/v1/procedures/north-one/geometry"]);
    // Map shortcuts don't reach the map behind the chart, and Escape closes only the chart.
    await expect.poll(() => page.evaluate(() => location.hash)).toContain("x=");
    const view = await page.evaluate(() => location.hash);
    for (const key of ["ArrowLeft", "ArrowUp", "+", "f"]) await page.keyboard.press(key);
    await page.waitForTimeout(700);
    assert.equal(await page.evaluate(() => location.hash), view, "the map didn't move");
    await page.keyboard.press("Escape");
    await expect(dialog(page)).toBeHidden();
    await expect(page.locator("#map-navigation")).toHaveAttribute("open", "");
    await expect(page.locator("#map-navigation summary")).toBeFocused();
    await expect(page.locator("html")).not.toHaveClass(/chart-open/);

    await openChart(page, { kind: "star", id: "east-arrival" });
    await expect(page.getByRole("dialog", { name: "STAR Eastern Arrival" })).toBeVisible();
    await expect(sheet(page)).toContainText("Continues to: North Pad Approach.");
    await page.getByRole("button", { name: "Close chart" }).click();
    await expect(dialog(page)).toBeHidden();

    // The existing approach detail view opens the same viewer.
    await page.getByRole("tab", { name: "Approaches" }).click();
    await page.locator("#approach-select").selectOption("north-pad-approach");
    await page.getByRole("button", { name: "Chart", exact: true }).click();
    await expect(page.getByRole("dialog", { name: "APP North Pad Approach" })).toBeVisible();
    await expect(sheet(page)).toContainText("Lands at North Pad");
    await expect(sheet(page)).toContainText("Fed by: Eastern Arrival.");
    await expect(sheet(page).locator(".chart-heading")).toHaveCount(4);
    await page.getByRole("button", { name: "Close chart" }).click();
    await expect(page.getByRole("button", { name: "Chart", exact: true })).toBeFocused();
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("printing shows only the chart on one landscape page, and Save SVG downloads a valid file", { timeout: 40000 }, async () => {
  resetFixture();
  const page = await browser.newPage({ viewport: { width: 1280, height: 860 } });
  try {
    const errors = await openMap(page, true);
    await openChart(page, { kind: "sid", id: "north-one" });
    await expect(sheet(page)).toContainText("HIGHWAY");
    // The management link reads with its map key too.
    assert.ok(state.requests.every(request => request.auth === "Bearer fixture-read"));

    await page.evaluate(() => {
      window.printed = 0;
      window.print = () => { window.printed++; };
    });
    await page.getByRole("button", { name: "Print" }).click();
    assert.equal(await page.evaluate(() => window.printed), 1);

    await page.emulateMedia({ media: "print" });
    await expect(page.locator("#viewport")).toBeHidden();
    await expect(page.locator(".chart-viewer-bar")).toBeHidden();
    await expect(sheet(page)).toBeVisible();
    // 263 mm wide and so 186 mm tall, inside A4 and Letter landscape, rather than a small fallback size.
    const box = await sheet(page).boundingBox();
    assert.ok(Math.abs(box.width - 263 * 96 / 25.4) < 2, `the chart prints 263 mm wide, not ${box.width}px`);
    assert.ok(Math.abs(box.width / box.height - 1123 / 794) < .01, "the chart keeps its proportions");
    for (const format of ["A4", "Letter"]) {
      const pdf = (await page.pdf({ format, landscape: true })).toString("latin1");
      assert.equal(pdf.match(/\/Type\s*\/Page\b(?!s)/g)?.length, 1, format + " prints on one page");
    }
    await page.emulateMedia({ media: "screen" });
    await expect(page.locator("#viewport")).toBeVisible();

    const [download] = await Promise.all([page.waitForEvent("download"), page.getByRole("button", { name: "Save SVG" }).click()]);
    assert.equal(download.suggestedFilename(), "sky1-sid-north-one-departure-r3.svg");
    const text = await readFile(await download.path(), "utf8");
    assert.ok(text.startsWith('<?xml version="1.0" encoding="UTF-8"?>\n<svg xmlns="http://www.w3.org/2000/svg"'));
    const parsed = await page.evaluate(source => {
      const document = new DOMParser().parseFromString(source, "image/svg+xml");
      return { errors: document.getElementsByTagName("parsererror").length, root: document.documentElement.localName,
        viewBox: document.documentElement.getAttribute("viewBox"), width: document.documentElement.getAttribute("width"),
        title: document.querySelector("title")?.textContent };
    }, text);
    assert.deepEqual(parsed, { errors: 0, root: "svg", viewBox: "0 0 1123 794", width: "297mm",
      title: "SID North One departure · Observatory chart" });
    await expect(page.locator("#chart-viewer-status")).toHaveText("Saved as sky1-sid-north-one-departure-r3.svg.");
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("loading problems are explained in plain language and can be retried", { timeout: 40000 }, async () => {
  resetFixture();
  const page = await browser.newPage({ viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
  try {
    const errors = await openMap(page);
    const status = page.locator("#chart-viewer-status");
    await openChart(page, { kind: "plan", id: "north-one" });
    await expect(status).toHaveText("This chart link isn't valid.");

    state.missing.add("/api/v1/procedures/gone/geometry");
    await openChart(page, { kind: "sid", id: "gone" });
    await expect(status).toContainText("This SID isn't available. It may have been deleted");
    await expect(page.getByRole("button", { name: "Print" })).toBeDisabled();
    await expect(page.getByRole("button", { name: "Save SVG" })).toBeDisabled();

    // A damaged save: the procedure names a waypoint that no longer exists, and the server says so.
    const reason = "Procedure broken at revision 3 names a waypoint or landing zone that is missing.";
    for (const suffix of ["", "/geometry"]) state.conflicts.set("/api/v1/procedures/broken" + suffix, reason);
    await openChart(page, { kind: "sid", id: "broken" });
    await expect(status).toHaveText("This SID can't be charted. " + reason);
    await expect(page.getByRole("button", { name: "Try again" })).toBeVisible();

    state.drop = true;
    await openChart(page, { kind: "star", id: "east-arrival" });
    await expect(status).toHaveText("Couldn't reach Observatory. Check that the world and the map are running, then try again.");
    const retry = page.getByRole("button", { name: "Try again" });
    await expect(retry).toBeFocused();
    // The dialog and its controls fit a phone screen.
    for (const selector of ["#chart-viewer", "#chart-close", "#chart-retry"]) {
      const box = await page.locator(selector).boundingBox();
      assert.ok(box.x >= 0 && box.x + box.width <= 390 && box.y >= 0 && box.y + box.height <= 844, selector + " fits");
    }
    state.drop = false;
    state.failObstructions = true;
    await retry.click();
    await expect(sheet(page)).toContainText("Obstructions could not be loaded and are not shown.");
    await expect(status).toHaveText("Ready to print or save.");
    await expect(page.getByRole("button", { name: "Close chart" }), "focus stays in the dialog").toBeFocused();

    state.deny = true;
    await page.getByRole("button", { name: "Close chart" }).click();
    await openChart(page, { kind: "approach", id: "north-pad-approach" });
    await expect(status).toHaveText("This map link no longer has access. Open a new map link from Minecraft.");
    await expect(page.locator("#connection")).toHaveText("Access expired");
    assert.deepEqual(errors, []);
  } finally { await page.close(); }
});

test("an idle map requests no frames while a chart is open", { timeout: 40000 }, async () => {
  resetFixture();
  const context = await browser.newContext({ viewport: { width: 1100, height: 760 } });
  await context.addInitScript(() => {
    window.frameRequests = 0;
    const request = window.requestAnimationFrame.bind(window);
    window.requestAnimationFrame = callback => {
      window.frameRequests++;
      return request(callback);
    };
  });
  const page = await context.newPage();
  try {
    const errors = await openMap(page);
    const frames = () => page.evaluate(() => window.frameRequests);
    const quiet = async (duration = 1500) => {
      const start = await frames();
      await page.waitForTimeout(duration);
      return await frames() - start;
    };
    await expect.poll(quiet, { timeout: 25000, intervals: [100], message: "the map settles" }).toBe(0);
    await openChart(page, { kind: "approach", id: "north-pad-approach" });
    await expect(sheet(page)).toContainText("North Pad Approach");
    // Long enough for the map to poll its markers and terrain at least once.
    assert.equal(await quiet(4000), 0, "no map frames while the chart is open");
    await page.keyboard.press("Escape");
    await expect(dialog(page)).toBeHidden();
    assert.deepEqual(errors, []);
  } finally { await context.close(); }
});
