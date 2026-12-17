// The ship control panel against a mocked relay: rendering a manifest, view-only access, sending commands and
// showing the controller's acknowledgements, confirmation, retries, keyboard steps, polling and disconnection,
// Go to points picked on the map and area surveys.
const assert = require("node:assert/strict");
const { createServer } = require("node:http");
const { readFile } = require("node:fs/promises");
const path = require("node:path");
const { createHash, randomUUID } = require("node:crypto");
const { after, before, beforeEach, test } = require("node:test");
const { chromium, expect } = require("playwright/test");

const resources = process.env.OBSERVATORY_MAP_RESOURCES ?? path.join(__dirname, "../../main/resources/observatory-map");
const dimension = "minecraft:overworld";
const shipId = "8ff26128-4042-4a65-af17-7ab6b69f7b7c";
const ship = { kind: "aeronautics", id: "sable:" + shipId, label: "Cloud Ferry", x: -12, y: 68.4, z: -4 };
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const intents = ["flight.vertical", "flight.altitude", "flight.heading", "flight.speed", "flight.hold", "flight.stop",
  "flight.goto", "flight.approach", "flight.land"];
const rgb = Buffer.alloc(16 * 16 * 3, 80).toString("base64");
const height = Buffer.alloc(16 * 16 * 2).toString("base64");
const tiles = [-1, 0].flatMap(x => [-1, 0].map(z => ({ x, z, rgb, height })));
let browser;
let server;
let origin;
let state;

function manifest() {
  return {
    label: "Bridge computer",
    flight: ["flight.vertical", "flight.altitude", "flight.heading", "flight.speed", "flight.hold", "flight.stop",
      "flight.goto", "flight.land"],
    controls: [
      { id: "generator", type: "toggle", label: "Generator", group: "Power", confirm: false, value: true },
      { id: "throttle", type: "range", label: "Throttle", group: "Power", confirm: false, min: 0, max: 16, step: .5,
        unit: "rpm", value: 8 },
      { id: "mode", type: "select", label: "Mode", group: "Power", confirm: false, value: "cruise",
        options: [{ value: "cruise", label: "Cruise" }, { value: "dock", label: "Dock" }] },
      { id: "cargo", type: "winch", label: "Cargo winch", group: "Winches", confirm: true, min: 0, max: 32,
        unit: "blocks", value: 4, motion: "stopped", description: "Lowers the cargo hook." },
      { id: "horn", type: "button", label: "Horn", confirm: false }
    ]
  };
}

function resetFixture() {
  const now = Date.now();
  state = { run: "run-1", controllerState: "connected", manifest: manifest(), publishedAt: now - 3000, commands: [],
    sequence: 0, posts: [], reads: [], failNextPost: 0, survey: null, surveyRequests: [] };
}

function send(res, status, value, req) {
  res.setHeader("X-Observatory-Run", state.run);
  const payload = value == null ? "" : JSON.stringify(value);
  if (req && status === 200) {
    const etag = '"' + createHash("sha256").update(payload).digest("hex") + '"';
    res.setHeader("ETag", etag);
    if (req.headers["if-none-match"] === etag) return res.writeHead(304).end();
  }
  res.writeHead(status, { "Content-Type": "application/json" }).end(payload);
}

function sendText(res, status, text) {
  res.setHeader("X-Observatory-Run", state.run);
  res.writeHead(status, { "Content-Type": "text/plain; charset=utf-8" }).end(text);
}

/** The relay's view of the craft, as `GET /controls` returns it. */
function controls(canCommand) {
  const connected = state.controllerState === "connected";
  const supported = connected ? state.manifest.flight : [];
  return {
    schemaVersion: 1, airshipId: shipId, dimension, state: state.controllerState,
    ...(state.controllerState === "none" ? {} : { controller: { id: "bridge", label: state.manifest.label,
      acquiredAt: state.publishedAt - 60000, publishedAt: state.publishedAt,
      expiresAt: connected ? state.publishedAt + 30000 : state.publishedAt + 1000, ttlSeconds: 30 } }),
    flight: supported,
    intents: intents.map(id => supported.includes(id) ? { id, actions: id === "flight.hold" || id === "flight.stop" ? ["press"] : ["set"], enabled: true }
      : { id, actions: ["set"], enabled: false, reason: connected ? "The controller does not support this flight intent."
        : "No controller holds this airship." }),
    controls: connected ? state.manifest.controls : [],
    ...(connected && state.manifest.status ? { status: state.manifest.status } : {}),
    readouts: connected ? state.manifest.readouts ?? [] : [],
    unavailable: connected ? state.manifest.unavailable ?? {} : {},
    pendingCount: state.commands.filter(command => command.status === "queued" || command.status === "accepted").length,
    history: state.commands.slice(-32), canCommand
  };
}

