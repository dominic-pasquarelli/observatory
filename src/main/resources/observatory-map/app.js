/**
 * The browser world map. This module composes the others: it owns the shared view state and the
 * world data received from the server, wires the polling feeds (feed.js) to the decoders
 * (protocol.js), plans which terrain pages to request, and draws each frame with the terrain
 * renderers, the camera (camera.js), the overlay (overlay.js) and the panels (panels.js).
 */
import { ReliefRenderer } from "/relief.js";
import { TopAirshipRenderer } from "/airship-top.js";
import { OverheadTerrainRenderer } from "/overhead.js";
import { createFeed, createSession } from "/feed.js";
import {
  ZoomMotion, bindCameraInput, defaultTilt, explorePose, fitCamera, followMarker, followedShipPoint, maximumTilt,
  minimumTilt, northAngle, overheadTilt, pageProjection, radiansPerDegree, restoreFollowPoint, scaleBar, screenPoint,
  tiltPresets, translateCamera, viewportPages, worldPoint
} from "/camera.js";
import { Overlay } from "/overlay.js";
import {
  AirshipRenameEditor, EntityList, bindSettings, closeDrawer, coordinates, diagnosticsMessage, formatNumber,
  readSettings, readViewFragment, readViewMode, restoreLayers, saveLayers, setMessage, setStatus, setText,
  showCameraAngle, showDimensions, showFollowing, showIntegration, showSelection, showSettings, showViewMode,
  terrainQuality, updateRates, viewFragment, writeSettings, writeViewMode
} from "/panels.js";
import {
  archiveGrid, archivePageSize, detailPage, detailPageSide, detailRadius, indexedPages, maximumChunkCoordinate,
  maximumDetailTiles, missingHeight, readArchive, readAtlasIndex, readAtlasPage, readDiagnostics,
  readDimension, readMaterialTable, readTelemetry, readTiles, readTrajectory, sameList, serverAge, terrainMetadata, uuid,
  validDetailIndex, validDetailPage, validMapFrame
} from "/protocol.js";

const elements = Object.fromEntries([
  "map", "viewport", "connection", "updated", "dimension", "fit", "zoom-out", "zoom-in",
  "empty", "empty-title", "empty-detail", "coords", "scale", "coverage", "players", "airships",
  "integration", "entities", "count", "entity-empty", "selection", "selected-name",
  "selected-position", "selected-age", "selected-model", "follow", "relief", "view-explore", "view-2d", "view-3d",
  "rotate",
  "rotate-left", "rotate-right", "camera-angle", "automatic-camera-angle", "custom-camera-angle", "map-help", "trajectory-key", "material-key",
  "archive-key", "loading", "map-drawer", "mob-paths", "structures", "diagnostics-status", "selected-diagnostic",
  "rename-airship", "airship-rename", "airship-name", "save-airship-name", "reset-airship-name",
  "cancel-airship-rename", "rename-airship-status", "map-settings", "quality-preset", "terrain-quality",
  "render-resolution", "live-updates"
].map(id => [id, document.getElementById(id)]));
const canvas = elements.map;
const context = canvas.getContext("2d");
const overheadTerrain = new OverheadTerrainRenderer();
const overheadShips = new TopAirshipRenderer();
const overheadTextureScale = 3;
const keyStorage = "observatory.map.key";
const manageKeyStorage = "observatory.map.manage";
const pollInterval = 2500;
const materialInterval = 6000;
const atlasInterval = 12000;
const detailInterval = 20000;
const detailIndexInterval = 6000;
const maximumMaterialPages = 8;
const maximumDetailPages = 28;
const maximumRecentTiles = 256;
const maximumDetailIndexBytes = 1024 * 1024;
const maximumDetailBytes = 8 * 1024 * 1024;
const diagnosticsInterval = 1500;
const diagnosticsMaxAge = 14000;
const diagnosticsCell = 32;
const diagnosticsMinScale = .5;
const maximumArchiveBytes = 2 * 1024 * 1024;
const archivePagePixels = 96;
const maximumArchivePages = 16;
const maximumSnapshotGap = 12000;
const maximumSampleAge = 12000;
// Live sampling reaches a player within seconds, so a longer wait without terrain means none is coming.
const noSurfaceDelay = 20000;
const ceilingDimensions = new Set(["minecraft:the_nether"]);
const occupiedSince = new Map();
const maximumLiveDelay = 2250;
const compassNeedle = document.querySelector(".compass i");
const clock = new Intl.DateTimeFormat(undefined, { timeStyle: "medium" });
const reducedMotion = matchMedia("(prefers-reduced-motion: reduce)");
let settings = readSettings();

const state = {
  dimensions: new Map(), dimension: null, selected: null, selectedStructure: null, following: false, followOffset: null,
  camera: { x: 0, y: 0, z: 0, scale: 4, azimuth: Math.PI * .25, tilt: defaultTilt },
  view: { width: 0, height: 0, pixelRatio: 1 },
  pointer: null, hovered: null, frame: 0, sceneDirty: true, overlayDirty: true, animating: null, firstFit: true,
  cameraRestored: false,
  mapSampledAt: null, sampleAdvancedAt: 0, stale: false, mode: "2d", preferredMode: readViewMode(),
  overviewScale: 0, exploreMix: 0,
  zoomFocus: null, drawnMarkers: new Map(), drawnStructures: new Map()
};
const manualView = { azimuth: Math.PI / 4, tilt: defaultTilt };
// The camera last used in each dimension, so switching back returns to the same place.
const cameras = new Map();
const layerInputs = { players: elements.players, airships: elements.airships, mobs: elements["mob-paths"],
  structures: elements.structures };
restoreLayers(layerInputs);
// A view in the address fragment (from a reload or a shared link) wins over the saved view mode.
const linkedView = readViewFragment(location.hash);
let startDimension = linkedView?.dimension ?? null;
if (linkedView) {
  if (linkedView.mode) state.preferredMode = linkedView.mode;
  cameras.set(linkedView.dimension, linkedView);
}
let viewUrlTimer = null;
const overlay = new Overlay(context, state, { visible: isVisible, hulls: overheadShips });
const zoom = new ZoomMotion(state, {
  heightAt: (x, z) => terrainHeightAt(x, z),
  relayout: () => updateViewMode(currentDimension(), true),
  reducedMotion: () => reducedMotion.matches
});
let viewPresentation = "";
let appliedPreference = null;
const live = { current: null, previous: null, trail: null, requestedTrail: null, available: true };
const terrainFeed = { part: "terrain", etag: null };
const modelFeed = { part: "models", etag: null };
const materialFeed = { table: null, source: null, query: "", etag: null, etagQuery: null, available: true };
const atlasFeed = { dimensions: new Map(), etag: null, source: null,
  available: true, paged: true, dimension: null, index: null, loaded: false, initialView: null };
const atlasPages = { scopes: [], pages: new Map(), visible: null, revision: 0, loading: null };
const detailIndex = { sample: null, dimension: null, available: true };
const detailFeed = { scopes: [], pages: new Map(), recent: new Map(), visible: null,
  coverage: null, revision: 0, loading: null, handoff: null,
  available: true, surfaceAvailable: true, tier: "overview", tierDimension: null };
const diagnostics = { scope: null, sample: null, visible: null, unavailable: false, delayed: false };
let relief = null;
let reliefUnavailable = false;
let reliefLost = false;
let tileView = null;
let overheadTextureActive = false;
let reliefBuilding = false;
let overheadBuilding = false;
let terrainPlan = null;
let splitMap = true;
let mapEtag = null;

const access = readAccessKeys();
const key = access.key;
let worldReady = false;
const session = createSession({ key, onDenied: loseAccess });
const entityList = new EntityList(elements, id => selectMarker(id, true));
const rename = new AirshipRenameEditor(elements, {
  key: access.manage, ready: () => worldReady, selectedShip, selectedCraft, onKeyLost: clearManageKey,
  onChange: () => {
    updateEntities(currentDimension());
    invalidateOverlay();
  }
});
const rateOf = part => () => updateRates[settings.updates][part];
// Live positions go first; bulk terrain, overview and texture requests yield to them on the
// server's two workers and in the browser's connection queue.
const feeds = {
  markers: createFeed(session, { name: "markers", cycle: pollMarkers, interval: rateOf("markers"), priority: "high",
    backoff: 2, wanted: () => !!key, failed: () => waitForWorld(false) }),
  terrain: createFeed(session, { name: "terrain", cycle: request => pollMapLayer(request, terrainFeed),
    interval: rateOf("terrain"), checkRun: true, wanted: () => splitMap && worldReady }),
  models: createFeed(session, { name: "models", cycle: request => pollMapLayer(request, modelFeed),
    interval: rateOf("models"), checkRun: true,
    wanted: () => splitMap && worldReady && elements.airships.checked && hasAirshipMarkers() }),
  telemetry: createFeed(session, { name: "telemetry", cycle: pollTelemetry, interval: rateOf("telemetry"),
    timeout: 2000, priority: "high", wanted: wantsTelemetry }),
  diagnostics: createFeed(session, { name: "diagnostics", cycle: pollDiagnostics, interval: diagnosticsInterval,
    timeout: 5000, backoff: 4, wanted: () => !!diagnostics.scope, failed: () => { diagnostics.delayed = true; } }),
  materials: createFeed(session, { name: "materials", cycle: pollMaterials, interval: materialInterval,
    timeout: 5000, priority: "low", checkRun: true, backoff: 4, wanted: wantsMaterials }),
  atlas: createFeed(session, { name: "atlas", cycle: pollAtlas, interval: atlasInterval, priority: "low",
    checkRun: true, backoff: 4, wanted: wantsAtlas }),
  atlasPages: createFeed(session, { name: "atlasPages", cycle: pollAtlasPage, interval: pollInterval,
    timeout: 5000, priority: "low", checkRun: true, backoff: 8, wanted: () => wantsAtlas() && atlasFeed.paged }),
  detailIndex: createFeed(session, { name: "detailIndex", cycle: pollDetailIndex, interval: detailIndexInterval,
    timeout: 5000, priority: "low", checkRun: true, backoff: 4,
    wanted: () => !!detailIndex.dimension && detailIndex.available }),
  details: createFeed(session, { name: "details", cycle: pollDetails, interval: pollInterval, priority: "low",
    checkRun: true, backoff: 8, wanted: () => detailFeed.available })
};

function applySettings(next) {
  const changedRates = settings.updates !== next.updates;
  settings = next;
  writeSettings(next);
  showSettings(elements, settings);
  if (changedRates) {
    for (const feed of [feeds.markers, feeds.terrain, feeds.models, feeds.telemetry]) feed.clearTimer();
    feeds.markers.sync();
    syncMapLayers();
    syncTelemetry();
  }
  invalidateMap();
}

function readAccessKeys() {
  const fragment = new URLSearchParams(location.hash.slice(1));
  if (fragment.has("key") || fragment.has("manage")) {
    // Remove the keys from the address bar but keep any view parameters.
    const rest = new URLSearchParams(fragment);
    rest.delete("key");
    rest.delete("manage");
    history.replaceState(null, "", location.pathname + location.search + (rest.size ? "#" + rest : ""));
  }
  if (fragment.has("key")) {
    const key = fragment.get("key").trim();
    const manage = key ? fragment.get("manage")?.trim() ?? "" : "";
    try {
      if (key) sessionStorage.setItem(keyStorage, key);
      else sessionStorage.removeItem(keyStorage);
      if (manage) sessionStorage.setItem(manageKeyStorage, manage);
      else sessionStorage.removeItem(manageKeyStorage);
    } catch {
      // The supplied keys still work if storage is disabled.
    }
    return { key, manage };
  }
  try {
    return { key: sessionStorage.getItem(keyStorage) ?? "", manage: sessionStorage.getItem(manageKeyStorage) ?? "" };
  } catch {
    return { key: "", manage: "" };
  }
}

