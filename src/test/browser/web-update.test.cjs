const assert = require("node:assert/strict");
const { readFile } = require("node:fs/promises");
const { createServer } = require("node:http");
const path = require("node:path");
const { test } = require("node:test");
const { chromium, expect } = require("playwright/test");

const resources = path.resolve(__dirname, "../../main/resources/observatory-map");
const dimension = "minecraft:overworld";
const run = "unchanged-server-run";
const bundled = "aaaaaa0000000000000000000000000000000000";
const next = "bbbbbb0000000000000000000000000000000000";
const ship = { id: "sable:2c01cca9-cd96-4189-b55e-fb0100ff222c", kind: "aeronautics",
  label: "Test airship", x: 140, y: 82, z: -20, yaw: 0 };
const heights = Buffer.alloc(512);
for (let index = 0; index < 256; index++) heights.writeInt16LE(64, 2 * index);
const tile = { x: 8, z: -2, rgb: Buffer.alloc(768, 125).toString("base64"), height: heights.toString("base64") };

test("applying a staged web update refreshes the same live map and restores following", async () => {
  let active = bundled;
  let writes = 0;
  const served = [];
  const server = createServer(async (request, response) => {
    try {
      const { pathname, searchParams } = new URL(request.url, "http://localhost");
      const send = data => {
        response.setHeader("Content-Type", "application/json");
        response.end(JSON.stringify(data));
      };
      response.setHeader("X-Observatory-Run", run);
      if (pathname === "/api/v1/web-update") {
        if (request.method === "POST") {
          assert.equal(request.headers.authorization, "Bearer fixture-admin");
          assert.equal(request.headers["content-length"], "0");
          writes++;
          active = searchParams.get("action") === "rollback" ? bundled : next;
        } else assert.equal(request.headers.authorization, "Bearer fixture-read");
        send({ version: active === bundled ? "0.1.0-alpha.36" : "0.1.0-alpha.37", bundleId: active,
          staged: active === bundled, source: active === bundled ? "bundled" : "installed", rollbackAvailable: active === next });
      } else if (pathname === "/api/v1/map") {
        const part = searchParams.get("part");
        send({ schemaVersion: 1, sampledAt: Date.now(), integrations: {}, dimensions: [{
          id: dimension, center: ship, markers: part === "markers" ? [ship] : [],
          tiles: part === "terrain" ? [tile] : [], airshipModels: []
        }] });
      } else if (pathname === "/api/v1/markers" || pathname === "/api/v1/approaches") {
        send({ schemaVersion: 1, dimension, markers: [], approaches: [] });
      } else if (pathname === "/") {
        const html = await readFile(path.join(resources, "index.html"), "utf8");
        response.setHeader("Content-Type", "text/html");
        response.end(html.replace("<head>", '<head><meta name="observatory-web-bundle" content="' + active + '">')
          .replace('href="/app.css"', 'href="/map-assets/' + active + '/app.css"')
          .replace('src="/app.js"', 'src="/map-assets/' + active + '/app.js"'));
      } else {
        const file = pathname.match(/^\/map-assets\/([a-f0-9]{40})\/([a-z-]+\.(?:js|css))$/);
        if (!file) { response.writeHead(404).end(); return; }
        served.push([file[1], file[2]]);
        response.setHeader("Content-Type", file[2].endsWith(".js") ? "text/javascript" : "text/css");
        response.end(await readFile(path.join(resources, file[2])));
      }
    } catch (error) {
      response.writeHead(500).end(String(error));
    }
  });
  await new Promise(resolve => server.listen(0, "127.0.0.1", resolve));
  const origin = "http://127.0.0.1:" + server.address().port;
  const browser = await chromium.launch({ executablePath: process.env.OBSERVATORY_CHROMIUM,
    args: ["--no-sandbox", "--use-gl=angle", "--use-angle=swiftshader", "--enable-unsafe-swiftshader"] });
  try {
    const page = await browser.newPage({ viewport: { width: 1100, height: 760 } });
    const errors = [];
    page.on("pageerror", error => errors.push(String(error)));
    await page.goto(origin + "/#key=fixture-read&manage=fixture-admin");
    await expect(page.locator("#connection")).toHaveText("Live");
    await page.locator("#view-2d").click();
    await page.locator("#entities").getByRole("button", { name: /Test airship/ }).click();
    await page.getByRole("button", { name: "Follow", exact: true }).click();
    const initialScale = await page.locator("#scale").getAttribute("style");
    await page.emulateMedia({ reducedMotion: "reduce" });
    await page.getByRole("button", { name: "Zoom in" }).click();
    await expect(page.locator("#scale")).not.toHaveAttribute("style", initialScale);
    await page.locator("#map").press("ArrowRight");
    await page.locator("#map-settings summary").click();
    const before = await page.locator("#coords").textContent();
    const scale = await page.locator("#scale").getAttribute("style");
    const apply = page.getByRole("button", { name: "Apply update", exact: true });
    await expect(apply).toBeVisible();

    const reloaded = page.waitForEvent("load");
    await apply.click({ noWaitAfter: true });
    await reloaded;
    await expect(page.locator("#connection")).toHaveText("Live");
    await expect(page.locator("#viewport")).toHaveAttribute("data-mode", "2d");
    await expect(page.locator("#coords")).toHaveText(before);
    await expect(page.locator("#scale")).toHaveAttribute("style", scale);
    await expect(page.getByRole("button", { name: "Stop follow", exact: true })).toBeVisible();
    assert.equal(new URL(page.url()).origin, origin);
    assert.equal(writes, 1);
    assert.ok(served.some(([bundle, asset]) => bundle === next && asset === "web-update.js"));

    const viewer = await browser.newPage();
    await viewer.goto(origin + "/#key=fixture-read");
    await expect(viewer.locator("#connection")).toHaveText("Live");
    await viewer.locator("#map-settings summary").click();
    await expect(viewer.locator("#map-update-version")).toHaveText("0.1.0-alpha.37");
    await expect(viewer.getByRole("button", { name: "Roll back", exact: true })).toBeHidden();
    await viewer.close();

    await page.locator("#map-settings summary").click();
    const rolledBack = page.waitForEvent("load");
    await page.getByRole("button", { name: "Roll back", exact: true }).click({ noWaitAfter: true });
    await rolledBack;
    await expect(page.locator("#connection")).toHaveText("Live");
    await expect(page.locator("#coords")).toHaveText(before);
    await expect(page.locator("#scale")).toHaveAttribute("style", scale);
    assert.equal(writes, 2);
    assert.deepEqual(errors, []);
  } finally {
    await browser.close();
    await new Promise(resolve => server.close(resolve));
  }
});