/** Acts as the controller: reports an outcome for the newest command on `control`. */
function acknowledge(control, status, message) {
  const command = state.commands.findLast(candidate => candidate.control === control);
  Object.assign(command, { status, message, fetchedAt: command.fetchedAt ?? Date.now(), acknowledgedAt: Date.now() });
}

async function serve(req, res) {
  const { pathname } = new URL(req.url, "http://localhost");
  if (!pathname.startsWith("/api/")) {
    const file = pathname === "/" ? "index.html" : path.basename(pathname);
    const contentType = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css" }[path.extname(file)];
    if (!contentType) return send(res, 404);
    res.writeHead(200, { "Content-Type": contentType }).end(await readFile(path.join(resources, file)));
    return;
  }
  const auth = req.headers.authorization;
  const management = auth === "Bearer fixture-manage";
  if (!management && auth !== "Bearer fixture-read") return send(res, 401);
  const base = { schemaVersion: 1, worldId: "demo-save", dimension };
  if (pathname === "/api/v1/map") {
    return send(res, 200, { schemaVersion: 1, sampledAt: Date.now(), dimensions: [{ id: dimension, center: { x: 0, z: 0 },
      tiles: new URL(req.url, origin).searchParams.get("part") === "terrain" ? tiles : [], markers: [ship] }] });
  }
  if (pathname === "/api/v1/airships") {
    return send(res, 200, { schemaVersion: 1, availability: "available", sampledAt: Date.now(), airships: [{ id: shipId, dimension,
      position: { x: ship.x, y: ship.y, z: ship.z }, linearVelocity: { x: 3, y: 0, z: 4 }, headingDegrees: 0 }] });
  }
  if (pathname === "/api/v1/markers") {
    return send(res, 200, { ...base, markers: [{ id: "north", source: "manual", label: "North Pier", category: "dock",
      dimension, x: 7, y: 65, z: -7 }] }, req);
  }
  if (pathname === "/api/v1/approaches") return send(res, 200, { ...base, approaches: [] }, req);
  if (pathname === "/api/v1/zones") {
    return send(res, 200, { ...base, zones: [{ id: "pad-a", name: "Pad A", category: "landing_pad", dimension, revision: 1,
      x: 0, y: 64, z: 0, radius: 4 }] }, req);
  }
  if (pathname === "/api/v1/obstructions") return send(res, 200, { ...base, obstructions: [] }, req);
  if (pathname === `/api/v1/airships/${shipId}/controls`) {
    state.reads.push({ at: Date.now(), management });
    return send(res, 200, controls(management), req);
  }
  const surveyRoute = pathname.match(new RegExp(`^/api/v1/airships/${shipId}/survey(?:/(pause|resume))?$`));
  if (surveyRoute) return serveSurvey(req, res, management, surveyRoute[1]);
  if (pathname === `/api/v1/airships/${shipId}/commands` && req.method === "POST") {
    if (!management) return sendText(res, 401, "Management access key required");
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const body = JSON.parse(Buffer.concat(chunks));
    state.posts.push(body);
    if (state.failNextPost > 0) {
      state.failNextPost--;
      res.setHeader("Retry-After", "1");
      return sendText(res, 503, "The control relay is tracking too many airships.");
    }
    const existing = state.commands.find(command => command.requestId === body.requestId);
    if (existing) return send(res, 200, { schemaVersion: 1, ...existing });
    if (state.controllerState !== "connected") return sendText(res, 409, "No controller holds this airship.");
    const issuedAt = Date.now();
    // A new set on the same control replaces its unfetched queued commands.
    if (body.action === "set") {
      for (const command of state.commands) {
        if (command.control === body.control && command.status === "queued" && !command.fetchedAt) command.status = "superseded";
      }
    }
    const command = { commandId: randomUUID(), airshipId: shipId, sequence: ++state.sequence, requestId: body.requestId,
      controller: "bridge", control: body.control, action: body.action, ...(body.value == null ? {} : { value: body.value }),
      status: "queued", issuedAt, expiresAt: issuedAt + 10000 };
    state.commands.push(command);
    return send(res, 200, { schemaVersion: 1, ...command });
  }
  return send(res, 404);
}