function currentDimension() {
  return state.dimensions.get(state.dimension);
}

function currentArchive() {
  if (!atlasFeed.paged) return atlasFeed.dimensions.get(state.dimension);
  const index = atlasFeed.index;
  if (!index?.count || index.dimension !== state.dimension) return null;
  return atlasPages.visible?.index === index ? atlasPages.visible : index;
}

function currentDetail() {
  const sample = detailFeed.visible;
  return sample?.dimension === state.dimension && detailEnabled() ? sample : null;
}

function terrainTiles(dimension, detail) {
  const live = dimension.tiles, saved = detail?.tiles;
  if (!saved?.size) {
    tileView = null;
    return live;
  }
  if (tileView?.live === live && tileView.saved === saved) return tileView.tiles;
  const tiles = new Map(saved);
  for (const [id, tile] of live) tiles.set(id, tile);
  tileView = { live, saved, tiles };
  return tiles;
}

function isVisible(marker) {
  if (marker.kind === "mob") return elements["mob-paths"].checked && state.camera.scale >= diagnosticsMinScale;
  return marker.kind === "player" ? elements.players.checked : elements.airships.checked;
}

function markerById(id) {
  return currentDimension()?.markers.get(id) ?? currentDiagnostics()?.mobs.get(id);
}

function currentMarker() {
  const marker = markerById(state.selected);
  return marker && isVisible(marker) ? displayMarker(marker) : null;
}

function updateDimensions() {
  showDimensions(elements, [...state.dimensions.keys()], state.dimension);
}

function keepRecentTiles(dimensionId, previous, tiles) {
  if (previous === tiles) return;
  for (const [id, tile] of previous ?? []) {
    if (tiles.has(id)) continue;
    const key = dimensionId + "\0" + id;
    detailFeed.recent.delete(key);
    detailFeed.recent.set(key, { dimension: dimensionId, id, tile });
  }
  while (detailFeed.recent.size > maximumRecentTiles) detailFeed.recent.delete(detailFeed.recent.keys().next().value);
}

/**
 * Records the latest marker sample time. `age` is how old the sample already was when the server
 * answered. Staleness is then measured on the local clock from the moment the sample time last
 * advanced, so a skewed browser clock cannot make the map look live or delayed.
 */
function updateSampleTime(timestamp, age = 0) {
  if (!Number.isFinite(timestamp)) return;
  const sampledAt = new Date(timestamp);
  if (!Number.isFinite(sampledAt.getTime())) return;
  if (timestamp !== state.mapSampledAt) state.sampleAdvancedAt = performance.now() - age;
  state.mapSampledAt = timestamp;
  elements.updated.dateTime = sampledAt.toISOString();
  elements.updated.title = sampledAt.toLocaleString();
  elements.updated.hidden = false;
  setText(elements.updated, "Updated " + clock.format(sampledAt));
  const stale = sampleAge() > maximumSampleAge;
  setStatus(elements, stale ? "offline" : "live", stale ? "Sample delayed" : "Live");
  refreshStaleness();
  if (currentDimension()) updateCoverage(currentDimension());
}

/** Milliseconds since the marker sample time last advanced. */
function sampleAge() {
  return state.mapSampledAt === null ? 0 : performance.now() - state.sampleAdvancedAt;
}

/** Whether the player and craft markers no longer show live positions. */
function markersStale() {
  return !worldReady || sampleAge() > maximumSampleAge;
}

function diagnosticsAge(sample) {
  return performance.now() - sample.advancedAt;
}

function diagnosticsStale(sample) {
  return !worldReady || diagnosticsAge(sample) > diagnosticsMaxAge;
}

/** How long ago a displayed marker was last observed, or null while it is live. */
function markerAge(marker) {
  if (marker.kind === "mob") {
    const sample = currentDiagnostics();
    return sample && diagnosticsStale(sample) ? diagnosticsAge(sample) : null;
  }
  if (marker.live) return null;
  return markersStale() ? sampleAge() : null;
}

/** Dims markers and list rows when the sample stops advancing, and keeps "last seen" current. */
function refreshStaleness() {
  const stale = markersStale();
  const changed = stale !== state.stale;
  state.stale = stale;
  if (changed || stale) updateEntities(currentDimension());
  if (changed) invalidateOverlay();
}

function receiveSnapshot(data, run, part = "all", sampledAt = data?.sampledAt, age = 0) {
  if (!validMapFrame(data)) throw new Error("Unsupported map response");
  if (state.mapSampledAt !== null && (!worldReady || run && session.run && run !== session.run)) {
    resetWorldFeeds();
  }
  worldReady = true;
  session.run = run;
  const next = new Map();
  for (const entry of data.dimensions) {
    if (typeof entry?.id !== "string" || !Array.isArray(entry.tiles) || !Array.isArray(entry.markers)) continue;
    const previous = state.dimensions.get(entry.id);
    const dimension = readDimension(entry, previous, part);
    keepRecentTiles(entry.id, previous?.tiles, dimension.tiles);
    next.set(entry.id, dimension);
  }
  if (next.size !== state.dimensions.size || [...next.keys()].some(id => !state.dimensions.has(id))) {
    terrainFeed.etag = modelFeed.etag = null;
  }
  const shownMarkers = state.dimensions.get(state.dimension)?.markers;
  state.dimensions = next;
  for (const [id, dimension] of next) {
    if (![...dimension.markers.values()].some(marker => marker.kind === "player")) occupiedSince.delete(id);
    else if (!occupiedSince.has(id)) occupiedSince.set(id, performance.now());
  }
  updateSampleTime(sampledAt, age);
  const preferred = [startDimension, "minecraft:overworld"].find(id => id && next.has(id)) ?? next.keys().next().value;
  startDimension = null;
  if (!next.has(state.dimension)) {
    selectDimension(preferred ?? null);
  } else {
    // Player markers only need the overlay; craft markers place 3D hulls and shadows.
    updatePanels(part !== "markers" || craftMarkersChanged(shownMarkers, currentDimension().markers));
    if (state.firstFit && (currentDimension().tiles.size || currentArchive())) fitMap();
    else if (state.following && !state.followOffset) {
      const marker = currentMarker();
      if (marker) centerOn(marker);
    }
  }
  updateDimensions();
  showIntegration(elements, data.integrations);
  if (!atlasFeed.loaded && !atlasFeed.initialView && currentDimension() && !state.cameraRestored) {
    atlasFeed.initialView = { ...state.camera, dimension: state.dimension };
  }
  syncAtlas();
  syncMapLayers();
}

function receiveMapLayer(data, part) {
  if (!validMapFrame(data)) throw new Error("Unsupported map layer");
  let changed = false;
  for (const entry of data.dimensions) {
    const previous = state.dimensions.get(entry?.id);
    if (!previous || !Array.isArray(entry.tiles) || !Array.isArray(entry.airshipModels ?? [])) continue;
    const dimension = readDimension(entry, previous, part);
    if (dimension.tiles === previous.tiles && dimension.models === previous.models) continue;
    keepRecentTiles(entry.id, previous.tiles, dimension.tiles);
    state.dimensions.set(entry.id, dimension);
    changed = true;
  }
  if (!changed) return;
  const original = atlasFeed.initialView;
  const unchanged = original?.dimension === state.dimension && !atlasFeed.loaded
    && ["x", "z", "scale", "azimuth", "tilt"].every(key => original[key] === state.camera[key]);
  updatePanels();
  if (state.firstFit && (currentDimension()?.tiles.size || currentArchive())) fitMap();
  // Keep automatic archive Fit aligned to the first terrain Fit if the player has not moved the camera.
  if (unchanged) atlasFeed.initialView = { ...state.camera, dimension: state.dimension };
}

function hasAirshipMarkers() {
  return [...(currentDimension()?.markers.values() ?? [])].some(marker => marker.kind === "aeronautics");
}

function syncMapLayers() {
  feeds.terrain.sync(0);
  feeds.models.sync(180);
}

function useCombinedMap() {
  splitMap = false;
  mapEtag = null;
  syncMapLayers();
}

async function pollMapLayer(request, layer) {
  const response = await request.fetch("/api/v1/map?part=" + layer.part, layer.etag);
  if (response.status === 404) {
    useCombinedMap();
    feeds.markers.expedite(0);
    return null;
  }
  if (!response.ok) return;
  receiveMapLayer(await request.json(response), layer.part);
  layer.etag = response.headers.get("ETag");
}

function resetWorldFeeds() {
  cancelZoom();
  for (const feed of [feeds.telemetry, feeds.materials, feeds.atlas, feeds.detailIndex]) feed.stop();
  for (const source of [live, materialFeed, atlasFeed, detailIndex]) source.available = true;
  stopTerrainPages(feeds.atlasPages, atlasPages);
  stopTerrainPages(feeds.details, detailFeed);
  detailFeed.available = true;
  feeds.terrain.stop();
  feeds.models.stop();
  terrainFeed.etag = modelFeed.etag = null;
  atlasFeed.etag = materialFeed.etag = materialFeed.etagQuery = null;
  if (atlasFeed.index) atlasFeed.index.etag = null;
  if (detailIndex.sample) detailIndex.sample.etag = null;
  for (const page of atlasPages.pages.values()) {
    page.retryAt = 0;
    page.etag = null;
  }
  detailFeed.scopes = [];
  detailFeed.surfaceAvailable = true;
  detailFeed.tier = "overview";
  detailFeed.tierDimension = null;
  terrainPlan = null;
  detailIndex.dimension = null;
  for (const page of detailFeed.pages.values()) {
    page.retryAt = 0;
    page.etag = null;
  }
  live.current = live.previous = live.trail = live.requestedTrail = null;
  rename.names.clear();
  feeds.diagnostics.stop();
  diagnostics.scope = diagnostics.sample = null;
  diagnostics.unavailable = diagnostics.delayed = false;
}

function waitForWorld(starting) {
  cancelZoom();
  mapEtag = null;
  if (worldReady) {
    worldReady = false;
    syncMapLayers();
    rename.update(selectedShip());
    syncTelemetry();
    syncMaterials();
    syncAtlas();
    stopTerrainPages(feeds.atlasPages, atlasPages);
    updateDetailScope();
    updateDiagnosticsScope();
    invalidateMap();
  }
  setStatus(elements, starting ? "pending" : "offline", starting ? "World starting" : "Reconnecting");
  refreshStaleness();
  if (!state.dimensions.size) {
    setMessage(elements, "Waiting for Observatory", "The map will reconnect automatically when the world is ready.");
  }
}

async function pollMarkers(request) {
  const requestedSplit = splitMap;
  const response = await request.fetch(requestedSplit ? "/api/v1/map?part=markers" : "/api/v1/map", mapEtag);
  if (response.status === 503) {
    waitForWorld(true);
    return;
  }
  if (requestedSplit && response.status === 404) {
    useCombinedMap();
    return 0;
  }
  const run = response.headers.get("X-Observatory-Run");
  if (response.status === 304) {
    if (!worldReady || run !== session.run) {
      mapEtag = null;
      return 0;
    }
    const sampledAt = response.headers.get("X-Observatory-Sampled-At");
    if (sampledAt) updateSampleTime(Number(sampledAt), serverAge(response.headers.get("Date"), Number(sampledAt)));
    return;
  }
  if (!response.ok) throw new Error("Map request failed");
  const data = await request.json(response);
  const combinedPayload = requestedSplit && validMapFrame(data)
    && data.dimensions.some(entry => entry?.tiles?.length || entry?.airshipModels?.length);
  if (combinedPayload) useCombinedMap();
  if (requestedSplit && !splitMap && !combinedPayload) return 0;
  const sampledAt = Number(response.headers.get("X-Observatory-Sampled-At"));
  const sampleTime = Number.isFinite(sampledAt) && sampledAt > 0 ? sampledAt : data.sampledAt;
  receiveSnapshot(data, run, splitMap ? "markers" : "all", sampleTime, serverAge(response.headers.get("Date"), sampleTime));
  mapEtag = response.headers.get("ETag");
}

function diagnosticsLayers() {
  const layers = [];
  if (elements["mob-paths"].checked) layers.push("mobs");
  if (elements.structures.checked) layers.push("structures");
  return layers.join(",");
}

function currentDiagnostics() {
  const sample = diagnostics.sample;
  if (!sample || sample.dimension !== state.dimension || state.camera.scale < diagnosticsMinScale
      || Math.hypot(sample.x - state.camera.x, sample.z - state.camera.z) > sample.radius) return null;
  return sample;
}

function updateDiagnosticsStatus() {
  const status = elements["diagnostics-status"];
  const layers = diagnosticsLayers();
  let message = "";
  if (layers && key && !session.denied) {
    const sample = currentDiagnostics();
    message = diagnosticsMessage({
      layers, sample, ready: worldReady, unavailable: diagnostics.unavailable, dimension: !!state.dimension,
      zoomedOut: state.camera.scale < diagnosticsMinScale,
      stale: !!sample && diagnosticsAge(sample) > diagnosticsMaxAge,
      delayed: diagnostics.delayed, current: sample?.scope === diagnostics.scope?.key
    });
  }
  status.hidden = !message;
  setText(status, message);
}

function stopTerrainPages(feed, pages) {
  feed.stop();
  pages.loading = null;
}

function updateDiagnosticsScope() {
  const layers = diagnosticsLayers();
  const { x: cameraX, z: cameraZ, scale } = state.camera;
  const coordinate = value => Math.max(-29_999_936, Math.min(29_999_936, Math.round(value / diagnosticsCell) * diagnosticsCell));
  const x = coordinate(cameraX), z = coordinate(cameraZ);
  const scope = layers && worldReady && !session.paused() && !diagnostics.unavailable && state.dimension
      && scale >= diagnosticsMinScale ? { dimension: state.dimension, x, z, layers } : null;
  if (scope) scope.key = [scope.dimension, x, z, layers].join("/");
  if (scope?.key !== diagnostics.scope?.key) {
    feeds.diagnostics.stop();
    diagnostics.scope = scope;
    diagnostics.delayed = false;
    if (scope) feeds.diagnostics.schedule(180);
  }
  if (!layers || session.denied) diagnostics.sample = null;
  updateDiagnosticsStatus();
}

/** What the diagnostics overlay and status show; a poll repaints only when this changes. */
function diagnosticsView() {
  const sample = diagnostics.sample;
  const stale = !!sample && diagnosticsAge(sample) > diagnosticsMaxAge;
  return [sample?.scope, sample?.signature, stale, diagnostics.delayed, diagnostics.unavailable].join("|");
}

async function pollDiagnostics(request) {
  const scope = diagnostics.scope;
  const before = diagnosticsView();
  request.settle(delay => {
    if (delay !== null) feeds.diagnostics.schedule(delay);
    updateDiagnosticsStatus();
    if (diagnosticsView() !== before) invalidateOverlay();
  });
  const { dimension, x, z, layers } = scope;
  const response = await request.fetch("/api/v1/diagnostics?" + new URLSearchParams({ dimension, x, z, layers }));
  if (response.status === 404 || response.status === 405) {
    diagnostics.unavailable = true;
    diagnostics.sample = null;
    return null;
  }
  if (response.status === 202 || response.status === 503) return;
  if (!response.ok) throw new Error("Diagnostics request failed");
  const sample = readDiagnostics(await request.json(response), scope);
  sample.signature = JSON.stringify([[...sample.mobs.values()], [...sample.structures.values()],
    sample.mobsTruncated, sample.structuresComplete, sample.structureNote]);
  const previous = diagnostics.sample;
  const advanced = previous?.scope !== sample.scope || sample.sampledAt !== previous.sampledAt;
  sample.advancedAt = advanced ? performance.now() - serverAge(response.headers.get("Date"), sample.sampledAt)
    : previous.advancedAt;
  // An unchanged sample keeps its identity so the entity list and overlay stay as they are.
  if (previous?.scope === sample.scope && previous.signature === sample.signature) {
    previous.sampledAt = sample.sampledAt;
    previous.advancedAt = sample.advancedAt;
  } else diagnostics.sample = sample;
  diagnostics.delayed = false;
  const marker = currentMarker();
  const { camera } = state;
  if (state.following && marker?.kind === "mob" && (marker.x !== camera.x || marker.y !== camera.y || marker.z !== camera.z)) {
    centerOn(marker);
  }
}

function wantsAtlas() {
  return atlasFeed.available && worldReady && !session.paused() && !!state.dimension;
}

function syncAtlas(delay = 0) {
  if (atlasFeed.paged && atlasFeed.dimension !== state.dimension) {
    feeds.atlas.stop();
    atlasFeed.dimension = state.dimension;
  }
  feeds.atlas.sync(delay);
}

async function pollAtlas(request) {
  const dimension = atlasFeed.dimension;
  const index = atlasFeed.index?.dimension === dimension ? atlasFeed.index : null;
  const paged = atlasFeed.paged;
  request.settle(syncAtlas);
  const target = paged ? "/api/v1/atlas-index?" + new URLSearchParams({ dimension }) : "/api/v1/atlas";
  const response = await request.fetch(target, paged ? index?.etag : atlasFeed.etag);
  let delay = atlasInterval;
  if (response.status === 404) {
    if (paged) {
      atlasFeed.paged = false;
      delay = 0;
    } else atlasFeed.available = false;
  }
  if (response.status === 503) delay = pollInterval;
  if (!response.ok) return delay; // Includes an unchanged 304 response and a temporary 503 while loading.
  const source = await request.text(response, maximumArchiveBytes);
  if (source === null || !wantsAtlas()) return delay;
  const etag = response.headers.get("ETag");
  if (paged) {
    const next = readAtlasIndex(JSON.parse(source), dimension, index, etag);
    if (!next) return delay;
    atlasFeed.index = next;
  } else {
    if (source === atlasFeed.source) {
      atlasFeed.etag = etag;
      return delay;
    }
    const dimensions = readArchive(JSON.parse(source), atlasFeed.dimensions);
    if (!dimensions) return delay;
    Object.assign(atlasFeed, { dimensions, source, etag });
  }
  const initialView = atlasFeed.initialView;
  const fit = !state.following && (initialView ? initialView.dimension === state.dimension
    && Object.entries(state.camera).every(([axis, value]) => value === initialView[axis]) : state.firstFit);
  const hasCoverage = !!currentArchive();
  // An empty startup snapshot should not consume the initial fit for an untouched camera.
  Object.assign(atlasFeed, {
    loaded: true, initialView: fit && !hasCoverage ? initialView : null
  });
  updatePanels();
  if (fit && hasCoverage) fitMap();
  else if (state.cameraRestored && hasCoverage) {
    state.cameraRestored = false;
    state.overviewScale = overviewScaleOf(currentDimension()) || state.overviewScale;
    updateViewMode(currentDimension());
  }
  return delay;
}

function visibleAtlasScopes(index, projection) {
  if (state.camera.scale * archivePageSize * 16 < archivePagePixels) return [];
  const candidates = [];
  const append = (x, z, tile) => {
    const distance = projection(x, z, archivePageSize, tile.lowest, tile.highest, 48);
    if (Number.isFinite(distance)) candidates.push({ x, z, distance });
  };
  if (index.previewSize === archivePageSize) {
    const { minX, minZ, maxX, maxZ } = viewportPages(state, archivePageSize, index.lowest, index.highest, 48);
    const slots = ((maxX - minX) / archivePageSize + 1) * ((maxZ - minZ) / archivePageSize + 1);
    if (slots < index.previews.size) {
      for (let z = minZ; z <= maxZ; z += archivePageSize) for (let x = minX; x <= maxX; x += archivePageSize) {
        const tile = index.previews.get(x + "/" + z);
        if (tile) append(x, z, tile);
      }
    } else for (const tile of index.previews.values()) append(tile.x, tile.z, tile);
  } else {
    const origin = (position, size) => Math.floor(position / size) * size;
    const x = origin(state.camera.x / 16, archivePageSize), z = origin(state.camera.z / 16, archivePageSize);
    for (let dz = -4; dz <= 4; dz++) for (let dx = -4; dx <= 4; dx++) {
      const pageX = x + dx * archivePageSize, pageZ = z + dz * archivePageSize;
      if (pageX > index.maxX || pageZ > index.maxZ || pageX + archivePageSize <= index.minX
          || pageZ + archivePageSize <= index.minZ) continue;
      const preview = index.previews.get(origin(pageX, index.previewSize) + "/" + origin(pageZ, index.previewSize));
      if (preview) append(pageX, pageZ, preview);
    }
  }
  return candidates.sort((a, b) => a.distance - b.distance).slice(0, terrainQuality[settings.terrain].archivePages).map(({ x, z }) => {
    const { dimension } = index;
    return { id: x + "/" + z, x, z, dimension, query: "?" + new URLSearchParams({ dimension, x, z }) };
  });
}

function updateAtlasScope(projection) {
  const index = atlasFeed.paged && atlasFeed.index?.dimension === state.dimension ? atlasFeed.index : null;
  const scopes = index?.count ? visibleAtlasScopes(index, projection) : [];
  atlasPages.scopes = scopes;
  if (!scopes.length || !wantsAtlas()) stopTerrainPages(feeds.atlasPages, atlasPages);
  else {
    cancelDistantPage(feeds.atlasPages, atlasPages, projection, archivePageSize, index.lowest, index.highest);
    scheduleAtlasPages();
  }
  const pages = index && state.camera.scale * archivePageSize * 16 >= archivePagePixels * .7
    ? [...atlasPages.pages.values()].filter(page => page.dimension === index.dimension && page.tiles?.size
      && Number.isFinite(projection(page.x, page.z, archivePageSize, page.lowest, page.highest, 80))) : [];
  if (!pages.length) {
    atlasPages.visible = null;
    return;
  }
  const previous = atlasPages.visible;
  // Use coordinate order so camera movement within the same set of pages preserves renderer caches.
  pages.sort((a, b) => a.z - b.z || a.x - b.x);
  if (previous?.index === index && sameList(previous.pages, pages)) return;
  const tiles = new Map(), regions = new Map();
  for (const page of pages) {
    for (const [id, tile] of page.tiles) tiles.set(id, tile);
    for (const [id, region] of page.regions) regions.set(id, region);
  }
  atlasPages.visible = { ...index, index, pages, tiles, regions };
}

function scheduleAtlasPages() {
  if (!atlasPages.scopes.length || !wantsAtlas()) return;
  const next = Math.min(...atlasPages.scopes.map(scope => atlasPages.pages.get(scope.query)?.retryAt ?? 0));
  feeds.atlasPages.expedite(Math.max(20, next - performance.now()));
}