/** The server's area survey for the craft, as `/survey` serves it (docs/SHIP_CONTROL.md). */
async function serveSurvey(req, res, management, action) {
  const suggestion = { laneSpacing: 96, basis: "Terrain detail is captured 4 chunks around the nearest player.", altitude: ship.y };
  if (req.method === "GET") return send(res, 200, { schemaVersion: 1, ...(state.survey ? { survey: state.survey } : {}), suggestion });
  if (!management) return sendText(res, 401, "Management access key required");
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  const body = chunks.length ? JSON.parse(Buffer.concat(chunks)) : null;
  state.surveyRequests.push({ method: req.method, action: action ?? null, body });
  const now = Date.now();
  if (req.method === "PUT") {
    const { area, altitude } = body;
    state.survey = { airshipId: shipId, dimension, area, altitude, laneSpacing: body.laneSpacing ?? 96, state: "running",
      pass: 0, legIndex: 0, legs: [{ x: area.minX + .5, z: area.minZ + 8, kind: "lane" }, { x: area.maxX + .5, z: area.minZ + 8, kind: "lane" }],
      mappedChunks: 0, totalChunks: 12, startedAt: now, updatedAt: now };
  } else if (!state.survey) {
    return sendText(res, 404, "No survey for this airship.");
  } else if (action === "pause") {
    Object.assign(state.survey, { state: "paused", reason: "requested", message: "Paused.", updatedAt: now });
  } else if (action === "resume") {
    Object.assign(state.survey, { state: "running", reason: null, message: null, updatedAt: now });
  } else {
    Object.assign(state.survey, { state: "cancelled", reason: null, message: "Cancelled.", updatedAt: now, finishedAt: now });
  }
  return send(res, 200, { schemaVersion: 1, survey: state.survey });
}