async function pollAtlasPage(request) {
  const scope = nextTerrainPage(atlasPages, candidate => atlasPages.pages.get(candidate.query)?.retryAt ?? 0, performance.now());
  if (!scope) {
    request.settle(scheduleAtlasPages);
    return null;
  }
  const previous = atlasPages.pages.get(scope.query);
  atlasPages.loading = scope;
  let page = previous ?? scope;
  request.settle(delay => {
    atlasPages.loading = null;
    page.retryAt = performance.now() + delay;
    atlasPages.pages.delete(scope.query);
    atlasPages.pages.set(scope.query, page);
    while (atlasPages.pages.size > maximumArchivePages) {
      const active = new Set(atlasPages.scopes.map(candidate => candidate.query));
      const discarded = [...atlasPages.pages.keys()].find(query => !active.has(query));
      atlasPages.pages.delete(discarded);
    }
    scheduleAtlasPages();
    if (page !== previous) {
      atlasPages.revision++;
      invalidateMap();
    }
    updateLoading();
  });
  const response = await request.fetch("/api/v1/atlas-region" + scope.query, previous?.etag);
  if (response.status === 304 || response.status === 404) return atlasInterval;
  if (!response.ok) return;
  const source = await request.text(response, maximumArchiveBytes);
  if (source === null) return;
  page = readAtlasPage(JSON.parse(source), scope, previous, response.headers.get("ETag")) ?? page;
  return atlasInterval;
}

function nextTerrainPage(feed, retryAt, now) {
  let refresh;
  for (const scope of feed.scopes) {
    if (retryAt(scope) > now) continue;
    if (!feed.pages.get(scope.query)?.tiles) return scope;
    refresh ??= scope;
  }
  return refresh;
}

function detailEnabled() {
  const retaining = detailFeed.tierDimension === state.dimension && detailFeed.tier !== "overview";
  return state.camera.scale >= terrainQuality[settings.terrain].detailScale * (retaining ? .76 : .9);
}

function surfaceDetail() {
  const retaining = detailFeed.tierDimension === state.dimension && detailFeed.tier === "relief";
  return state.mode === "2d" || state.camera.scale < terrainQuality[settings.terrain].reliefScale * (retaining ? .82 : 1);
}

function surfacePage(page) {
  if (!detailFeed.surfaceAvailable) return page;
  return { ...page, surface: true, fullQuery: page.query, query: page.query + "&profile=surface" };
}

function terrainFocus() {
  const focus = state.zoomFocus;
  return focus?.until > performance.now() ? focus : null;
}

function updateTerrainView(dimension) {
  const { camera, view, mode } = state;
  const enabled = detailEnabled();
  const surface = surfaceDetail();
  const focus = terrainFocus();
  const inputs = [state.dimension, dimension?.tiles, mode, view.width, view.height, settings.terrain,
    atlasFeed.index, atlasFeed.dimensions, atlasPages.revision, detailIndex.sample,
    detailIndex.available, detailFeed.revision, detailFeed.surfaceAvailable, detailFeed.available,
    worldReady, session.denied, document.hidden, surface, enabled, focus?.x, focus?.y];
  if (terrainPlan && sameList(terrainPlan.inputs, inputs)) {
    const previous = terrainPlan.camera;
    const vertical = mode === "3d" ? camera.y - previous.y : 0;
    if (Math.hypot(camera.x - previous.x, vertical, camera.z - previous.z) * camera.scale < 20
        && Math.abs(Math.log(camera.scale / previous.scale)) < .035
        && Math.abs(camera.azimuth - previous.azimuth) < .02 && Math.abs(camera.tilt - previous.tilt) < .02) return;
  }
  detailFeed.tier = enabled ? (surface ? "surface" : "relief") : "overview";
  detailFeed.tierDimension = state.dimension;
  terrainPlan = { inputs, camera: { ...camera } };
  const projection = detailProjection(focus);
  updateAtlasScope(projection);
  updateDetailScope(projection);
  const visible = visibleDetail(projection, dimension, detailFeed.visible);
  if (detailFeed.visible !== visible) {
    detailFeed.visible = visible;
    updatePanels();
  }
}

function detailProjection(focus = terrainFocus()) {
  return pageProjection(state, focus);
}

function cancelDistantPage(feed, pages, projection, side, lowest, highest, centered = false) {
  const page = pages.loading;
  const offset = centered ? side / 2 : 0;
  if (feed.busy && page && (page.dimension !== state.dimension
      || !Number.isFinite(projection(page.x - offset, page.z - offset, side, lowest, highest, 160)))) {
    stopTerrainPages(feed, pages);
  }
}

function updateDetailIndex(dimension) {
  if (dimension !== detailIndex.dimension) {
    feeds.detailIndex.stop();
    detailIndex.dimension = dimension;
  }
  if (dimension && detailIndex.available) feeds.detailIndex.schedule(0);
}

async function pollDetailIndex(request) {
  const dimension = detailIndex.dimension;
  const previous = detailIndex.sample;
  const url = "/api/v1/detail-index?" + new URLSearchParams({ dimension });
  const response = await request.fetch(url, previous?.dimension === dimension ? previous.etag : null);
  if (response.status === 404) {
    detailIndex.available = false;
    detailIndex.sample = null;
    invalidateMap();
    return null;
  }
  if (response.status === 503) return pollInterval;
  if (!response.ok) return;
  const source = await request.text(response, maximumDetailIndexBytes);
  if (source === null) return;
  const etag = response.headers.get("ETag");
  if (previous?.dimension === dimension && previous.source === source) {
    previous.etag = etag;
    return;
  }
  const data = JSON.parse(source);
  if (!validDetailIndex(data, dimension)) return;
  detailIndex.sample = { dimension, pages: indexedPages(dimension, data.tiles), source, etag };
  invalidateMap();
}

function detailCoverage(indexed, archive, live) {
  const previous = detailFeed.coverage;
  if (previous?.indexed === indexed && previous.archive === archive && previous.live === live) return previous.pages;
  const candidates = [];
  for (const page of indexed) {
    let low = Infinity, high = -Infinity;
    let missingLive = false;
    for (const id of page.chunks) {
      const tile = live?.get(id);
      if (!tile?.heights) missingLive = true;
      const estimate = tile ?? archive?.get(id);
      if (estimate) {
        low = Math.min(low, estimate.lowest);
        high = Math.max(high, estimate.highest);
      }
    }
    if (!missingLive) continue;
    candidates.push({ page, low, high });
  }
  detailFeed.coverage = { indexed, archive, live, pages: candidates };
  return candidates;
}

function visibleDetailScopes(projection) {
  const dimension = state.dimension;
  const indexed = detailIndex.sample?.dimension === dimension ? detailIndex.sample.pages : null;
  if (!detailIndex.available && !indexed) {
    const chunk = value => Math.max(-maximumChunkCoordinate, Math.min(maximumChunkCoordinate, Math.round(value / 64) * 4));
    const focus = terrainFocus();
    const point = focus ? worldPoint(state, focus.x, focus.y) : state.camera;
    const page = detailPage(dimension, chunk(point.x), chunk(point.z), null);
    if (!detailFeed.surfaceAvailable) return [page];
    return surfaceDetail() ? [surfacePage(page)] : [surfacePage(page), page];
  }
  if (!indexed?.length) return [];
  const coverage = detailCoverage(indexed, currentArchive()?.tiles, currentDimension()?.tiles);
  const candidates = [];
  for (const { page, low, high } of coverage) {
    const lowest = Number.isFinite(low) ? low - 32 : Math.min(-64, state.camera.y - 96);
    const highest = Number.isFinite(high) ? high + 24 : Math.max(320, state.camera.y + 64);
    const distance = projection(page.x, page.z, page.size, lowest, highest, 96);
    if (Number.isFinite(distance)) candidates.push({ page, distance });
  }
  const quality = terrainQuality[settings.terrain];
  const ordered = candidates.sort((a, b) => a.distance - b.distance);
  if (surfaceDetail()) return ordered.slice(0, quality.surfacePages).map(({ page }) => surfacePage(page));
  if (!detailFeed.surfaceAvailable) return ordered.slice(0, quality.reliefPages).map(({ page }) => page);
  // Establish usable surfaces before spending time on relief. Keep the rest of the viewport
  // populated at surface fidelity while the few pages around the zoom focus are refined.
  const limit = Math.min(quality.surfacePages, maximumDetailPages - quality.reliefPages - 1);
  const pages = ordered.slice(0, limit).map(({ page }) => page);
  const first = pages[0];
  return first ? [surfacePage(first), ...pages.slice(0, quality.reliefPages),
    ...pages.slice(1).map(surfacePage)] : [];
}

function updateDetailScope(projection = detailProjection()) {
  const dimension = worldReady && !session.paused() && detailEnabled() ? state.dimension : null;
  updateDetailIndex(dimension && detailFeed.available ? dimension : null);
  detailFeed.scopes = dimension && detailFeed.available ? visibleDetailScopes(projection) : [];
  if (!dimension || !detailFeed.available || !detailFeed.scopes.length) stopTerrainPages(feeds.details, detailFeed);
  else {
    const page = detailFeed.loading;
    if (page) cancelDistantPage(feeds.details, detailFeed, projection, page.size ?? detailRadius * 2 + 1,
      state.camera.y - 48, state.camera.y + 64, !page.size);
    scheduleDetails();
  }
}

function scheduleDetails() {
  if (!detailFeed.scopes.length) return;
  const next = Math.min(...detailFeed.scopes.map(detailRetryAt));
  if (Number.isFinite(next)) feeds.details.expedite(Math.max(20, next - performance.now()));
}

function detailRetryAt(scope) {
  const full = detailFeed.pages.get(scope.fullQuery);
  if (full?.tiles?.size && !surfaceDetail()) return Infinity;
  return Math.max(detailFeed.pages.get(scope.query)?.retryAt ?? 0, full?.retryAt ?? 0);
}

function retainPage(page) {
  detailFeed.pages.delete(page.query);
  if (!page.surface && page.tiles?.size) {
    const preview = detailFeed.pages.get(page.query + "&profile=surface");
    if (preview?.tiles && [...preview.tiles.keys()].every(id => page.tiles.has(id))) detailFeed.pages.delete(preview.query);
  }
  detailFeed.pages.set(page.query, page);
  if (detailFeed.pages.size > maximumDetailPages) {
    const wanted = new Set(detailFeed.scopes.map(scope => scope.query));
    const outside = [...detailFeed.pages.values()].filter(candidate => !wanted.has(candidate.query));
    const display = detailFeed.visible;
    const discarded = outside.find(candidate => candidate.dimension !== display?.dimension
      || ![...(candidate.tiles?.keys() ?? [])].some(id => display.tiles.has(id))) ?? outside[0];
    detailFeed.pages.delete(discarded?.query ?? detailFeed.pages.keys().next().value);
  }
}

async function pollDetails(request) {
  const scope = nextTerrainPage(detailFeed, detailRetryAt, performance.now());
  if (!scope) {
    request.settle(scheduleDetails);
    return null;
  }
  const previous = detailFeed.pages.get(scope.query);
  detailFeed.loading = scope;
  let page = { ...previous, ...scope };
  let handoff = false;
  request.settle(delay => {
    detailFeed.loading = null;
    retainPage({ ...page, retryAt: performance.now() + delay });
    if (detailFeed.available) scheduleDetails();
    if (handoff) scheduleDetailHandoff();
    if (handoff || page.tiles !== previous?.tiles) {
      detailFeed.revision++;
      invalidateMap();
    }
    updateLoading();
  });
  const response = await request.fetch("/api/v1/detail" + scope.query, previous?.etag);
  if (scope.surface && (response.status === 400 || response.status === 404)) {
    detailFeed.surfaceAvailable = false;
    detailFeed.scopes = [];
    invalidateMap();
    return;
  }
  if (response.status === 404) detailFeed.available = false;
  if (response.status === 304) return detailInterval;
  if (!response.ok) return;
  const source = await request.text(response, maximumDetailBytes);
  if (source === null) return;
  const data = JSON.parse(source);
  if (!validDetailPage(data, scope)) return;
  const counterpart = detailFeed.pages.get(scope.fullQuery ?? scope.query + "&profile=surface");
  const remembered = new Map(previous?.tiles ?? counterpart?.tiles);
  for (const { dimension, id, tile } of detailFeed.recent.values()) {
    if (dimension === scope.dimension) remembered.set(id, tile);
  }
  const tiles = readTiles(data.tiles, maximumDetailTiles, remembered, scope);
  for (const [id, tile] of tiles) {
    const key = scope.dimension + "\0" + id;
    const recent = detailFeed.recent.get(key);
    if (tile === recent?.tile) detailFeed.recent.delete(key);
    else if (recent && recent.replaceAfter === undefined && (!scope.surface || surfaceDetail())) {
      recent.replaceAfter = performance.now() + 5000;
      handoff = true;
    }
  }
  let lowest = Infinity, highest = -Infinity;
  for (const tile of tiles.values()) {
    lowest = Math.min(lowest, tile.lowest);
    highest = Math.max(highest, tile.highest);
  }
  page = { ...scope, etag: response.headers.get("ETag"), tiles, lowest, highest };
  return detailInterval;
}

function scheduleDetailHandoff() {
  clearTimeout(detailFeed.handoff);
  detailFeed.handoff = null;
  if (session.paused()) return;
  const now = performance.now();
  let deadline = Infinity;
  for (const { replaceAfter } of detailFeed.recent.values()) {
    if (replaceAfter > now) deadline = Math.min(deadline, replaceAfter);
  }
  if (Number.isFinite(deadline)) detailFeed.handoff = setTimeout(() => {
    detailFeed.revision++;
    invalidateMap();
    scheduleDetailHandoff();
  }, Math.max(1, deadline - now));
}

function visibleDetail(projection, live, previous) {
  const quality = terrainQuality[settings.terrain];
  if (!live || !detailEnabled()) return null;
  const surface = surfaceDetail();
  const candidates = new Map();
  const include = (id, tile, page, recent = false) => {
    if (live.tiles.has(id)) return;
    const saved = candidates.get(id);
    if (!recent && saved && !surface && saved.tile.reliefSource && !tile.reliefSource) return;
    const low = Number.isFinite(tile.lowest) ? tile.lowest : state.camera.y;
    const high = Number.isFinite(tile.highest) ? tile.highest : low;
    const distance = projection(tile.x, tile.z, 1, low, high, 64);
    if (Number.isFinite(distance)) candidates.set(id, { id, tile, page, distance });
  };
  for (const page of detailFeed.pages.values()) {
    if (page.dimension !== state.dimension || !page.tiles?.size) continue;
    if (page.size && Number.isFinite(page.lowest) && !Number.isFinite(
      projection(page.x, page.z, page.size, page.lowest - 32, page.highest + 32, 64))) continue;
    for (const [id, tile] of page.tiles) include(id, tile, page);
  }
  const now = performance.now();
  for (const [key, { dimension, id, tile, replaceAfter }] of detailFeed.recent) {
    const saved = candidates.get(id);
    if (replaceAfter <= now && saved && dimension === state.dimension
        && (surface || saved.tile.reliefSource || !tile.reliefSource)) {
      detailFeed.recent.delete(key);
      continue;
    }
    if (dimension === state.dimension) include(id, tile, saved?.page, true);
  }
  if (!candidates.size) return null;
  const displayed = previous?.dimension === state.dimension ? previous.tiles : new Map();
  const limit = quality.surfacePages * detailPageSide ** 2;
  const retainedBias = 24;
  const selected = [...candidates.values()].sort((a, b) => a.distance - b.distance
    + (Number(displayed.has(b.id)) - Number(displayed.has(a.id))) * retainedBias).slice(0, limit);
  const tiles = new Map(selected.map(({ id, tile }) => [id, tile]));
  const origins = new Set();
  let legacy;
  for (const { page, tile } of selected) {
    if (page && !page.size) legacy ??= page.query;
    if (origins.size < maximumMaterialPages) {
      const x = page?.size ? page.x : Math.floor(tile.x / detailPageSide) * detailPageSide;
      const z = page?.size ? page.z : Math.floor(tile.z / detailPageSide) * detailPageSide;
      origins.add(x + ":" + z);
    }
  }
  let query = detailIndex.available
    ? "?" + new URLSearchParams({ dimension: state.dimension, regions: [...origins].sort().join(",") }) : legacy ?? "";
  if (query && detailIndex.available && surface && detailFeed.surfaceAvailable) query += "&profile=surface";
  if (previous?.dimension === state.dimension && previous.query === query && previous.tiles.size === tiles.size
    && [...tiles].every(([id, tile]) => previous.tiles.get(id) === tile)) return previous;
  return { dimension: state.dimension, query, tiles, ...terrainMetadata(tiles) };
}

function updateMaterialKey() {
  const liveKeys = currentDimension()?.materialKeys;
  const savedKeys = currentDetail()?.materialKeys;
  const legend = elements["material-key"];
  legend.hidden = state.mode !== "3d" && state.camera.scale < overheadTextureScale || !(liveKeys?.size || savedKeys?.size);
  if (legend.hidden) return;
  const textures = materialFeed.table?.materials;
  const textured = !!textures && ([...(liveKeys ?? []), ...(savedKeys ?? [])].some(key => textures.has(key)));
  legend.dataset.textured = String(textured);
  legend.title = textured ? "Block textures with map colors for unresolved materials" : "Block textures unavailable";
  setText(legend, textured ? "Block textures" : "Map colors");
}

function wantsMaterials() {
  if (!materialFeed.available || !worldReady || session.paused()) return false;
  const dimension = currentDimension();
  const terrain = (state.mode === "3d" || state.camera.scale >= overheadTextureScale)
    && (dimension?.materialKeys.size || currentDetail()?.materialKeys.size);
  return !!(terrain || dimension?.models.size && elements.airships.checked);
}

function syncMaterials(delay = 0) {
  updateMaterialKey();
  const saved = currentDetail();
  const query = saved?.materialKeys.size ? saved.query : "";
  const changed = materialFeed.query !== query;
  materialFeed.query = query;
  if (!wantsMaterials()) feeds.materials.stop();
  else if (changed || !feeds.materials.scheduled) feeds.materials.expedite(changed ? 140 : delay);
}

async function pollMaterials(request) {
  const requestedQuery = materialFeed.query;
  request.settle(delay => syncMaterials(requestedQuery === materialFeed.query ? delay : 140));
  let query = requestedQuery;
  let response = await request.fetch("/api/v1/materials" + query,
    query === materialFeed.etagQuery ? materialFeed.etag : null);
  if (query && (response.status === 404 || response.status === 400)) {
    query = "";
    response = await request.fetch("/api/v1/materials", materialFeed.etagQuery === "" ? materialFeed.etag : null);
  }
  if (response.status === 404) materialFeed.available = false;
  if (!response.ok) return;
  const source = await request.text(response);
  if (!wantsMaterials()) return;
  const etag = response.headers.get("ETag");
  if (source === materialFeed.source) {
    materialFeed.etag = etag;
    materialFeed.etagQuery = query;
    return;
  }
  const table = readMaterialTable(source, materialFeed.table);
  if (!table) return;
  materialFeed.source = source;
  materialFeed.table = table;
  materialFeed.etag = etag;
  materialFeed.etagQuery = query;
  invalidateMap();
}

function loseAccess() {
  cancelZoom();
  mapEtag = null;
  rename.reset();
  clearManageKey();
  try {
    sessionStorage.removeItem(keyStorage);
  } catch {
    // A new link can still authorize this tab.
  }
  state.dimensions.clear();
  occupiedSince.clear();
  tileView = null;
  atlasFeed.dimensions.clear();
  atlasFeed.source = atlasFeed.etag = atlasFeed.initialView = atlasFeed.index = null;
  atlasPages.loading = null;
  atlasPages.scopes = [];
  atlasPages.pages.clear();
  atlasPages.visible = null;
  detailFeed.scopes = [];
  detailFeed.pages.clear();
  detailFeed.recent.clear();
  scheduleDetailHandoff();
  detailFeed.visible = null;
  detailFeed.coverage = null;
  detailFeed.loading = null;
  detailIndex.sample = detailIndex.dimension = null;
  materialFeed.table = materialFeed.source = null;
  elements.updated.hidden = true;
  selectDimension(null);
  updateDimensions();
  showIntegration(elements, null);
  setStatus(elements, "denied", "Access expired");
  setMessage(elements, "Map access was rejected", "Open a new map link from Observatory.");
}

function wantsTelemetry() {
  return live.available && worldReady && !session.paused() && !!state.dimension
    && elements.airships.checked && hasAirshipMarkers();
}

function syncTelemetry(delay = 0) {
  if (!wantsTelemetry()) {
    feeds.telemetry.stop();
    live.current = live.previous = live.trail = live.requestedTrail = null;
  } else feeds.telemetry.schedule(delay);
}

function selectedShip() {
  return airshipId(currentDimension()?.markers.get(state.selected));
}

function airshipId(marker) {
  if (marker?.kind !== "aeronautics" || !marker.id.startsWith("sable:")) return null;
  const id = marker.id.slice(6);
  return uuid.test(id) ? id : null;
}

function coherentTime(sampledAt) {
  return Number.isFinite(sampledAt) && state.mapSampledAt !== null
    && Math.abs(sampledAt - state.mapSampledAt) <= maximumSnapshotGap;
}

function receiveTelemetry(data) {
  const frame = readTelemetry(data);
  if (!frame || !coherentTime(frame.sampledAt)) return;
  if (live.current && frame.sampledAt <= live.current.sampledAt) return;
  const changed = !sameShips(live.current?.ships, frame.ships);
  live.previous = live.current;
  live.current = { ships: frame.ships, sampledAt: frame.sampledAt, received: performance.now() };
  if (!changed) return;
  updateEntities(currentDimension());
  invalidateOverlay();
}

function samePose(a, b) {
  const same = (first, second, axes) => first === second
    || !!first && !!second && axes.every(axis => first[axis] === second[axis]);
  return a.dimension === b.dimension && a.yaw === b.yaw && same(a.position, b.position, ["x", "y", "z"])
    && same(a.orientation, b.orientation, ["x", "y", "z", "w"]);
}

/** Whether two telemetry frames place every craft in the same pose. */
function sameShips(previous, next) {
  if (previous?.size !== next.size) return false;
  for (const [id, ship] of next) {
    const before = previous.get(id);
    if (!before || !samePose(before, ship)) return false;
  }
  return true;
}

function receiveTrajectory(data, id, dimension) {
  const trail = readTrajectory(data, id, dimension);
  if (!trail || selectedShip() !== id || state.dimension !== dimension) return;
  const previous = live.trail;
  const now = performance.now();
  live.trail = { id, dimension, samples: trail.samples, sampledAt: trail.sampledAt, received: now };
  if (previous?.id === id && previous.dimension === dimension && previous.sampledAt === trail.sampledAt
      && previous.samples.length === trail.samples.length && now - previous.received <= maximumLiveDelay * 2) return;
  // The 3D view draws the flight path with the terrain; the overhead view draws it on the overlay.
  if (state.mode === "3d") invalidateMap();
  else invalidateOverlay();
}