before(async () => {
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

beforeEach(resetFixture);

async function openShip(management, options = { viewport: { width: 1280, height: 900 }, deviceScaleFactor: 1 }) {
  const page = await browser.newPage(options);
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  // The fixture leaves out map routes the panel doesn't use, such as materials and the atlas, which answer 404.
  page.on("console", message => {
    if (message.type() === "error" && !message.text().startsWith("Failed to load resource")) errors.push(message.text());
  });
  await page.goto(origin + "/#key=fixture-read" + (management ? "&manage=fixture-manage" : ""));
  const drawer = page.locator("#map-drawer");
  if (!await drawer.evaluate(element => element.open)) await page.locator("#map-drawer summary").click();
  await page.locator("#entities").getByRole("button", { name: /Cloud Ferry/ }).click();
  const panel = page.locator("#ship-controls");
  await expect(panel).toBeVisible();
  return { page, panel, errors };
}

test("renders the manifest as grouped controls with reported values and each intent it leaves out named", async () => {
  const { page, panel, errors } = await openShip(true);
  try {
    await expect(panel.locator(".ship-link")).toHaveText("Connected");
    await expect(panel.locator(".ship-meta")).toContainText("Bridge computer");
    await expect(panel.locator(".ship-meta")).toContainText("Heartbeat");
    await expect(panel.getByRole("button", { name: "All stop" })).toBeEnabled();
    await expect(panel.locator(".ship-group h4")).toHaveText(["Power", "Winches", "General"]);
    const generator = panel.getByRole("switch", { name: "Generator" });
    await expect(generator).toHaveAttribute("aria-checked", "true");
    await expect(generator).toBeEnabled();
    await expect(panel.locator('[data-control="generator"] .ship-reported')).toHaveText(/^Reported On · \d+ s ago$/);
    await expect(panel.locator('[data-control="cargo"] .ship-reported')).toContainText("4 of 32 blocks · Stopped");
    await expect(panel.locator('[data-control="cargo"] .ship-description')).toHaveText("Lowers the cargo hook.");
    await expect(panel.locator('[data-control="throttle"] .ship-reported')).toContainText("8 rpm");
    await expect(panel.locator('[data-control="mode"] select')).toHaveValue("cruise");
    await expect(panel.getByRole("button", { name: "Horn" })).toBeEnabled();
    // flight.approach is the one intent the manifest leaves out.
    await expect(panel.locator('[data-intent="flight.approach"]')).toBeHidden();
    await expect(panel.locator('[data-intent="flight.goto"]')).toBeVisible();
    await expect(panel.locator(".ship-flight > .ship-caption")).toHaveText("This controller doesn’t offer: approaches.");
    await expect(panel.locator('[data-intent="flight.goto"] select option')).toContainText(["Select waypoint", "North Pier"]);
    await expect(panel.locator('[data-intent="flight.land"] select option')).toContainText(["Select zone", "Pad A"]);
    // Altitude steps use flight.altitude from the telemetry altitude.
    await expect(panel.locator(".ship-steps")).toHaveAttribute("data-mode", "altitude");
    await expect(panel.locator(".ship-readout").first()).toContainText("Y 68.4 now");
    await expect(panel.locator(".ship-keys")).toBeVisible();
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test("a view-only link shows reported values with every control disabled", async () => {
  const { page, panel, errors } = await openShip(false);
  try {
    await expect(panel.locator(".ship-notice").first()).toHaveText("Open the management link to control this ship.");
    await expect(panel.locator('[data-control="cargo"] .ship-reported')).toContainText("4 of 32 blocks");
    const enabled = await panel.locator(".ship-body").evaluate(body =>
      [...body.querySelectorAll("button, input, select")].filter(element => !element.disabled).map(element => element.outerHTML));
    assert.deepEqual(enabled, []);
    await expect(panel.locator(".ship-keys")).toBeHidden();
    await page.locator("#map").focus();
    await page.keyboard.press("PageUp");
    await page.waitForTimeout(300);
    assert.equal(state.posts.length, 0);
    assert.ok(state.reads.length > 0 && state.reads.every(read => !read.management));
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test("a pad drives only while held, renews the hold and releases it; readouts and reasons show", async () => {
  state.manifest = { label: "Pilot", flight: ["flight.altitude", "flight.stop"], status: "Ready to fly.",
    readouts: [{ id: "fuel", label: "Fuel", value: 62, unit: "%", tone: "caution" }, { id: "helm", label: "Helm", value: "Free" }],
    controls: [{ id: "drive", type: "pad", label: "Drive", group: "Propulsion", confirm: false, holdMillis: 600, latch: true,
      directions: ["forward", "reverse", "left", "right", "forward-left", "forward-right"], value: "neutral" }] };
  const { page, panel, errors } = await openShip(true);
  try {
    await expect(panel.locator(".ship-status-line")).toHaveText("Ready to fly.");
    await expect(panel.locator(".ship-readout-item")).toHaveText(["Fuel62 %", "HelmFree"]);
    await expect(panel.locator('[data-readout="fuel"]')).toHaveAttribute("data-tone", "caution");
    // Only the two offered intents have rows.
    await expect(panel.locator('[data-intent="flight.heading"]')).toBeHidden();
    await expect(panel.locator('[data-intent="flight.altitude"]')).toBeVisible();
    await expect(panel.getByRole("button", { name: "Hold" })).toBeHidden();
    await expect(panel.locator(".ship-drive-keys")).toContainText("drive Drive while held");

    // Hold W: one hold command, repeated with the same requestId while the key stays down.
    await page.locator("#map").focus();
    await page.keyboard.down("w");
    await expect(panel.getByRole("button", { name: "Forward", exact: true })).toHaveAttribute("data-held", "true");
    await expect.poll(() => state.posts.filter(post => post.action === "hold").length, { timeout: 3000 }).toBeGreaterThan(2);
    const holds = state.posts.filter(post => post.action === "hold");
    assert.equal(new Set(holds.map(post => post.requestId)).size, 1);
    assert.equal(holds[0].value, "forward");
    // Adding A makes the diagonal: a new hold.
    await page.keyboard.down("a");
    await expect.poll(() => state.posts.at(-1).value).toBe("forward-left");
    await page.keyboard.up("a");
    await page.keyboard.up("w");
    await expect.poll(() => state.posts.at(-1).action).toBe("release");
    const count = state.posts.length;
    await page.waitForTimeout(700);
    assert.equal(state.posts.length, count, "nothing is renewed after the release");

    // The pointer holds too, and losing the window releases.
    const right = panel.getByRole("button", { name: "Right", exact: true });
    await right.dispatchEvent("pointerdown", { button: 0, pointerId: 1 });
    await expect.poll(() => state.posts.at(-1)).toMatchObject({ action: "hold", value: "right" });
    await page.evaluate(() => window.dispatchEvent(new Event("blur")));
    await expect.poll(() => state.posts.at(-1).action).toBe("release");

    // Cruise latches a direction with set, and Space stops it.
    await panel.getByRole("switch", { name: /Cruise/ }).click();
    await page.locator("#map").focus();
    await page.keyboard.press("s");
    await expect.poll(() => state.posts.at(-1)).toMatchObject({ action: "set", value: "reverse" });
    await page.keyboard.press("Space");
    await expect.poll(() => state.posts.at(-1)).toMatchObject({ action: "set", value: "neutral" });

    // When the controller reports the pad unavailable, its keys disable with the reason, but Neutral stays.
    state.manifest.unavailable = { drive: "The pilot has the helm." };
    await expect(panel.locator('[data-control="drive"] .ship-reason')).toHaveText("The pilot has the helm.");
    await expect(right).toBeDisabled();
    await expect(panel.getByRole("button", { name: "Neutral" })).toBeEnabled();
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test("a command shows sending, then the controller's acknowledgement from history", async () => {
  const { page, panel, errors } = await openShip(true);
  try {
    let release;
    const held = new Promise(resolve => { release = resolve; });
    await page.route("**/commands", async route => {
      await held;
      await route.continue();
    });
    await panel.getByRole("switch", { name: "Generator" }).click();
    // The optimistic state shows before the relay answers.
    await expect(panel.locator('[data-control="generator"] .ship-chip')).toHaveText("Sending…");
    release();
    await expect(panel.locator(".ship-history li").first()).toContainText("Generator → Off");
    await expect(panel.locator(".ship-history li .ship-chip").first()).toHaveText("Queued");
    assert.equal(state.posts.length, 1);
    const [post] = state.posts;
    assert.deepEqual({ ...post, requestId: undefined }, { control: "generator", action: "set", value: false, requestId: undefined });
    assert.match(post.requestId, uuid);

    acknowledge("generator", "completed", "Generator off");
    await expect(panel.locator(".ship-history li .ship-chip").first()).toHaveText("Completed");
    await expect(panel.locator(".ship-history li").first()).toContainText("Generator off");
    await expect(panel.locator('[aria-live="polite"]')).toHaveText(/Generator → Off: completed\. Generator off/);
    // The reported value is still the controller's last report until it publishes again.
    await expect(panel.getByRole("switch", { name: "Generator" })).toHaveAttribute("aria-checked", "true");
    state.manifest.controls[0].value = false;
    state.publishedAt = Date.now();
    await expect(panel.getByRole("switch", { name: "Generator" })).toHaveAttribute("aria-checked", "false");

    // Altitude steps count from the latest target that still applies, then from the keyboard.
    await panel.getByRole("button", { name: "Climb 5 blocks" }).click();
    await expect.poll(() => state.posts.at(-1)?.value).toBe(73);
    await panel.getByRole("button", { name: "Climb 5 blocks" }).click();
    await expect.poll(() => state.posts.at(-1)?.value).toBe(78);
    await page.locator("#map").focus();
    await page.keyboard.press("PageDown");
    await expect.poll(() => state.posts.at(-1)?.value).toBe(73);
    assert.equal(state.posts.at(-1).control, "flight.altitude");
    const sent = state.posts.length;
    await panel.locator('[data-intent="flight.altitude"] input').focus();
    await page.keyboard.press("PageUp");
    await page.waitForTimeout(300);
    assert.equal(state.posts.length, sent, "PageUp in a field edits the field, not the ship");

    // All stop needs no confirmation.
    await panel.getByRole("button", { name: "All stop" }).click();
    await expect.poll(() => state.posts.at(-1)).toMatchObject({ control: "flight.stop", action: "press", value: null });
    acknowledge("flight.stop", "rejected", "Engines are offline");
    await expect(panel.locator('[data-intent="flight.stop"] .ship-last').first()).toContainText("Rejected");
    await expect(panel.locator(".ship-history li").first()).toContainText("Engines are offline");
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test("a confirmed control asks first, and a request Observatory didn't receive is retried with its requestId", async () => {
  const { page, panel, errors } = await openShip(true);
  try {
    const cargo = panel.locator('[data-control="cargo"]');
    await cargo.getByRole("button", { name: "Retract" }).click();
    await expect(cargo.locator(".ship-confirm")).toContainText("Retract Cargo winch?");
    await expect(cargo.locator(".ship-confirm").getByRole("button", { name: "Cancel" })).toBeFocused();
    await page.keyboard.press("Escape");
    await expect(cargo.locator(".ship-confirm")).toBeHidden();
    assert.equal(state.posts.length, 0);

    state.failNextPost = 1;
    await cargo.getByRole("button", { name: "Retract" }).click();
    await cargo.locator(".ship-confirm").getByRole("button", { name: "Retract" }).click();
    await expect(panel.locator(".ship-history li .ship-chip").first()).toHaveText("Not sent");
    await expect(panel.locator(".ship-history li").first()).toContainText("tracking too many airships");
    await panel.getByRole("button", { name: "Retry" }).click();
    await expect(panel.locator(".ship-history li .ship-chip").first()).toHaveText("Queued");
    assert.equal(state.posts.length, 2);
    assert.equal(state.posts[1].requestId, state.posts[0].requestId);
    assert.deepEqual({ control: state.posts[1].control, action: state.posts[1].action }, { control: "cargo", action: "retract" });

    // A range sends one value on Apply, aligned to its step.
    const throttle = panel.locator('[data-control="throttle"]');
    await throttle.locator('input[type="number"]').fill("9.4");
    await throttle.getByRole("button", { name: "Apply" }).click();
    await expect.poll(() => state.posts.at(-1)).toMatchObject({ control: "throttle", action: "set", value: 9.5 });
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test("a disconnected craft explains that no controller is connected", async () => {
  state.controllerState = "disconnected";
  state.publishedAt = Date.now() - 90000;
  const { page, panel, errors } = await openShip(true);
  try {
    await expect(panel.locator(".ship-link")).toHaveText("Disconnected");
    await expect(panel.locator(".ship-notice").first()).toContainText("No controller is connected to this airship");
    await expect(panel.locator(".ship-notice").first()).toContainText("docs/SHIP_CONTROL.md");
    await expect(panel.locator(".ship-meta")).toContainText("Bridge computer stopped reporting");
    await expect(panel.locator(".ship-body")).toBeHidden();
    await expect(panel.getByRole("button", { name: "All stop" })).toBeHidden();

    // A controller that connects again restores the controls without reselecting the craft.
    state.controllerState = "connected";
    state.publishedAt = Date.now();
    await expect(panel.locator(".ship-link")).toHaveText("Connected");
    await expect(panel.getByRole("button", { name: "All stop" })).toBeEnabled();
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test("the panel polls only while it is visible", async () => {
  const { page, panel } = await openShip(true);
  try {
    await expect(panel.locator(".ship-link")).toHaveText("Connected");
    await page.locator("#map-drawer summary").click();
    await expect(panel).toBeHidden();
    await page.waitForTimeout(300);
    const closed = state.reads.length;
    await page.waitForTimeout(4500);
    assert.equal(state.reads.length, closed, "no controls reads while the drawer is closed");
    await page.locator("#map-drawer summary").click();
    await expect.poll(() => state.reads.length).toBeGreaterThan(closed);
  } finally {
    await page.close();
  }
});

test("a Go to point picked on the map is sent at the cruise height", async () => {
  const { page, panel, errors } = await openShip(true);
  try {
    const row = panel.locator('[data-intent="flight.goto"]');
    await expect(row.getByLabel("Go to point, cruise height Y")).toHaveValue("68");
    await row.getByRole("button", { name: "Pick on map" }).click();
    await expect(page.locator("#map-pick")).toContainText("Click the map to set the Go to point");
    await expect(row.getByRole("button", { name: "Pick on map" })).toHaveAttribute("aria-pressed", "true");
    // Escape cancels without filling anything.
    await page.keyboard.press("Escape");
    await expect(page.locator("#map-pick")).toBeHidden();
    await expect(row.getByLabel("Go to point, X")).toHaveValue("");

    await row.getByRole("button", { name: "Pick on map" }).click();
    await page.locator("#map").click({ position: { x: 300, y: 250 } });
    await expect(page.locator("#map-pick")).toBeHidden();
    const x = Number(await row.getByLabel("Go to point, X").inputValue());
    const z = Number(await row.getByLabel("Go to point, Z").inputValue());
    assert.ok(Number.isInteger(x) && Number.isInteger(z));
    await expect(row.getByRole("button", { name: "Go" }).last()).toBeFocused();
    await row.getByLabel("Go to point, cruise height Y").fill("120");
    await row.getByRole("button", { name: "Go" }).last().click();
    await expect.poll(() => state.posts.at(-1)).toMatchObject({ control: "flight.goto", action: "set", value: { x, y: 120, z } });
    await expect(panel.locator(".ship-history li").first()).toContainText(`Go to ${x}, 120, ${z}`);
    // The pick selected nothing on the map.
    await expect(panel).toBeVisible();
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test("an area drawn on the map starts a survey that can be paused, resumed and cancelled", async () => {
  const { page, panel, errors } = await openShip(true);
  try {
    const section = panel.getByRole("region", { name: "Explore area" });
    await expect(section).toBeVisible();
    await expect(section.getByRole("button", { name: "Start" })).toBeDisabled();
    await expect(section.getByLabel("Cruise height, Y")).toHaveValue("68");
    await expect(section.getByLabel("Lane spacing, blocks")).toHaveAttribute("placeholder", "96");

    await section.getByRole("button", { name: "Draw on map" }).click();
    await expect(page.locator("#map-pick")).toContainText("first corner");
    await page.locator("#map").click({ position: { x: 450, y: 250 } });
    await expect(page.locator("#map-pick")).toContainText("opposite corner");
    await page.mouse.move(650, 450);
    await page.locator("#map").click({ position: { x: 850, y: 700 } });
    await expect(page.locator("#map-pick")).toBeHidden();
    const areaText = await section.locator(".survey-area").textContent();
    const match = areaText.match(/^X (-?\d+) to (-?\d+), Z (-?\d+) to (-?\d+)/);
    assert.ok(match, areaText);
    const [minX, maxX, minZ, maxZ] = match.slice(1).map(Number);
    await expect(section.getByRole("button", { name: "Start" })).toBeEnabled();
    await section.getByLabel("Cruise height, Y").fill("140");
    await section.getByRole("button", { name: "Start" }).click();
    await expect(section.getByRole("status")).toContainText("Running");
    await expect(section.getByRole("status")).toContainText("0 of 12 chunks mapped · leg 1 of 2, lanes");
    assert.deepEqual(state.surveyRequests.at(-1), { method: "PUT", action: null,
      body: { area: { minX, minZ, maxX, maxZ }, altitude: 140 } });
    await expect(section.getByRole("button", { name: "Replace survey" })).toBeDisabled();

    await section.getByRole("button", { name: "Pause" }).click();
    await expect(section.getByRole("status")).toContainText("Paused");
    await section.getByRole("button", { name: "Resume" }).click();
    await expect(section.getByRole("status")).toContainText("Running");
    // The server moves on; the panel follows by polling.
    Object.assign(state.survey, { legIndex: 1, mappedChunks: 6 });
    await expect(section.getByRole("status")).toContainText("6 of 12 chunks mapped · leg 2 of 2", { timeout: 6000 });
    await section.getByRole("button", { name: "Cancel" }).click();
    await expect(section.getByRole("status")).toContainText("Cancelled");
    assert.deepEqual(state.surveyRequests.map(request => request.action ?? request.method),
      ["PUT", "pause", "resume", "DELETE"]);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});

test("a view-only link shows the survey but cannot change it", async () => {
  const now = Date.now();
  state.survey = { airshipId: shipId, dimension, area: { minX: 0, minZ: 0, maxX: 191, maxZ: 63 }, altitude: 120, laneSpacing: 96,
    state: "paused", reason: "no_player", message: "No player is near the airship, so no terrain loads around it.", pass: 0,
    legIndex: 0, legs: [{ x: .5, z: 32, kind: "lane" }, { x: 191.5, z: 32, kind: "lane" }], mappedChunks: 3, totalChunks: 48,
    startedAt: now, updatedAt: now };
  const { page, panel, errors } = await openShip(false);
  try {
    const section = panel.getByRole("region", { name: "Explore area" });
    await expect(section.getByRole("status")).toContainText("No player is near the airship");
    await expect(section.getByRole("status")).toContainText("It resumes by itself. · 3 of 48 chunks mapped");
    await expect(section.getByRole("button", { name: "Resume" })).toBeDisabled();
    await expect(section.getByRole("button", { name: "Cancel" })).toBeDisabled();
    await expect(section.getByRole("button", { name: "Replace survey" })).toBeDisabled();
    await expect(section.locator(".ship-reason")).toHaveText("Open the management link to explore an area.");
    assert.equal(state.surveyRequests.length, 0);
    assert.deepEqual(errors, []);
  } finally {
    await page.close();
  }
});