async function pollTelemetry(request) {
  const started = performance.now();
  const id = selectedShip();
  const dimension = state.dimension;
  const rate = updateRates[settings.updates];
  const requested = live.requestedTrail;
  const needsTrail = id && (id !== requested?.id || dimension !== requested.dimension
    || started - requested.at >= rate.trajectory);
  if (needsTrail) live.requestedTrail = { id, dimension, at: started };
  request.settle(() => {
    if (live.current && performance.now() - live.current.received > maximumLiveDelay) {
      live.current = live.previous = null;
      updateEntities(currentDimension());
      invalidateMap();
    }
    syncTelemetry(Math.max(0, updateRates[settings.updates].telemetry - (performance.now() - started)));
  });
  async function read(path, receive, optionalFeed) {
    const response = await request.fetch(path);
    if (response.status === 404 && optionalFeed) {
      live.available = false;
      syncTelemetry();
      invalidateMap();
      return;
    }
    if (response.ok) {
      const data = await request.json(response);
      if (wantsTelemetry()) receive(data);
    }
  }
  await Promise.allSettled([
    read("/api/v1/airships", receiveTelemetry, true),
    needsTrail ? read("/api/v1/airships/" + id + "/trajectory", data => receiveTrajectory(data, id, dimension), false) : null
  ]);
}

function airshipPose(marker, now) {
  const frame = live.current;
  if (!frame || !coherentTime(frame.sampledAt) || performance.now() - frame.received > maximumLiveDelay) return null;
  const ship = frame.ships.get(marker.id);
  if (ship?.dimension !== state.dimension) return null;
  const previous = live.previous?.ships.get(marker.id);
  if (now === undefined || previous?.dimension !== ship.dimension) return ship;
  const duration = frame.sampledAt - live.previous.sampledAt;
  const t = Math.max(0, Math.min(1, (now - frame.received) / duration));
  if (t >= 1 || duration <= 0 || duration > 500) return ship;
  const from = previous.position, to = ship.position;
  const distance = Math.hypot(to.x - from.x, to.y - from.y, to.z - from.z);
  if (distance > 32) return ship;
  const lerp = (a, b) => a + (b - a) * t;
  const position = { x: lerp(from.x, to.x), y: lerp(from.y, to.y), z: lerp(from.z, to.z) };
  let orientation = ship.orientation;
  let turning = false;
  if (orientation && previous.orientation) {
    const a = previous.orientation, b = orientation;
    const sign = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w < 0 ? -1 : 1;
    turning = ["x", "y", "z", "w"].some(axis => Math.abs(a[axis] - b[axis] * sign) > .00001);
    if (turning) {
      const values = ["x", "y", "z", "w"].map(axis => lerp(a[axis], b[axis] * sign));
      const length = Math.hypot(...values);
      orientation = { x: values[0] / length, y: values[1] / length, z: values[2] / length, w: values[3] / length };
    }
  }
  return { position, orientation, yaw: ship.yaw, moving: distance > .00001 || turning };
}

function displayMarker(marker, now) {
  const label = airshipLabel(marker);
  if (label !== marker.label) marker = { ...marker, label };
  if (marker.kind !== "aeronautics") return marker;
  const ship = airshipPose(marker, now);
  const yaw = ship?.yaw ?? marker.yaw;
  const angle = -yaw * Math.PI / 360;
  const flatOrientation = Number.isFinite(yaw) ? { x: 0, y: Math.sin(angle), z: 0, w: Math.cos(angle) } : null;
  return { ...marker, ...ship?.position, yaw, orientation: ship?.orientation ?? flatOrientation,
    moving: ship?.moving === true, live: !!ship };
}

function selectedTrail() {
  const trail = live.trail;
  if (!wantsTelemetry() || !trail || trail.id !== selectedShip() || trail.dimension !== state.dimension
      || !coherentTime(trail.sampledAt) || performance.now() - trail.received > maximumLiveDelay * 2) return [];
  return trail.samples;
}

/** Falls back to the overhead map after a WebGL failure or a lost context, until it is restored. */
function disableRelief() {
  reliefUnavailable = true;
  relief?.dispose();
  relief = null;
  updatePanels();
}

function updateViewMode(dimension, duringZoom = false) {
  let hasRelief = !reliefUnavailable && (Number.isFinite(dimension?.lowest)
    || Number.isFinite(currentDetail()?.lowest)
    || Number.isFinite(currentArchive()?.lowest)
    || elements.airships.checked && !!dimension?.models.size);
  if (hasRelief && !relief && state.preferredMode !== "2d") {
    try {
      relief = new ReliefRenderer(elements.relief);
    } catch {
      hasRelief = false;
      reliefUnavailable = true;
    }
  }
  const explore = state.preferredMode === "explore";
  const pose = explore ? explorePose(state.camera.scale, state.overviewScale) : null;
  const capable = hasRelief && !!relief;
  state.exploreMix = explore && capable ? pose.mix : 0;
  const mode = capable && (state.preferredMode === "3d" || state.exploreMix > 0) ? "3d" : "2d";
  const changed = mode !== state.mode || appliedPreference !== state.preferredMode;
  const followPoint = changed && !duringZoom ? followedShipPoint(state) : null;
  state.mode = mode;
  appliedPreference = state.preferredMode;
  if (explore) {
    state.camera.azimuth = 0;
    state.camera.tilt = capable ? pose.tilt : overheadTilt;
  } else if (mode === "3d" && changed) {
    Object.assign(state.camera, manualView);
  }
  if (changed) {
    state.hovered = null;
    canvas.classList.remove("over-marker");
    if (followPoint) restoreFollowPoint(state, followPoint);
    // A remembered or linked camera keeps its own height when 3D becomes available after loading.
    else if (mode === "3d" && !explore && !duringZoom && dimension && !state.cameraRestored) {
      state.camera.y = referenceHeight(dimension);
    }
  }
  const presentation = [state.preferredMode, mode, hasRelief, reliefUnavailable, reliefLost].join("/");
  if (viewPresentation !== presentation) {
    viewPresentation = presentation;
    showViewMode(elements, { preferred: state.preferredMode, mode, hasRelief, unavailable: reliefUnavailable,
      restoring: reliefLost, tilt: state.camera.tilt });
    syncMapLayers();
  }
  if (changed) invalidateMap();
  if (changed || !duringZoom) {
    syncTelemetry();
    syncMaterials();
  }
}

function saveViewMode(mode) {
  state.preferredMode = mode;
  writeViewMode(mode);
}

function selectViewMode(mode) {
  cancelZoom();
  saveViewMode(mode);
  state.firstFit = false;
  atlasFeed.initialView = null;
  updatePanels();
}

function changeFollowing(follow, marker) {
  if (state.following !== follow) cancelZoom();
  state.following = follow;
  state.followOffset = follow && marker?.kind === "aeronautics" ? { x: 0, z: 0 } : null;
  if (state.followOffset) state.firstFit = false;
  showFollowing(elements, follow);
}

function clearManageKey() {
  rename.key = "";
  try {
    sessionStorage.removeItem(manageKeyStorage);
  } catch {
    // The current tab no longer holds the key.
  }
}

function airshipLabel(marker) {
  return rename.names.size ? rename.label(marker, airshipId(marker)) : marker.label;
}

function selectedCraft() {
  const marker = currentMarker();
  const id = airshipId(marker);
  return id ? { id, label: marker.label } : null;
}

function craftModelDescription(selected, dimension) {
  if (state.mode !== "3d" || selected?.kind !== "aeronautics") return null;
  const model = selected.orientation && dimension?.models.get(selected.id);
  if (model?.faces.length || model?.details.some(detail => materialFeed.table?.models.has(model.palette[detail[3]]))) {
    return "Hull geometry";
  }
  if (model?.blocks.length) return "Sampled hull · " + formatNumber(model.blocks.length) + " blocks";
  return "Position only";
}

function updateEntities(dimension) {
  const sample = currentDiagnostics();
  const visible = [...(dimension?.markers ?? []), ...(sample?.mobs ?? [])].filter(([, marker]) => isVisible(marker));
  visible.sort(([, first], [, second]) =>
    Number(first.kind === "mob") - Number(second.kind === "mob") || airshipLabel(first).localeCompare(airshipLabel(second)));
  entityList.show(visible.map(([id, marker]) => {
    const shown = displayMarker(marker);
    return [id, shown, markerAge(shown)];
  }), state.selected, !!dimension);
  const selected = currentMarker();
  const structure = elements.structures.checked ? sample?.structures.get(state.selectedStructure) : null;
  if (!selected) {
    state.selected = null;
    changeFollowing(false);
  }
  if (!structure) state.selectedStructure = null;
  showSelection(elements, selected, structure ?? null, craftModelDescription(selected, dimension),
    selected ? markerAge(selected) : null);
  rename.update(airshipId(selected));
}

function craftMarkersChanged(previous, next) {
  const same = (a, b) => a.x === b.x && a.y === b.y && a.z === b.z && a.yaw === b.yaw && a.label === b.label;
  for (const [id, marker] of next) {
    const before = previous?.get(id);
    if (marker.kind === "aeronautics" && (!before || !same(before, marker))) return true;
  }
  for (const [id, marker] of previous ?? []) if (marker.kind === "aeronautics" && !next.has(id)) return true;
  return false;
}

/** Refreshes the controls, coverage summary and entity list. `scene` re-renders terrain too. */
function updatePanels(scene = true) {
  const dimension = currentDimension();
  updateViewMode(dimension);
  elements.fit.disabled = !dimension;
  elements["zoom-out"].disabled = !dimension;
  elements["zoom-in"].disabled = !dimension;
  updateCoverage(dimension);
  updateEntities(dimension);
  syncMapLayers();
  if (scene) invalidateMap();
  else invalidateOverlay();
}

/**
 * Whether the dimension has no overhead terrain to show: a ceiling dimension such as the Nether,
 * or one where players have been present for a while without any sampled surface.
 */
function surfaceUnavailable(id, dimension) {
  if (dimension.tiles.size || currentArchive() || currentDetail()?.tiles.size) return false;
  if (ceilingDimensions.has(id)) return true;
  const since = occupiedSince.get(id);
  return since !== undefined && performance.now() - since > noSurfaceDelay;
}

/** Summarizes terrain coverage in the footer and shows the centred message when there is nothing to see. */
function updateCoverage(dimension) {
  const archive = currentArchive();
  const detail = currentDetail();
  const liveCount = dimension?.tiles.size ?? 0;
  const explored = archive?.count;
  let archiveCount = explored ?? (dimension ? archive?.tiles.size ?? 0 : 0);
  let savedCount = 0;
  if (archiveCount && explored == null) for (const key of dimension.tiles.keys()) {
    if (archive.tiles.has(key)) archiveCount--;
  }
  if (dimension) for (const key of detail?.tiles.keys() ?? []) {
    if (dimension.tiles.has(key)) continue;
    savedCount++;
    if (explored == null && archive?.tiles.has(key)) archiveCount--;
  }
  elements["archive-key"].hidden = archiveCount === 0;
  if (archiveCount || savedCount) {
    const counts = [];
    if (liveCount) counts.push(formatNumber(liveCount) + " live");
    if (savedCount) counts.push(formatNumber(savedCount) + " saved detail");
    if (archiveCount) {
      const label = explored != null ? " explored chunk" : " archived chunk";
      counts.push(formatNumber(archiveCount) + label + (archiveCount === 1 ? "" : "s"));
    }
    setText(elements.coverage, counts.join(" · "));
    setMessage(elements, "", "");
  } else if (liveCount) {
    setText(elements.coverage, formatNumber(liveCount) + (liveCount === 1 ? " sampled chunk" : " sampled chunks"));
    setMessage(elements, "", "");
  } else if (state.mode === "3d" && dimension?.models.size) {
    setText(elements.coverage, "No terrain sampled");
    setMessage(elements, "", "");
  } else {
    const noSurface = !!dimension && surfaceUnavailable(state.dimension, dimension);
    setText(elements.coverage, !dimension ? "Waiting for terrain"
      : noSurface ? "No surface map for this dimension" : "No sampled chunks");
    // Leave visible markers uncovered; the footer explains the missing terrain.
    if (dimension && [...dimension.markers.values()].some(isVisible)) setMessage(elements, "", "");
    else if (noSurface) {
      setMessage(elements, "No surface map for this dimension",
        "Ceiling dimensions such as the Nether show markers without terrain.");
    } else {
      setMessage(elements, dimension ? "Waiting for terrain" : "No dimension samples yet",
        "Terrain appears as Observatory samples loaded chunks.");
    }
  }
}

function selectDimension(id) {
  if (state.dimension && state.dimension !== id && currentDimension()) {
    const { x, y, z, scale, azimuth, tilt } = state.camera;
    cameras.set(state.dimension, { x, y, z, scale, azimuth, tilt, overviewScale: state.overviewScale });
  }
  state.overviewScale = 0;
  state.cameraRestored = false;
  state.dimension = id;
  state.selected = null;
  state.selectedStructure = null;
  state.hovered = null;
  state.drawnMarkers.clear();
  state.drawnStructures.clear();
  state.firstFit = true;
  changeFollowing(false);
  updatePanels();
  const saved = id && cameras.get(id);
  if (saved && currentDimension()) restoreCamera(saved);
  else {
    fitMap();
    if (currentDimension() && !currentArchive()) atlasFeed.initialView = { ...state.camera, dimension: id };
  }
  syncAtlas();
}

/** Returns to a remembered or linked camera instead of fitting the map. */
function restoreCamera(saved) {
  cancelZoom();
  const { camera } = state;
  camera.x = saved.x;
  camera.z = saved.z;
  camera.scale = saved.scale;
  camera.y = Number.isFinite(saved.y) ? saved.y : referenceHeight(currentDimension());
  if (Number.isFinite(saved.azimuth)) manualView.azimuth = saved.azimuth;
  if (Number.isFinite(saved.tilt)) manualView.tilt = saved.tilt;
  if (state.preferredMode === "3d") Object.assign(camera, manualView);
  state.overviewScale = saved.overviewScale || overviewScaleOf(currentDimension());
  state.firstFit = false;
  state.cameraRestored = true;
  atlasFeed.initialView = null;
  updateViewMode(currentDimension());
  invalidateMap();
}

/** The overhead scale that fits everything known in the dimension, without moving the camera. */
function overviewScaleOf(dimension) {
  const bounds = dimension && mapBounds(dimension);
  return bounds && state.view.width && state.view.height ? fitCamera(state, bounds).overviewScale : 0;
}

/** Mirrors the view into the address fragment at most twice a second, so a reload returns to it. */
function scheduleViewUrl() {
  if (viewUrlTimer !== null || !state.dimension || session.denied) return;
  viewUrlTimer = setTimeout(() => {
    viewUrlTimer = null;
    if (!state.dimension || session.denied) return;
    const hash = viewFragment(location.hash, { dimension: state.dimension, camera: state.camera, mode: state.preferredMode });
    if (hash !== location.hash) history.replaceState(null, "", location.pathname + location.search + hash);
  }, 500);
}

function selectMarker(id, center) {
  const marker = markerById(id);
  if (!marker || !isVisible(marker)) return;
  cancelZoom();
  if (state.selected !== id) changeFollowing(false);
  state.selected = id;
  state.selectedStructure = null;
  if (center) {
    if (state.followOffset) state.followOffset = { x: 0, z: 0 };
    centerOn(displayMarker(marker));
  }
  updateEntities(currentDimension());
  if (marker.kind === "mob") revealSelection();
  // The 3D view draws the selected craft's flight path with the terrain.
  if (state.mode === "3d" && marker.kind === "aeronautics") invalidateMap();
  else invalidateOverlay();
}

function revealSelection() {
  elements["map-drawer"].open = true;
  elements.selection.scrollIntoView({ block: "nearest", inline: "nearest" });
}

function selectStructure(id) {
  if (!elements.structures.checked || !currentDiagnostics()?.structures.has(id)) return;
  cancelZoom();
  state.selected = null;
  state.selectedStructure = id;
  changeFollowing(false);
  updateEntities(currentDimension());
  revealSelection();
  invalidateOverlay();
}

function centerOn(position) {
  state.camera.x = position.x;
  if (Number.isFinite(position.y)) state.camera.y = position.y;
  state.camera.z = position.z;
  invalidateMap();
}

function terrainHeightAt(x, z, dimension = currentDimension()) {
  const key = Math.floor(x / 16) + "/" + Math.floor(z / 16);
  const tile = dimension?.tiles.get(key) ?? currentDetail()?.tiles.get(key);
  const height = tile?.heights?.[(Math.floor(z) - tile.z * 16) * 16 + Math.floor(x) - tile.x * 16];
  if (height !== undefined && height !== missingHeight) return height;
  const archive = currentArchive();
  let saved = archive?.tiles.get(key);
  let size = 1;
  if (!saved && archive?.previews) {
    size = archive.previewSize;
    const ix = Math.floor(x / (16 * size)) * size, iz = Math.floor(z / (16 * size)) * size;
    saved = (archive.index?.previews ?? archive.previews).get(ix + "/" + iz);
  }
  if (saved) {
    const spacing = size * 16 / archiveGrid;
    const ix = Math.floor((x - saved.x * 16) / spacing), iz = Math.floor((z - saved.z * 16) / spacing);
    const stored = saved.heights[iz * archiveGrid + ix];
    if (stored !== undefined && stored !== missingHeight) return stored;
  }
  return null;
}

function referenceHeight(dimension) {
  const { x, y, z } = state.camera;
  const surface = terrainHeightAt(x, z, dimension);
  if (surface !== null) return surface;
  const archive = currentArchive();
  if (Number.isFinite(dimension.lowest)) return (dimension.lowest + dimension.highest) / 2;
  const detail = currentDetail();
  if (Number.isFinite(detail?.lowest)) return (detail.lowest + detail.highest) / 2;
  if (archive) return (archive.lowest + archive.highest) / 2;
  const marker = [...dimension.markers.values()].find(isVisible);
  return marker?.y ?? y;
}

function fitMap() {
  const dimension = currentDimension();
  const archive = currentArchive();
  const detail = currentDetail();
  const { width, height } = state.view;
  if (!dimension || !width || !height) return;
  cancelZoom();
  changeFollowing(false);
  const bounds = mapBounds(dimension, detail, archive);
  if (!bounds) {
    centerOn(dimension.center);
    return;
  }
  const fitted = fitCamera(state, bounds);
  state.overviewScale = fitted.overviewScale;
  state.camera.scale = fitted.scale;
  state.firstFit = dimension.tiles.size === 0 && !detail?.tiles.size && !archive;
  state.cameraRestored = false;
  centerOn(fitted.center);
  updateViewMode(dimension);
}

/** World bounds of the dimension's terrain, explored overview and visible markers, or null when empty. */
function mapBounds(dimension, detail = currentDetail(), archive = currentArchive()) {
  const bounds = { x0: Infinity, y0: dimension.lowest, z0: Infinity, x1: -Infinity, y1: dimension.highest, z1: -Infinity };
  const include = (x, z, y) => {
    bounds.x0 = Math.min(bounds.x0, x);
    bounds.z0 = Math.min(bounds.z0, z);
    bounds.x1 = Math.max(bounds.x1, x);
    bounds.z1 = Math.max(bounds.z1, z);
    if (Number.isFinite(y)) {
      bounds.y0 = Math.min(bounds.y0, y);
      bounds.y1 = Math.max(bounds.y1, y);
    }
  };
  for (const tile of terrainTiles(dimension, detail).values()) {
    include(tile.x * 16, tile.z * 16, tile.lowest);
    include((tile.x + 1) * 16, (tile.z + 1) * 16, tile.highest);
  }
  if (archive) {
    include(archive.minX * 16, archive.minZ * 16, archive.lowest);
    include((archive.maxX + 1) * 16, (archive.maxZ + 1) * 16, archive.highest);
  }
  for (const marker of dimension.markers.values()) {
    if (isVisible(marker)) {
      const position = displayMarker(marker);
      include(position.x, position.z, position.y);
    }
  }
  return Number.isFinite(bounds.x0) ? bounds : null;
}

/**
 * How a moving craft needs to be redrawn: "scene" when the camera follows it or the 3D view shows
 * it, "overlay" when the overhead view shows it, or null when it is off screen.
 */
function craftAnimation(id, marker, dimension) {
  const followed = state.following && id === state.selected;
  if (followed) return "scene";
  const point = screenPoint(state, marker.x, marker.z, marker.y);
  const model = dimension?.models.get(marker.id);
  const margin = 24 + (model ? craftRadius(model) : 8) * state.camera.scale;
  const { width, height } = state.view;
  if (point.x < -margin || point.y < -margin || point.x > width + margin || point.y > height + margin) return null;
  return state.mode === "3d" ? "scene" : "overlay";
}

const craftRadii = new WeakMap();

/** An upper bound, in blocks, on a captured craft's distance from its pivot. */
function craftRadius(model) {
  let radius = craftRadii.get(model);
  if (radius !== undefined) return radius;
  let extent = 1;
  for (const [x, y, z, , u, v] of model.faces) {
    extent = Math.max(extent, Math.abs(x) + u, Math.abs(y) + v, Math.abs(z) + Math.max(u, v));
  }
  for (const [x, y, z] of model.blocks) extent = Math.max(extent, Math.abs(x) + 1, Math.abs(y) + 1, Math.abs(z) + 1);
  for (const [x, y, z] of model.details) extent = Math.max(extent, Math.abs(x) + 8, Math.abs(y) + 8, Math.abs(z) + 8);
  radius = Math.sqrt(3) * extent;
  craftRadii.set(model, radius);
  return radius;
}

/**
 * Requests a frame. With `scene`, terrain and 3D content re-render and markers are recomputed;
 * without it the frame only repaints the 2D canvas from what was last computed.
 */
function invalidateMap(scene = true) {
  state.sceneDirty ||= scene;
  if (!state.frame) state.frame = requestAnimationFrame(drawMap);
}

/** Requests a frame that recomputes markers and diagnostics without re-rendering 3D terrain. */
function invalidateOverlay() {
  state.overlayDirty = true;
  invalidateMap(false);
}

function drawMap(now) {
  state.frame = 0;
  const { width, height, pixelRatio } = state.view;
  if (!width || !height) return;
  // Terrain and 3D content re-render only for a scene change. Markers, diagnostics and craft
  // poses refresh the 2D overlay unless a followed or visible 3D craft moves.
  let sceneDirty = state.sceneDirty || zoom.active;
  const overlayDirty = sceneDirty || state.overlayDirty;
  state.sceneDirty = state.overlayDirty = false;
  context.setTransform(pixelRatio, 0, 0, pixelRatio, 0, 0);
  context.imageSmoothingEnabled = false;
  const dimension = currentDimension();
  if (overlayDirty) {
    updateDiagnosticsScope();
    const sample = currentDiagnostics();
    if (sample !== diagnostics.visible) {
      diagnostics.visible = sample;
      updateEntities(dimension);
    }
    state.drawnMarkers.clear();
    let animating = null;
    for (const [id, marker] of [...(dimension?.markers ?? []), ...(sample?.mobs ?? [])]) {
      if (!isVisible(marker)) continue;
      const shown = displayMarker(marker, now);
      state.drawnMarkers.set(id, shown);
      if (shown.moving && animating !== "scene") animating = craftAnimation(id, shown, dimension) ?? animating;
    }
    // Render the settled pose once more after a 3D craft stops between telemetry samples.
    if (animating === "scene" || state.animating === "scene") sceneDirty = true;
    state.animating = animating;
    if (animating) invalidateOverlay();
    if (worldReady && state.following && (state.mode === "3d" || state.followOffset)) {
      const marker = state.drawnMarkers.get(state.selected);
      if (marker) {
        const { x, y, z } = state.camera;
        followMarker(state, marker);
        if (x !== state.camera.x || y !== state.camera.y || z !== state.camera.z) sceneDirty = true;
      }
    }
  }
  if (sceneDirty) {
    if (zoom.advance(now)) invalidateMap();
    updateTerrainView(dimension);
  }
  const withOverheadTextures = state.mode === "2d" && state.camera.scale >= overheadTextureScale;
  if (overheadTextureActive !== withOverheadTextures) {
    overheadTextureActive = withOverheadTextures;
    syncMaterials();
  }
  const archive = currentArchive();
  const detail = currentDetail();
  const tiles = dimension ? terrainTiles(dimension, detail) : null;
  const trail = selectedTrail();
  const ships = [];
  const blendingOverhead = state.preferredMode === "explore" && state.exploreMix < 1;
  if (dimension && (sceneDirty || state.mode === "2d" || blendingOverhead)) {
    for (const marker of state.drawnMarkers.values()) {
      if (marker.kind !== "aeronautics") continue;
      const model = dimension.models.get(marker.id);
      ships.push({ id: marker.id, position: marker, orientation: marker.orientation, ...model });
    }
  }
  if (state.mode === "3d" && dimension) {
    try {
      if (sceneDirty) {
        const quality = terrainQuality[settings.terrain];
        reliefBuilding = false;
        relief.render({
          tiles, ships, trail, materials: materialFeed.table, refine: () => {
            reliefBuilding = true;
            invalidateMap();
          },
          archiveTiles: archive?.tiles, archivePreview: archive?.index?.previews ?? archive?.previews,
          archivePreviewSize: archive?.previewSize, focus: state.zoomFocus?.until >= now ? state.zoomFocus : null,
          surfaceStep: surfaceDetail() ? quality.surfaceStep : 1,
          camera: state.camera, view: { width, height, pixelRatio: pixelRatio * Number(settings.resolution) / 100 }
        });
      }
      context.clearRect(0, 0, width, height);
      overlay.atlasPoints(archive);
    } catch {
      disableRelief();
    }
  }
  const tilted = state.mode === "3d";
  elements["trajectory-key"].hidden = !trail.some(sample => !sample.breakBefore);
  compassNeedle.style.transform = "rotate(" + northAngle(state) + "rad)";
  let overheadHulls;
  if (!tilted || blendingOverhead) {
    context.save();
    context.globalAlpha = tilted ? 1 - state.exploreMix : 1;
    overheadBuilding = false;
    overheadTerrain.draw(context, { camera: state.camera, view: state.view, tiles, archive,
      materials: materialFeed.table, refine: () => {
        overheadBuilding = true;
        invalidateMap(false);
      } });
    overlay.trail(trail);
    overheadHulls = overheadShips.draw(context, ships, materialFeed.table, state.camera, state.view,
      () => invalidateMap(false));
    context.restore();
  }
  if (dimension) {
    const sample = diagnostics.visible;
    overlay.diagnostics(sample, { structures: elements.structures.checked, mobs: elements["mob-paths"].checked,
      faded: !!sample && diagnosticsStale(sample) });
    overlay.markers(dimension.models, overheadHulls, marker => markerAge(marker) !== null);
    updateCoordinates();
    const bar = scaleBar(state.camera.scale);
    setText(elements.scale, formatNumber(bar.blocks) + " blocks");
    elements.scale.style.width = bar.width + "px";
  } else {
    setText(elements.coords, "X —  Z —");
    setText(elements.scale, "");
  }
  if (sceneDirty) scheduleViewUrl();
  if (!tilted) reliefBuilding = false;
  if (tilted && !blendingOverhead) overheadBuilding = false;
  updateLoading();
}

/** Visible terrain pages that are wanted but have not arrived yet. */
function pendingPages(pages) {
  let count = 0;
  for (const scope of pages.scopes) if (!pages.pages.get(scope.query)?.tiles) count++;
  return count;
}

/** Shows how much visible detail is still loading or being built, and marks the map busy. */
function updateLoading() {
  const pending = pendingPages(detailFeed) + (wantsAtlas() ? pendingPages(atlasPages) : 0);
  const building = reliefBuilding || overheadBuilding;
  const busy = pending > 0 || building;
  elements.loading.hidden = !busy;
  if (busy) {
    setText(elements.loading, pending ? "Loading detail · " + formatNumber(pending) + (pending === 1 ? " area" : " areas")
      : "Building terrain…");
  }
  if (canvas.getAttribute("aria-busy") !== String(busy)) canvas.setAttribute("aria-busy", String(busy));
}

function updateCoordinates() {
  if (!currentDimension()) return;
  const position = state.pointer ? worldPoint(state, state.pointer.x, state.pointer.y) : state.camera;
  setText(elements.coords, coordinates(position.x, position.z));
}

function cancelZoom() {
  zoom.cancel();
}

function zoomAt(factor, x = state.view.width / 2, y = state.view.height / 2, immediate = false) {
  if (!currentDimension() || !state.view.width || !state.view.height || !(factor > 0)) return;
  if (!state.followOffset) changeFollowing(false);
  zoom.zoom(factor, x, y, immediate);
  state.firstFit = false;
  atlasFeed.initialView = null;
  invalidateMap();
}

function moveCamera(dx, dy) {
  cancelZoom();
  state.firstFit = false;
  atlasFeed.initialView = null;
  if (!state.followOffset) changeFollowing(false);
  const position = worldPoint(state, state.view.width / 2 + dx, state.view.height / 2 + dy);
  translateCamera(state, position.x - state.camera.x, position.z - state.camera.z);
  invalidateMap();
}

function hoverAt(point) {
  const hovered = point ? nearestMarker(point) ?? nearestStructure(point) : null;
  if (hovered === state.hovered) return;
  state.hovered = hovered;
  canvas.classList.toggle("over-marker", !!hovered);
  invalidateMap(false);
}

function nearestMarker(point) {
  return overlay.nearestMarker(point, elements.airships.checked);
}

function nearestStructure(point) {
  return elements.structures.checked && currentDiagnostics() ? overlay.nearestStructure(point) : null;
}

function selectAt(point) {
  const marker = nearestMarker(point);
  if (marker) selectMarker(marker, false);
  else {
    const structure = nearestStructure(point);
    if (structure) selectStructure(structure);
  }
}

function rotateCamera(turn, tilt = 0) {
  if (state.mode !== "3d") return;
  cancelZoom();
  state.firstFit = false;
  atlasFeed.initialView = null;
  const followPoint = followedShipPoint(state);
  const explore = state.preferredMode === "explore";
  manualView.azimuth = (state.camera.azimuth + turn) % (Math.PI * 2);
  manualView.tilt = Math.max(minimumTilt, Math.min(maximumTilt, state.camera.tilt + tilt));
  Object.assign(state.camera, manualView);
  if (explore) {
    saveViewMode("3d");
    updateViewMode(currentDimension(), true);
  }
  showCameraAngle(elements, state.camera.tilt);
  if (followPoint) restoreFollowPoint(state, followPoint);
  invalidateMap();
}

new ResizeObserver(() => {
  const { width, height } = canvas.getBoundingClientRect();
  const pixelRatio = Math.min(window.devicePixelRatio || 1, 2);
  state.view = { width, height, pixelRatio };
  canvas.width = Math.round(width * pixelRatio);
  canvas.height = Math.round(height * pixelRatio);
  if (state.firstFit) fitMap();
  invalidateMap();
}).observe(elements.viewport);

bindCameraInput(canvas, {
  enabled: () => !!currentDimension(),
  tilted: () => state.mode === "3d",
  interrupt: cancelZoom,
  pan: moveCamera,
  zoom: zoomAt,
  rotate: rotateCamera,
  fit: fitMap,
  // Escape leaves the drawer holding focus, then stops following, then closes an open drawer.
  escape: () => {
    if (closeDrawer(elements, false)) return true;
    if (state.following) {
      changeFollowing(false);
      return true;
    }
    return closeDrawer(elements, true);
  },
  pointer: point => {
    state.pointer = point;
    updateCoordinates();
  },
  hover: hoverAt,
  tap: selectAt
});
elements.relief.addEventListener("webglcontextlost", event => {
  // Let the browser restore the context after a GPU reset; the overhead map stands in meanwhile.
  event.preventDefault();
  reliefLost = true;
  disableRelief();
});
elements.relief.addEventListener("webglcontextrestored", () => {
  reliefLost = reliefUnavailable = false;
  updatePanels();
});

elements.dimension.addEventListener("change", () => selectDimension(elements.dimension.value));
elements["view-explore"].addEventListener("click", () => selectViewMode("explore"));
elements["view-2d"].addEventListener("click", () => selectViewMode("2d"));
elements["view-3d"].addEventListener("click", () => selectViewMode("3d"));
elements.fit.addEventListener("click", fitMap);
elements["rotate-left"].addEventListener("click", () => rotateCamera(-Math.PI / 4));
elements["rotate-right"].addEventListener("click", () => rotateCamera(Math.PI / 4));
elements["camera-angle"].addEventListener("change", event => {
  const degrees = Number(event.target.value);
  if (state.mode !== "3d" || !tiltPresets.includes(degrees)) return;
  rotateCamera(0, degrees * radiansPerDegree - state.camera.tilt);
});
elements["zoom-out"].addEventListener("click", () => zoomAt(1 / 1.45));
elements["zoom-in"].addEventListener("click", () => zoomAt(1.45));
bindSettings(elements, () => settings, applySettings);
for (const input of Object.values(layerInputs)) input.addEventListener("change", () => saveLayers(layerInputs));
elements.players.addEventListener("change", () => updatePanels());
elements.airships.addEventListener("change", () => updatePanels());
for (const layer of [elements["mob-paths"], elements.structures]) {
  layer.addEventListener("change", () => {
    updateDiagnosticsScope();
    updateEntities(currentDimension());
    invalidateOverlay();
  });
}
elements.follow.addEventListener("click", () => {
  const marker = currentMarker();
  if (!marker) return;
  changeFollowing(!state.following, marker);
  if (state.following) centerOn(marker);
});

document.addEventListener("visibilitychange", () => {
  if (document.hidden) {
    cancelZoom();
    session.stop();
    atlasPages.loading = null;
  } else feeds.markers.schedule(0);
  syncMapLayers();
  syncTelemetry();
  syncMaterials();
  syncAtlas();
  updateDetailScope();
  scheduleDetailHandoff();
  updateDiagnosticsScope();
  invalidateMap();
});

window.addEventListener("hashchange", () => {
  const fragment = new URLSearchParams(location.hash.slice(1));
  if (fragment.has("key") || fragment.has("manage")) location.reload();
});

elements["map-drawer"].open = matchMedia("(min-width: 781px) and (min-height: 500px)").matches;
showSettings(elements, settings);
updateViewMode(null);

if (key) feeds.markers.schedule(0);
else {
  setStatus(elements, "denied", "Access link required");
  setMessage(elements, "Open an Observatory map link", "The map link from Minecraft grants access to this tab.");
}
