import { ReliefRenderer, project3D, unproject3D } from "/relief.js";
import { TopAirshipRenderer } from "/airship-top.js";
import { OverheadTerrainRenderer } from "/overhead.js";
import {
  archiveGrid, archivePageSize, detailPage, detailPageSide, detailRadius, indexedPages, maximumChunkCoordinate,
  maximumDetailTiles, maximumShips, missingHeight, readArchive, readAtlasIndex, readAtlasPage, readDiagnostics,
  readDimension, readMaterialTable, readTelemetry, readTiles, readTrajectory, sameList, terrainMetadata, uuid,
  validDetailIndex, validDetailPage, validMapFrame
} from "/protocol.js";

const elements = Object.fromEntries([
  "map", "viewport", "connection", "updated", "dimension", "fit", "zoom-out", "zoom-in",
  "empty", "empty-title", "empty-detail", "coords", "scale", "coverage", "players", "airships",
  "integration", "entities", "count", "entity-empty", "selection", "selected-name",
  "selected-position", "selected-model", "follow", "relief", "view-explore", "view-2d", "view-3d", "rotate",
  "rotate-left", "rotate-right", "camera-angle", "automatic-camera-angle", "custom-camera-angle", "map-help", "trajectory-key", "material-key",
  "archive-key", "map-drawer", "mob-paths", "structures", "diagnostics-status", "selected-diagnostic",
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
const settingsStorage = "observatory.map.settings";
const viewStorage = "observatory.map.view";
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
const mobColor = "#b9a4ff";
const structureColor = "#85c9ff";
const maximumArchiveBytes = 2 * 1024 * 1024;
const archivePagePixels = 96;
const maximumArchivePages = 16;
const maximumSnapshotGap = 12000;
const maximumLiveDelay = 2250;
const radiansPerDegree = Math.PI / 180;
const tiltPresets = [18, 35, 54, 72];
const defaultTilt = 54 * radiansPerDegree;
const minimumTilt = 12 * radiansPerDegree;
const maximumTilt = 82 * radiansPerDegree;
const overheadTilt = Math.PI / 2;
const exploreCloseTilt = 27 * radiansPerDegree;
const zoomSettleMillis = 240;
const zoomFocusMillis = 760;
const maximumAirshipNameLength = 48;
const compassNeedle = document.querySelector(".compass i");
const minimumScale = 0.0000001;
const maximumScale = 32;
const number = new Intl.NumberFormat();
const clock = new Intl.DateTimeFormat(undefined, { timeStyle: "medium" });
const knownDimensions = new Map([
  ["minecraft:overworld", "Overworld"],
  ["minecraft:the_nether", "The Nether"],
  ["minecraft:the_end", "The End"]
]);
const terrainQuality = {
  economy: { detailScale: .8, reliefScale: 1.6, surfaceStep: 4, surfacePages: 8, reliefPages: 4, archivePages: 6 },
  standard: { detailScale: .5, reliefScale: 1, surfaceStep: 2, surfacePages: 24, reliefPages: 8, archivePages: 12 },
  full: { detailScale: .4, reliefScale: .75, surfaceStep: 2, surfacePages: 24, reliefPages: 12, archivePages: 12 }
};
const updateRates = {
  standard: { markers: pollInterval, terrain: 3500, models: 7000, telemetry: 250, trajectory: 1000 },
  reduced: { markers: 5000, terrain: 7000, models: 14000, telemetry: 500, trajectory: 2500 }
};
const presets = {
  balanced: { terrain: "standard", resolution: "100", updates: "standard" },
  performance: { terrain: "economy", resolution: "75", updates: "reduced" },
  fidelity: { terrain: "full", resolution: "100", updates: "standard" }
};
const presetsEntries = Object.entries(presets);
const resolutionOptions = ["50", "75", "100"];
const reducedMotion = matchMedia("(prefers-reduced-motion: reduce)");
let settings = readSettings();

const state = {
  dimensions: new Map(), dimension: null, selected: null, selectedStructure: null, following: false, followOffset: null, rows: new Map(),
  camera: { x: 0, y: 0, z: 0, scale: 4, azimuth: Math.PI * .25, tilt: defaultTilt },
  view: { width: 0, height: 0, pixelRatio: 1 },
  pointer: null, drag: null, hovered: null, frame: 0, sceneDirty: true, firstFit: true,
  mapSampledAt: null, mode: "2d", preferredMode: readViewMode(), overviewScale: 0, exploreMix: 0,
  zoomFocus: null, drawnMarkers: new Map(), drawnStructures: new Map()
};
const manualView = { azimuth: Math.PI / 4, tilt: defaultTilt };
let viewPresentation = "";
let appliedPreference = null;
let zoomMotion = null;
const live = {
  current: null, previous: null, trail: null, requestedTrail: null, timer: null, request: null, available: true
};
const terrainFeed = { part: "terrain", etag: null, timer: null, request: null };
const modelFeed = { part: "models", etag: null, timer: null, request: null };
const materialFeed = { table: null, source: null, query: "", etag: null, etagQuery: null,
  timer: null, nextAt: 0, request: null, available: true };
const atlasFeed = { dimensions: new Map(), etag: null, source: null, timer: null, request: null,
  available: true, paged: true, dimension: null, index: null, loaded: false, initialView: null };
const atlasPages = { scopes: [], pages: new Map(), visible: null, revision: 0, timer: null, nextAt: 0, request: null, loading: null };
const detailIndex = { sample: null, dimension: null, timer: null, request: null, available: true };
const detailFeed = { scopes: [], pages: new Map(), recent: new Map(), visible: null,
  coverage: null, revision: 0, timer: null, nextAt: 0, request: null, loading: null, handoff: null,
  available: true, surfaceAvailable: true, tier: "overview", tierDimension: null };
const diagnostics = { scope: null, sample: null, visible: null, timer: null, request: null, unavailable: false, delayed: false };
const renameEditor = { id: null, request: null, feedback: null, names: new Map() };
let relief = null;
let reliefUnavailable = false;
let tileView = null;
let overheadTextureActive = false;
let terrainPlan = null;
let splitMap = true;
let mapEtag = null;

const access = readAccessKeys();
const key = access.key;
let manageKey = access.manage;
let pollTimer;
let request;
let denied = false;
let worldReady = false;
let worldRun = null;

function readSettings() {
  try {
    const saved = JSON.parse(localStorage.getItem(settingsStorage));
    if (Object.hasOwn(terrainQuality, saved?.terrain) && resolutionOptions.includes(saved.resolution)
        && Object.hasOwn(updateRates, saved.updates)) return saved;
  } catch {
    // The current tab can still apply view settings when storage is disabled.
  }
  return presets.balanced;
}

function readViewMode() {
  try {
    const mode = localStorage.getItem(viewStorage);
    if (mode === "2d" || mode === "3d") return mode;
  } catch {
    // The current tab can still choose a view when storage is disabled.
  }
  return "explore";
}

function showSettings() {
  elements["terrain-quality"].value = settings.terrain;
  elements["render-resolution"].value = settings.resolution;
  elements["live-updates"].value = settings.updates;
  elements["quality-preset"].value = presetsEntries.find(([, preset]) => preset.terrain === settings.terrain
    && preset.resolution === settings.resolution && preset.updates === settings.updates)?.[0] ?? "custom";
}

function applySettings(next) {
  const changedRates = settings.updates !== next.updates;
  settings = next;
  try {
    localStorage.setItem(settingsStorage, JSON.stringify(next));
  } catch {
    // Settings remain active for this tab.
  }
  showSettings();
  if (changedRates) {
    clearTimeout(pollTimer);
    for (const feed of [terrainFeed, modelFeed, live]) {
      clearTimeout(feed.timer);
      feed.timer = null;
    }
    if (!request) poll();
    syncMapLayers();
    syncTelemetry();
  }
  invalidateMap();
}

function readAccessKeys() {
  const fragment = new URLSearchParams(location.hash.slice(1));
  if (fragment.has("key") || fragment.has("manage")) {
    history.replaceState(null, "", location.pathname + location.search);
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

function setText(element, value) {
  if (element.textContent !== value) element.textContent = value;
}

function setStatus(status, label) {
  elements.connection.dataset.state = status;
  setText(elements.connection, label);
}

function setMessage(title, detail) {
  setText(elements["empty-title"], title);
  setText(elements["empty-detail"], detail);
  elements.empty.hidden = !title;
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

function dimensionLabel(id) {
  return knownDimensions.get(id) ?? id;
}

function updateDimensions() {
  const ids = [...state.dimensions.keys()];
  const existing = [...elements.dimension.options].map(option => option.value);
  if (ids.length !== existing.length || ids.some((id, index) => id !== existing[index])) {
    elements.dimension.replaceChildren();
    if (ids.length === 0) elements.dimension.add(new Option("No dimensions sampled", ""));
    for (const id of ids) elements.dimension.add(new Option(dimensionLabel(id), id));
  }
  if (state.dimension) elements.dimension.value = state.dimension;
  elements.dimension.disabled = ids.length === 0;
}

function updateIntegration(integrations) {
  const reported = Array.isArray(integrations) ? integrations.find(item => item?.id === "aeronautics") : null;
  const descriptions = new Map([
    ["available", "Airship tracking available"],
    ["missing", "Create Aeronautics is absent"],
    ["unavailable", "Airship telemetry unavailable"]
  ]);
  const description = descriptions.get(reported?.status);
  elements.integration.hidden = !description;
  setText(elements.integration, description ?? "");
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

function updateSampleTime(timestamp) {
  if (!Number.isFinite(timestamp)) return;
  const sampledAt = new Date(timestamp);
  if (!Number.isFinite(sampledAt.getTime())) return;
  state.mapSampledAt = timestamp;
  elements.updated.dateTime = sampledAt.toISOString();
  elements.updated.title = sampledAt.toLocaleString();
  elements.updated.hidden = false;
  setText(elements.updated, "Updated " + clock.format(sampledAt));
  const stale = Date.now() - timestamp > 12000;
  setStatus(stale ? "offline" : "live", stale ? "Sample delayed" : "Live");
}

function receiveSnapshot(data, run, part = "all", sampledAt = data?.sampledAt) {
  if (!validMapFrame(data)) throw new Error("Unsupported map response");
  if (state.mapSampledAt !== null && (!worldReady || run && worldRun && run !== worldRun)) {
    resetWorldFeeds();
  }
  worldReady = true;
  worldRun = run;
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
  state.dimensions = next;
  updateSampleTime(sampledAt);
  const preferred = next.has("minecraft:overworld") ? "minecraft:overworld" : next.keys().next().value;
  if (!next.has(state.dimension)) {
    selectDimension(preferred ?? null);
  } else {
    updatePanels();
    if (state.firstFit && (currentDimension().tiles.size || currentArchive())) fitMap();
    else if (state.following && !state.followOffset) {
      const marker = currentMarker();
      if (marker) centerOn(marker);
    }
  }
  updateDimensions();
  updateIntegration(data.integrations);
  if (!atlasFeed.loaded && !atlasFeed.initialView && currentDimension()) {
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

function syncMapLayers() {
  const active = splitMap && worldReady && !denied && !document.hidden;
  const wantsModels = active && elements.airships.checked
    && [...(currentDimension()?.markers.values() ?? [])].some(marker => marker.kind === "aeronautics");
  if (!active) stopFeed(terrainFeed);
  else scheduleMapLayer(terrainFeed, 0);
  if (!wantsModels) stopFeed(modelFeed);
  else scheduleMapLayer(modelFeed, 180);
}

function scheduleMapLayer(feed, delay) {
  if (!feed.request && feed.timer === null) feed.timer = setTimeout(() => pollMapLayer(feed), delay);
}

function useCombinedMap() {
  splitMap = false;
  mapEtag = null;
  syncMapLayers();
}

async function pollMapLayer(feed) {
  feed.timer = null;
  if (!splitMap || !worldReady || denied || document.hidden || feed.request) return;
  const controller = new AbortController();
  feed.request = controller;
  const timeout = setTimeout(() => controller.abort(), 10000);
  try {
    const response = await fetchLocal("/api/v1/map?part=" + feed.part, controller.signal, feed.etag);
    if (feed.request !== controller) return;
    if (response.status === 401 || response.status === 403) return loseAccess();
    if (response.status === 404) {
      useCombinedMap();
      clearTimeout(pollTimer);
      if (!request) poll();
      return;
    }
    if (!response.ok || response.headers.get("X-Observatory-Run") !== worldRun) return;
    const data = await response.json();
    if (feed.request !== controller) return;
    receiveMapLayer(data, feed.part);
    feed.etag = response.headers.get("ETag");
  } catch {
    // The marker feed owns reconnects and cached terrain stays available.
  } finally {
    clearTimeout(timeout);
    if (feed.request === controller) {
      feed.request = null;
      scheduleMapLayer(feed, updateRates[settings.updates][feed.part]);
    }
  }
}

function resetWorldFeeds() {
  cancelZoom();
  for (const feed of [live, materialFeed, atlasFeed, detailIndex]) {
    stopFeed(feed);
    feed.available = true;
  }
  stopTerrainPage(atlasPages);
  stopTerrainPage(detailFeed);
  detailFeed.available = true;
  for (const feed of [terrainFeed, modelFeed]) {
    stopFeed(feed);
    feed.etag = null;
  }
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
  renameEditor.names.clear();
  stopFeed(diagnostics);
  diagnostics.scope = diagnostics.sample = null;
  diagnostics.unavailable = diagnostics.delayed = false;
}

function waitForWorld(starting) {
  cancelZoom();
  mapEtag = null;
  if (worldReady) {
    worldReady = false;
    syncMapLayers();
    updateAirshipEditor(selectedShip());
    syncTelemetry();
    syncMaterials();
    syncAtlas();
    stopTerrainPage(atlasPages);
    updateDetailScope();
    updateDiagnosticsScope();
    invalidateMap();
  }
  setStatus(starting ? "pending" : "offline", starting ? "World starting" : "Reconnecting");
  if (!state.dimensions.size) {
    setMessage("Waiting for Observatory", "The map will reconnect automatically when the world is ready.");
  }
}

async function poll() {
  if (!key || denied || request || document.hidden) return;
  const controller = new AbortController();
  request = controller;
  const timeout = setTimeout(() => controller.abort(), 10000);
  let retryNow = false;
  try {
    const requestedSplit = splitMap;
    const response = await fetchLocal(requestedSplit ? "/api/v1/map?part=markers" : "/api/v1/map",
      controller.signal, mapEtag);
    if (request !== controller || document.hidden) return;
    if (response.status === 401 || response.status === 403) {
      loseAccess();
      return;
    }
    if (response.status === 503) {
      waitForWorld(true);
      return;
    }
    if (requestedSplit && response.status === 404) {
      useCombinedMap();
      retryNow = true;
      return;
    }
    const run = response.headers.get("X-Observatory-Run");
    if (response.status === 304) {
      if (!worldReady || run !== worldRun) {
        mapEtag = null;
        retryNow = true;
      } else {
        const sampledAt = response.headers.get("X-Observatory-Sampled-At");
        if (sampledAt) updateSampleTime(Number(sampledAt));
      }
      return;
    }
    if (!response.ok) throw new Error("Map request failed");
    const data = await response.json();
    if (request === controller && !denied && !document.hidden) {
      const combinedPayload = requestedSplit && validMapFrame(data)
        && data.dimensions.some(entry => entry?.tiles?.length || entry?.airshipModels?.length);
      if (combinedPayload) useCombinedMap();
      if (requestedSplit && !splitMap && !combinedPayload) {
        retryNow = true;
        return;
      }
      const sampledAt = Number(response.headers.get("X-Observatory-Sampled-At"));
      receiveSnapshot(data, run, splitMap ? "markers" : "all",
        Number.isFinite(sampledAt) && sampledAt > 0 ? sampledAt : data.sampledAt);
      mapEtag = response.headers.get("ETag");
    }
  } catch {
    if (request === controller && !denied && !document.hidden) waitForWorld(false);
  } finally {
    clearTimeout(timeout);
    if (request === controller) {
      request = null;
      if (!denied && !document.hidden) pollTimer = setTimeout(poll, retryNow ? 0 : updateRates[settings.updates].markers);
    }
  }
}

function fetchLocal(path, signal, etag = null) {
  const headers = { Authorization: "Bearer " + key, Accept: "application/json" };
  if (etag) headers["If-None-Match"] = etag;
  return fetch(path, {
    headers,
    redirect: "error", cache: "no-store", referrerPolicy: "no-referrer", credentials: "omit", signal
  });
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
  if (layers && key && !denied) {
    const sample = currentDiagnostics();
    if (!worldReady) message = sample ? "Reconnecting · showing last sample" : "Waiting for world data…";
    else if (diagnostics.unavailable) message = "Diagnostics unavailable on this server.";
    else if (!state.dimension) message = "Waiting for world data…";
    else if (state.camera.scale < diagnosticsMinScale) message = "Zoom in to see nearby diagnostics.";
    else if (sample && Date.now() - sample.sampledAt > diagnosticsMaxAge) {
      message = "Diagnostics delayed · showing last sample";
    } else if (diagnostics.delayed) {
      message = sample ? "Reconnecting · showing last sample" : "Diagnostics temporarily unavailable. Retrying…";
    } else if (!sample || sample.scope !== diagnostics.scope?.key) message = "Sampling nearby diagnostics…";
    else {
      const summaries = [];
      if (layers.includes("mobs")) {
        const count = sample.mobs.size;
        summaries.push(number.format(count) + (sample.mobsTruncated ? "+" : "") + (count === 1 ? " mob" : " mobs"));
      }
      if (layers.includes("structures")) {
        const count = sample.structures.size;
        if (count || sample.structuresComplete) {
          summaries.push(number.format(count) + (count === 1 ? " structure" : " structures"));
        }
        if (!sample.structuresComplete || sample.structureNote) {
          summaries.push(sample.structureNote || "Structure coverage is partial");
        }
      }
      message = summaries.join(" · ");
    }
  }
  status.hidden = !message;
  setText(status, message);
}

function stopFeed(feed) {
  clearTimeout(feed.timer);
  feed.timer = null;
  feed.request?.abort();
  feed.request = null;
}

function stopTerrainPage(feed) {
  stopFeed(feed);
  feed.loading = null;
}

function updateDiagnosticsScope() {
  const layers = diagnosticsLayers();
  const { x: cameraX, z: cameraZ, scale } = state.camera;
  const coordinate = value => Math.max(-29_999_936, Math.min(29_999_936, Math.round(value / diagnosticsCell) * diagnosticsCell));
  const x = coordinate(cameraX), z = coordinate(cameraZ);
  const scope = layers && worldReady && !denied && !diagnostics.unavailable && !document.hidden && state.dimension
      && scale >= diagnosticsMinScale ? { dimension: state.dimension, x, z, layers } : null;
  if (scope) scope.key = [scope.dimension, x, z, layers].join("/");
  if (scope?.key !== diagnostics.scope?.key) {
    stopFeed(diagnostics);
    diagnostics.scope = scope;
    diagnostics.delayed = false;
    if (scope) diagnostics.timer = setTimeout(pollDiagnostics, 180);
  }
  if (!layers || denied) diagnostics.sample = null;
  updateDiagnosticsStatus();
}

async function pollDiagnostics() {
  diagnostics.timer = null;
  const scope = diagnostics.scope;
  if (!scope || document.hidden || denied) return;
  const controller = new AbortController();
  diagnostics.request = controller;
  const timeout = setTimeout(() => controller.abort(), 5000);
  try {
    const { dimension, x, z, layers } = scope;
    const query = new URLSearchParams({ dimension, x, z, layers });
    const response = await fetchLocal("/api/v1/diagnostics?" + query, controller.signal);
    if (diagnostics.request !== controller) return;
    if ([401, 403, 404, 405].includes(response.status)) {
      diagnostics.unavailable = true;
      diagnostics.sample = null;
      return;
    }
    if (response.status === 202 || response.status === 503) return;
    if (!response.ok) throw new Error("Diagnostics request failed");
    const sample = readDiagnostics(await response.json(), scope);
    if (diagnostics.request !== controller) return;
    diagnostics.sample = sample;
    diagnostics.delayed = false;
    const marker = currentMarker();
    if (state.following && marker?.kind === "mob") centerOn(marker);
  } catch {
    if (diagnostics.request === controller) diagnostics.delayed = true;
  } finally {
    clearTimeout(timeout);
    if (diagnostics.request === controller) {
      diagnostics.request = null;
      if (!diagnostics.unavailable) diagnostics.timer = setTimeout(pollDiagnostics, diagnosticsInterval);
      invalidateMap();
    }
  }
}

function wantsAtlas() {
  return atlasFeed.available && worldReady && !denied && !document.hidden && !!state.dimension;
}

function syncAtlas(delay = 0) {
  if (atlasFeed.paged && atlasFeed.dimension !== state.dimension) {
    stopFeed(atlasFeed);
    atlasFeed.dimension = state.dimension;
  }
  if (!wantsAtlas()) {
    stopFeed(atlasFeed);
  } else if (atlasFeed.timer === null && !atlasFeed.request) {
    atlasFeed.timer = setTimeout(pollAtlas, delay);
  }
}

async function pollAtlas() {
  atlasFeed.timer = null;
  if (!wantsAtlas() || atlasFeed.request) return;
  const controller = new AbortController();
  atlasFeed.request = controller;
  const timeout = setTimeout(() => controller.abort(), 10000);
  const dimension = atlasFeed.dimension;
  const index = atlasFeed.index?.dimension === dimension ? atlasFeed.index : null;
  const paged = atlasFeed.paged;
  let delay = atlasInterval;
  try {
    const target = paged ? "/api/v1/atlas-index?" + new URLSearchParams({ dimension }) : "/api/v1/atlas";
    const response = await fetchLocal(target, controller.signal, paged ? index?.etag : atlasFeed.etag);
    if (atlasFeed.request !== controller) return;
    if (response.status === 401 || response.status === 403) return loseAccess();
    if (response.status === 404) {
      if (paged) {
        atlasFeed.paged = false;
        delay = 0;
      } else atlasFeed.available = false;
    }
    if (response.status === 503) delay = pollInterval;
    if (!response.ok) return; // Includes an unchanged 304 response and a temporary 503 while loading.
    const source = await response.text();
    if (atlasFeed.request !== controller || !wantsAtlas() || source.length > maximumArchiveBytes) return;
    const etag = response.headers.get("ETag");
    if (paged) {
      const next = readAtlasIndex(JSON.parse(source), dimension, index, etag);
      if (!next) return;
      atlasFeed.index = next;
    } else {
      if (source === atlasFeed.source) {
        atlasFeed.etag = etag;
        return;
      }
      const dimensions = readArchive(JSON.parse(source), atlasFeed.dimensions);
      if (!dimensions) return;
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
  } catch {
    // Recent terrain stays usable when the optional archive is unavailable.
  } finally {
    clearTimeout(timeout);
    if (atlasFeed.request === controller) {
      atlasFeed.request = null;
      syncAtlas(delay);
    }
  }
}

function visibleAtlasScopes(index, projection) {
  if (state.camera.scale * archivePageSize * 16 < archivePagePixels) return [];
  const candidates = [];
  const append = (x, z, tile) => {
    const distance = projection(x, z, archivePageSize, tile.lowest, tile.highest, 48);
    if (Number.isFinite(distance)) candidates.push({ x, z, distance });
  };
  if (index.previewSize === archivePageSize) {
    const { minX, minZ, maxX, maxZ } = viewportPages(archivePageSize, index.lowest, index.highest, 48);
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

function viewportPages(side, lowest, highest, margin) {
  const { camera, view } = state;
  const tilted = state.mode === "3d";
  const cosine = tilted ? Math.abs(Math.cos(camera.azimuth)) : 1;
  const sine = tilted ? Math.abs(Math.sin(camera.azimuth)) : 0;
  const halfWidth = (view.width / 2 + margin) / camera.scale;
  const halfHeight = (view.height / 2 + margin) / camera.scale;
  const elevation = Math.max(Math.abs(camera.y - lowest), Math.abs(highest - camera.y));
  const depth = tilted ? (halfHeight + elevation * Math.cos(camera.tilt)) / Math.sin(camera.tilt) : halfHeight;
  // Include a boundary page even if only one of its corners is within the projected view.
  const limitX = cosine * halfWidth + sine * depth + side * 16;
  const limitZ = sine * halfWidth + cosine * depth + side * 16;
  const page = value => Math.floor(value / (16 * side)) * side;
  return { minX: page(camera.x - limitX), maxX: page(camera.x + limitX),
    minZ: page(camera.z - limitZ), maxZ: page(camera.z + limitZ) };
}

function updateAtlasScope(projection) {
  const index = atlasFeed.paged && atlasFeed.index?.dimension === state.dimension ? atlasFeed.index : null;
  const scopes = index?.count ? visibleAtlasScopes(index, projection) : [];
  atlasPages.scopes = scopes;
  if (!scopes.length || !wantsAtlas()) stopTerrainPage(atlasPages);
  else {
    cancelDistantPage(atlasPages, projection, archivePageSize, index.lowest, index.highest);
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
  queuePoll(atlasPages, pollAtlasPage, Math.max(20, next - performance.now()));
}

async function pollAtlasPage() {
  atlasPages.timer = null;
  if (!wantsAtlas() || !atlasFeed.paged) return;
  const now = performance.now();
  const scope = nextTerrainPage(atlasPages, candidate => atlasPages.pages.get(candidate.query)?.retryAt ?? 0, now);
  if (!scope) return scheduleAtlasPages();
  const previous = atlasPages.pages.get(scope.query);
  const controller = new AbortController();
  atlasPages.request = controller;
  atlasPages.loading = scope;
  const timeout = setTimeout(() => controller.abort(), 5000);
  let page = previous ?? scope;
  let delay = pollInterval;
  try {
    const response = await fetchLocal("/api/v1/atlas-region" + scope.query, controller.signal, previous?.etag);
    if (atlasPages.request !== controller) return;
    if (response.status === 401 || response.status === 403) return loseAccess();
    if (response.status === 304 || response.status === 404) delay = atlasInterval;
    if (!response.ok) return;
    const source = await response.text();
    if (atlasPages.request !== controller || source.length > maximumArchiveBytes) return;
    page = readAtlasPage(JSON.parse(source), scope, previous, response.headers.get("ETag")) ?? page;
    delay = atlasInterval;
  } catch {
    // Keep loaded regions and use the broader preview while new regions arrive.
  } finally {
    clearTimeout(timeout);
    if (atlasPages.request === controller) {
      atlasPages.request = null;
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
    }
  }
}

function queuePoll(feed, poller, delay) {
  const at = performance.now() + delay;
  if (feed.request || feed.timer !== null && feed.nextAt <= at) return;
  clearTimeout(feed.timer);
  feed.nextAt = at;
  feed.timer = setTimeout(poller, delay);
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
    worldReady, denied, document.hidden, surface, enabled, focus?.x, focus?.y];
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
  const { camera, view } = state;
  const tilted = state.mode === "3d";
  const cosine = tilted ? Math.cos(camera.azimuth) : 1;
  const sine = tilted ? Math.sin(camera.azimuth) : 0;
  const down = tilted ? Math.sin(camera.tilt) : 1;
  const vertical = tilted ? Math.cos(camera.tilt) : 0;
  const focusX = focus ? focus.x - view.width / 2 : 0;
  const focusY = focus ? focus.y - view.height / 2 : 0;
  const viewportPenalty = Math.hypot(view.width, view.height);
  return (x, z, side, lowest, highest, margin) => {
    const half = side * 8;
    const dx = x * 16 + half - camera.x, dz = z * 16 + half - camera.z;
    const dy = (highest + lowest) / 2 - camera.y;
    const sx = (cosine * dx + sine * dz) * camera.scale;
    const sy = (down * (cosine * dz - sine * dx) - vertical * dy) * camera.scale;
    const extent = half * (Math.abs(cosine) + Math.abs(sine));
    const xRadius = extent * camera.scale;
    const yRadius = (extent * down + (highest - lowest) / 2 * vertical) * camera.scale;
    const fringe = Math.max(Math.abs(sx) - view.width / 2 - xRadius, Math.abs(sy) - view.height / 2 - yRadius);
    if (fringe > margin) return Infinity;
    const dxToFocus = Math.abs(sx - focusX), dyToFocus = Math.abs(sy - focusY);
    const distanceToPage = Math.hypot(Math.max(0, dxToFocus - xRadius), Math.max(0, dyToFocus - yRadius));
    return (fringe > 0 ? viewportPenalty : 0) + distanceToPage + Math.hypot(dxToFocus, dyToFocus) * .1;
  };
}

function cancelDistantPage(feed, projection, side, lowest, highest, centered = false) {
  const page = feed.loading;
  const offset = centered ? side / 2 : 0;
  if (feed.request && page && (page.dimension !== state.dimension
      || !Number.isFinite(projection(page.x - offset, page.z - offset, side, lowest, highest, 160)))) {
    stopTerrainPage(feed);
  }
}

function updateDetailIndex(dimension) {
  if (dimension !== detailIndex.dimension) {
    stopFeed(detailIndex);
    detailIndex.dimension = dimension;
  }
  if (dimension && detailIndex.available && !detailIndex.request && detailIndex.timer === null) {
    detailIndex.timer = setTimeout(pollDetailIndex, 0);
  }
}

async function pollDetailIndex() {
  detailIndex.timer = null;
  const dimension = detailIndex.dimension;
  if (!dimension || !detailIndex.available) return;
  const controller = new AbortController();
  detailIndex.request = controller;
  const timeout = setTimeout(() => controller.abort(), 5000);
  let delay = detailIndexInterval;
  try {
    const previous = detailIndex.sample;
    const url = "/api/v1/detail-index?" + new URLSearchParams({ dimension });
    const response = await fetchLocal(url, controller.signal, previous?.dimension === dimension ? previous.etag : null);
    if (detailIndex.request !== controller) return;
    if (response.status === 401 || response.status === 403) return loseAccess();
    if (response.status === 404) {
      detailIndex.available = false;
      detailIndex.sample = null;
      invalidateMap();
    }
    if (response.status === 503) delay = pollInterval;
    if (!response.ok) return;
    const source = await response.text();
    if (detailIndex.request !== controller || source.length > maximumDetailIndexBytes) return;
    const etag = response.headers.get("ETag");
    if (previous?.dimension === dimension && previous.source === source) {
      previous.etag = etag;
      return;
    }
    const data = JSON.parse(source);
    if (!validDetailIndex(data, dimension)) return;
    detailIndex.sample = { dimension, pages: indexedPages(dimension, data.tiles), source, etag };
    invalidateMap();
  } catch {
    // Existing overview and detailed terrain remain useful while the index is unavailable.
  } finally {
    clearTimeout(timeout);
    if (detailIndex.request === controller) {
      detailIndex.request = null;
      if (detailIndex.available) detailIndex.timer = setTimeout(pollDetailIndex, delay);
    }
  }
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
    const point = focus ? worldPoint(focus.x, focus.y) : state.camera;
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
  const dimension = worldReady && !denied && !document.hidden && detailEnabled()
    ? state.dimension : null;
  updateDetailIndex(dimension && detailFeed.available ? dimension : null);
  detailFeed.scopes = dimension && detailFeed.available ? visibleDetailScopes(projection) : [];
  if (!dimension || !detailFeed.available || !detailFeed.scopes.length) stopTerrainPage(detailFeed);
  else {
    const page = detailFeed.loading;
    if (page) cancelDistantPage(detailFeed, projection, page.size ?? detailRadius * 2 + 1,
      state.camera.y - 48, state.camera.y + 64, !page.size);
    scheduleDetails();
  }
}

function scheduleDetails() {
  if (!detailFeed.scopes.length) return;
  const next = Math.min(...detailFeed.scopes.map(detailRetryAt));
  if (Number.isFinite(next)) queuePoll(detailFeed, pollDetails, Math.max(20, next - performance.now()));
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

async function pollDetails() {
  detailFeed.timer = null;
  const now = performance.now();
  const scope = nextTerrainPage(detailFeed, detailRetryAt, now);
  if (document.hidden || denied || !detailFeed.available) return;
  if (!scope) return scheduleDetails();
  const previous = detailFeed.pages.get(scope.query);
  const controller = new AbortController();
  detailFeed.request = controller;
  detailFeed.loading = scope;
  const timeout = setTimeout(() => controller.abort(), 10000);
  let page = { ...previous, ...scope };
  let delay = pollInterval;
  let handoff = false;
  try {
    const response = await fetchLocal("/api/v1/detail" + scope.query, controller.signal, previous?.etag);
    if (detailFeed.request !== controller) return;
    if (response.status === 401 || response.status === 403) return loseAccess();
    if (scope.surface && (response.status === 400 || response.status === 404)) {
      detailFeed.surfaceAvailable = false;
      detailFeed.scopes = [];
      invalidateMap();
      return;
    }
    if (response.status === 404) detailFeed.available = false;
    if (response.status === 304) delay = detailInterval;
    if (!response.ok) return;
    const source = await response.text();
    if (detailFeed.request !== controller || source.length > maximumDetailBytes) return;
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
    delay = detailInterval;
  } catch {
    // Keep saved detail visible while moving across pages and during listener changes.
  } finally {
    clearTimeout(timeout);
    if (detailFeed.request === controller) {
      detailFeed.request = null;
      detailFeed.loading = null;
      retainPage({ ...page, retryAt: performance.now() + delay });
      if (detailFeed.available) scheduleDetails();
      if (handoff) scheduleDetailHandoff();
      if (handoff || page.tiles !== previous?.tiles) {
        detailFeed.revision++;
        invalidateMap();
      }
    }
  }
}

function scheduleDetailHandoff() {
  clearTimeout(detailFeed.handoff);
  detailFeed.handoff = null;
  if (denied || document.hidden) return;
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
  if (!materialFeed.available || !worldReady || denied || document.hidden) return false;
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
  if (!wantsMaterials()) {
    stopFeed(materialFeed);
  } else if (changed || materialFeed.timer === null) {
    queuePoll(materialFeed, pollMaterials, changed ? 140 : delay);
  }
}

async function pollMaterials() {
  materialFeed.timer = null;
  if (!wantsMaterials() || materialFeed.request) return;
  const controller = new AbortController();
  materialFeed.request = controller;
  const timeout = setTimeout(() => controller.abort(), 5000);
  const requestedQuery = materialFeed.query;
  let query = requestedQuery;
  try {
    let response = await fetchLocal("/api/v1/materials" + query, controller.signal,
      query === materialFeed.etagQuery ? materialFeed.etag : null);
    if (materialFeed.request !== controller) return;
    if (query && (response.status === 404 || response.status === 400)) {
      query = "";
      response = await fetchLocal("/api/v1/materials", controller.signal, materialFeed.etagQuery === "" ? materialFeed.etag : null);
    }
    if (materialFeed.request !== controller) return;
    if (response.status === 401 || response.status === 403) return loseAccess();
    if (response.status === 404) materialFeed.available = false;
    if (!response.ok) return;
    const source = await response.text();
    if (materialFeed.request !== controller || !wantsMaterials()) return;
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
  } catch {
    // Keep rendering with the last material table or the map palette when this optional feed is unavailable.
  } finally {
    clearTimeout(timeout);
    if (materialFeed.request === controller) {
      materialFeed.request = null;
      syncMaterials(requestedQuery === materialFeed.query ? materialInterval : 140);
    }
  }
}

function loseAccess() {
  cancelZoom();
  if (denied) return;
  denied = true;
  mapEtag = null;
  syncMapLayers();
  clearTimeout(pollTimer);
  request?.abort();
  renameEditor.request?.abort();
  renameEditor.names.clear();
  clearManageKey();
  try {
    sessionStorage.removeItem(keyStorage);
  } catch {
    // A new link can still authorize this tab.
  }
  state.dimensions.clear();
  tileView = null;
  atlasFeed.dimensions.clear();
  atlasFeed.source = atlasFeed.etag = atlasFeed.initialView = atlasFeed.index = null;
  syncAtlas();
  stopTerrainPage(atlasPages);
  atlasPages.scopes = [];
  atlasPages.pages.clear();
  atlasPages.visible = null;
  detailFeed.scopes = [];
  detailFeed.pages.clear();
  detailFeed.recent.clear();
  scheduleDetailHandoff();
  detailFeed.visible = null;
  detailFeed.coverage = null;
  detailIndex.sample = detailIndex.dimension = null;
  stopFeed(detailIndex);
  stopTerrainPage(detailFeed);
  materialFeed.table = materialFeed.source = null;
  elements.updated.hidden = true;
  selectDimension(null);
  updateDimensions();
  updateIntegration(null);
  setStatus("denied", "Access expired");
  setMessage("Map access was rejected", "Open a new map link from Observatory.");
}

function wantsTelemetry() {
  return live.available && worldReady && !denied && !document.hidden && !!state.dimension
    && elements.airships.checked
    && [...(currentDimension()?.markers.values() ?? [])].some(marker => marker.kind === "aeronautics");
}

function syncTelemetry(delay = 0) {
  if (!wantsTelemetry()) {
    stopFeed(live);
    live.current = live.previous = live.trail = live.requestedTrail = null;
  } else if (live.timer === null && !live.request) {
    live.timer = setTimeout(pollTelemetry, delay);
  }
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
  live.previous = live.current;
  live.current = { ships: frame.ships, sampledAt: frame.sampledAt, received: performance.now() };
  updateEntities(currentDimension());
  invalidateMap();
}

function receiveTrajectory(data, id, dimension) {
  const trail = readTrajectory(data, id, dimension);
  if (!trail || selectedShip() !== id || state.dimension !== dimension) return;
  live.trail = { id, dimension, samples: trail.samples, sampledAt: trail.sampledAt, received: performance.now() };
  invalidateMap();
}

async function pollTelemetry() {
  live.timer = null;
  if (!wantsTelemetry() || live.request) return;
  const controller = new AbortController();
  live.request = controller;
  const started = performance.now();
  const timeout = setTimeout(() => controller.abort(), 2000);
  const id = selectedShip();
  const dimension = state.dimension;
  const rate = updateRates[settings.updates];
  const requested = live.requestedTrail;
  const needsTrail = id && (id !== requested?.id || dimension !== requested.dimension
    || started - requested.at >= rate.trajectory);
  if (needsTrail) live.requestedTrail = { id, dimension, at: started };
  async function read(path, receive, optionalFeed) {
    const response = await fetchLocal(path, controller.signal);
    if (live.request !== controller) return;
    if (response.status === 401 || response.status === 403) return loseAccess();
    if (response.status === 404 && optionalFeed) {
      live.available = false;
      syncTelemetry();
      invalidateMap();
      return;
    }
    if (response.ok) {
      const data = await response.json();
      if (live.request === controller && wantsTelemetry()) receive(data);
    }
  }
  try {
    await Promise.allSettled([
      read("/api/v1/airships", receiveTelemetry, true),
      needsTrail ? read("/api/v1/airships/" + id + "/trajectory", data => receiveTrajectory(data, id, dimension), false) : null
    ]);
  } finally {
    clearTimeout(timeout);
    if (live.request === controller) {
      live.request = null;
      if (live.current && performance.now() - live.current.received > maximumLiveDelay) {
        live.current = live.previous = null;
        updateEntities(currentDimension());
        invalidateMap();
      }
      syncTelemetry(Math.max(0, updateRates[settings.updates].telemetry - (performance.now() - started)));
    }
  }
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
  if (distance > .00001 || turning) invalidateMap();
  return { position, orientation, yaw: ship.yaw };
}

function displayMarker(marker, now) {
  const label = airshipLabel(marker);
  if (label !== marker.label) marker = { ...marker, label };
  if (marker.kind !== "aeronautics") return marker;
  const ship = airshipPose(marker, now);
  const yaw = ship?.yaw ?? marker.yaw;
  const angle = -yaw * Math.PI / 360;
  const flatOrientation = Number.isFinite(yaw) ? { x: 0, y: Math.sin(angle), z: 0, w: Math.cos(angle) } : null;
  return { ...marker, ...ship?.position, yaw, orientation: ship?.orientation ?? flatOrientation };
}

function selectedTrail() {
  const trail = live.trail;
  if (!wantsTelemetry() || !trail || trail.id !== selectedShip() || trail.dimension !== state.dimension
      || !coherentTime(trail.sampledAt) || performance.now() - trail.received > maximumLiveDelay * 2) return [];
  return trail.samples;
}

function disableRelief() {
  reliefUnavailable = true;
  relief?.dispose();
  relief = null;
  updatePanels();
}

function smoothLogScale(scale, from, to) {
  const t = Math.max(0, Math.min(1, Math.log(scale / from) / Math.log(to / from)));
  return t * t * (3 - 2 * t);
}

function explorePose(scale) {
  const start = Math.max(.28, state.overviewScale);
  const blendEnd = Math.max(.57, start * 1.45);
  const close = Math.max(3.75, start * 4);
  const tilt = smoothLogScale(scale, blendEnd, close);
  return { mix: smoothLogScale(scale, start, blendEnd), tilt: overheadTilt + (exploreCloseTilt - overheadTilt) * tilt };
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
  const pose = explore ? explorePose(state.camera.scale) : null;
  const capable = hasRelief && !!relief;
  state.exploreMix = explore && capable ? pose.mix : 0;
  const mode = capable && (state.preferredMode === "3d" || state.exploreMix > 0) ? "3d" : "2d";
  const changed = mode !== state.mode || appliedPreference !== state.preferredMode;
  const followPoint = changed && !duringZoom ? followedShipPoint() : null;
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
    if (followPoint) restoreFollowPoint(followPoint);
    else if (mode === "3d" && !explore && !duringZoom && dimension) state.camera.y = referenceHeight(dimension);
  }
  const tilted = mode === "3d";
  const presentation = [state.preferredMode, mode, hasRelief, reliefUnavailable].join("/");
  if (viewPresentation !== presentation) {
    viewPresentation = presentation;
    elements.viewport.dataset.mode = mode;
    elements["view-explore"].setAttribute("aria-pressed", String(explore));
    elements["view-2d"].setAttribute("aria-pressed", String(!explore && !tilted));
    elements["view-3d"].setAttribute("aria-pressed", String(!explore && tilted));
    elements["view-3d"].disabled = !hasRelief;
    elements["view-3d"].title = reliefUnavailable ? "WebGL2 unavailable · overhead map active"
      : hasRelief ? "Fixed tilted view" : "Waiting for elevation or craft data";
    elements.relief.hidden = elements.rotate.hidden = !tilted;
    elements["automatic-camera-angle"].hidden = !explore;
    if (explore) {
      elements["custom-camera-angle"].hidden = true;
      elements["camera-angle"].value = "auto";
    } else refreshManualAngle();
    setText(elements["map-help"], explore
      ? "Scroll over a place to zoom in and tilt. Drag to pan, or press F to fit the map."
      : tilted ? "Drag to pan. Right-drag or Shift-drag to tilt and turn. Scroll to zoom. Q and E rotate, and F fits the map."
        : "Drag to pan. Scroll to zoom. With the map focused, use arrow keys, + or −, and F to fit.");
    syncMapLayers();
  }
  if (changed || !duringZoom) {
    syncTelemetry();
    syncMaterials();
  }
}

function saveViewMode(mode) {
  state.preferredMode = mode;
  try {
    localStorage.setItem(viewStorage, mode);
  } catch {
    // The current selection still applies in this tab.
  }
}

function selectViewMode(mode) {
  cancelZoom();
  saveViewMode(mode);
  state.firstFit = false;
  atlasFeed.initialView = null;
  updatePanels();
}

function coordinates(x, z) {
  return "X " + number.format(Math.floor(x)) + "  Z " + number.format(Math.floor(z));
}

function changeFollowing(follow, marker) {
  if (state.following !== follow) cancelZoom();
  state.following = follow;
  state.followOffset = follow && marker?.kind === "aeronautics" ? { x: 0, z: 0 } : null;
  if (state.followOffset) state.firstFit = false;
  elements.follow.setAttribute("aria-pressed", String(follow));
  setText(elements.follow, follow ? "Stop follow" : "Follow");
}

function registryLabel(kind) {
  return kind.split(":").pop().split(/[_/]/)
    .map(word => word.charAt(0).toUpperCase() + word.slice(1)).join(" ");
}

function clearManageKey() {
  manageKey = "";
  try {
    sessionStorage.removeItem(manageKeyStorage);
  } catch {
    // The current tab no longer holds the key.
  }
}

function airshipLabel(marker) {
  if (!renameEditor.names.size) return marker.label;
  const id = airshipId(marker);
  const pending = renameEditor.names.get(id);
  if (!pending) return marker.label;
  if (marker.label === pending.name || performance.now() > pending.until) {
    renameEditor.names.delete(id);
    return marker.label;
  }
  return pending.name;
}

function updateAirshipEditor(id) {
  const pencil = elements["rename-airship"];
  const form = elements["airship-rename"];
  const status = elements["rename-airship-status"];
  const editable = Boolean(id && manageKey);
  if (!editable || renameEditor.id !== id) renameEditor.id = null;
  if (renameEditor.feedback?.id !== id) renameEditor.feedback = null;
  const pending = Boolean(renameEditor.request);
  const open = renameEditor.id !== null;
  pencil.hidden = !editable;
  pencil.disabled = !worldReady || pending;
  pencil.setAttribute("aria-expanded", String(open));
  form.hidden = !open;
  elements["airship-name"].readOnly = pending;
  elements["save-airship-name"].disabled = !worldReady || pending;
  elements["reset-airship-name"].disabled = !worldReady || pending;
  status.hidden = !renameEditor.feedback;
  setText(status, renameEditor.feedback?.message ?? "");
  status.dataset.error = String(Boolean(renameEditor.feedback?.error));
}

function closeAirshipEditor(restoreFocus = false) {
  renameEditor.id = null;
  renameEditor.feedback = null;
  updateAirshipEditor(selectedShip());
  const pencil = elements["rename-airship"];
  if (restoreFocus && !pencil.hidden) pencil.focus();
}

function toggleAirshipEditor() {
  if (renameEditor.id) return closeAirshipEditor(true);
  const marker = currentMarker();
  const id = airshipId(marker);
  if (!id || !manageKey || !worldReady || renameEditor.request) return;
  renameEditor.id = id;
  renameEditor.feedback = null;
  updateAirshipEditor(id);
  const input = elements["airship-name"];
  input.value = marker.label;
  input.removeAttribute("aria-invalid");
  input.select();
  input.focus();
}

async function saveAirshipName(value) {
  const id = renameEditor.id;
  if (!id || !manageKey || !worldReady || renameEditor.request) return;
  const name = value.trim();
  const input = elements["airship-name"];
  if ([...name].length > maximumAirshipNameLength || /[\u0000-\u001f\u007f-\u009f\u2028\u2029]/.test(name)) {
    renameEditor.feedback = { id, message: "Use up to 48 characters on one line.", error: true };
    updateAirshipEditor(id);
    input.setAttribute("aria-invalid", "true");
    input.focus();
    return;
  }
  input.removeAttribute("aria-invalid");
  const controller = new AbortController();
  renameEditor.request = controller;
  renameEditor.feedback = { id, message: name ? "Saving name…" : "Resetting name…" };
  updateAirshipEditor(id);
  const timeout = setTimeout(() => controller.abort(), 10000);
  let message = "Couldn’t save the name. Try again.";
  let saved = false;
  try {
    const response = await fetch("/api/v1/airships/" + id + "/name", {
      method: "POST",
      headers: { Authorization: "Bearer " + manageKey, "Content-Type": "application/json" },
      body: JSON.stringify({ name }),
      cache: "no-store",
      credentials: "omit",
      redirect: "error",
      referrerPolicy: "no-referrer",
      signal: controller.signal
    });
    if (response.ok) {
      const renamed = await response.json();
      if (renamed?.id === id && typeof renamed.name === "string" && renamed.name) {
        renameEditor.names.set(id, { name: renamed.name, until: performance.now() + maximumSnapshotGap });
        while (renameEditor.names.size > maximumShips) renameEditor.names.delete(renameEditor.names.keys().next().value);
        message = name ? "Name saved." : "Name reset.";
        saved = true;
      }
    } else if (response.status === 401 || response.status === 403) {
      clearManageKey();
      message = "Open a new Observatory management link to rename airships.";
    } else if (response.status === 400) {
      message = "Use up to 48 characters on one line.";
    } else if (response.status === 404) {
      message = "Airship unavailable. Try again when it’s tracked.";
    } else if (response.status === 503) {
      message = "World unavailable. Try again when it’s live.";
    }
  } catch {
    // Connection and timeout failures use the retry message.
  } finally {
    clearTimeout(timeout);
    renameEditor.request = null;
  }
  const editorOpen = renameEditor.id === id;
  if (editorOpen && saved) renameEditor.id = null;
  if (selectedShip() === id) renameEditor.feedback = { id, message, error: !saved };
  updateEntities(currentDimension());
  if (editorOpen && saved) elements["rename-airship"].focus();
  invalidateMap();
}

function updateEntities(dimension) {
  const sample = currentDiagnostics();
  const visible = [...(dimension?.markers ?? []), ...(sample?.mobs ?? [])].filter(([, marker]) => isVisible(marker));
  visible.sort(([, first], [, second]) =>
    Number(first.kind === "mob") - Number(second.kind === "mob") || airshipLabel(first).localeCompare(airshipLabel(second)));
  const ids = new Set(visible.map(([id]) => id));
  const focused = document.activeElement;
  for (const [id, row] of state.rows) {
    if (!ids.has(id)) {
      row.item.remove();
      state.rows.delete(id);
    }
  }
  visible.forEach(([id, raw], index) => {
    const marker = displayMarker(raw);
    let row = state.rows.get(id);
    if (!row) {
      const item = document.createElement("li");
      const button = document.createElement("button");
      button.type = "button";
      button.className = "entity-row";
      const icon = document.createElement("span");
      icon.className = "marker-key " + (marker.kind === "aeronautics" ? "airship" : marker.kind);
      icon.setAttribute("aria-hidden", "true");
      const name = document.createElement("span");
      name.className = "entity-name";
      const location = document.createElement("span");
      location.className = "entity-location";
      button.append(icon, name, location);
      button.addEventListener("click", () => selectMarker(id, true));
      item.append(button);
      row = { item, button, name, location };
      state.rows.set(id, row);
    }
    const existing = elements.entities.children[index];
    if (row.item !== existing) elements.entities.insertBefore(row.item, existing ?? null);
    row.button.setAttribute("aria-pressed", String(state.selected === id));
    setText(row.name, marker.label);
    row.name.title = marker.label;
    setText(row.location, number.format(Math.floor(marker.x)) + ", " + number.format(Math.floor(marker.z)));
  });
  if (focused !== document.activeElement && elements.entities.contains(focused)) {
    focused.focus({ preventScroll: true });
  }
  elements.count.hidden = !dimension;
  setText(elements.count, number.format(visible.length));
  elements["entity-empty"].hidden = visible.length > 0;
  setText(elements["entity-empty"], dimension
    ? "No visible markers in this dimension."
    : "Markers will appear here as Observatory finds them.");
  const selected = currentMarker();
  const structure = elements.structures.checked ? sample?.structures.get(state.selectedStructure) : null;
  if (!selected) {
    state.selected = null;
    changeFollowing(false);
  } else {
    setText(elements["selected-name"], selected.label);
    elements["selected-name"].title = selected.kind === "mob" ? selected.type : selected.label;
    const location = coordinates(selected.x, selected.z) + "  Y " + number.format(Math.floor(selected.y));
    setText(elements["selected-position"], location);
  }
  if (!structure) state.selectedStructure = null;
  else {
    const { minX, minY, minZ, maxX, maxY, maxZ } = structure.bounds;
    setText(elements["selected-name"], registryLabel(structure.kind));
    elements["selected-name"].title = structure.kind;
    setText(elements["selected-position"], coordinates(minX, minZ) + "  Y " + number.format(minY));
    setText(elements["selected-diagnostic"],
      "to " + coordinates(maxX, maxZ) + "  Y " + number.format(maxY) + " · " + structure.kind);
  }
  const mob = selected?.kind === "mob" ? selected : null;
  if (mob) {
    const details = [];
    const type = registryLabel(mob.type);
    if (type.toLowerCase() !== mob.label.toLowerCase()) details.push(type);
    details.push(mob.pathIndex < mob.path.length
      ? (mob.pathTruncated ? "Sampled waypoint " : "Waypoint ") + (mob.pathIndex + 1) + " of " + mob.path.length
      : "No active route");
    if (mob.partialPath) details.push("Route stops short");
    if (mob.target) details.push("Target " + coordinates(mob.target.x, mob.target.z) + "  Y " + number.format(Math.floor(mob.target.y)));
    setText(elements["selected-diagnostic"], details.join(" · "));
  }
  elements["selected-diagnostic"].hidden = !mob && !structure;
  elements.follow.hidden = Boolean(structure);
  const model = selected?.orientation && dimension?.models.get(selected.id);
  const showModel = state.mode === "3d" && selected?.kind === "aeronautics";
  elements["selected-model"].hidden = !showModel;
  if (showModel) {
    let description = "Position only";
    if (model?.faces.length || model?.details.some(detail => materialFeed.table?.models.has(model.palette[detail[3]]))) {
      description = "Hull geometry";
    }
    else if (model?.blocks.length) description = "Sampled hull · " + number.format(model.blocks.length) + " blocks";
    setText(elements["selected-model"], description);
  }
  updateAirshipEditor(airshipId(selected));
  elements.selection.hidden = !selected && !structure;
}

function updatePanels() {
  const dimension = currentDimension();
  const archive = currentArchive();
  const detail = currentDetail();
  updateViewMode(dimension);
  elements.fit.disabled = !dimension;
  elements["zoom-out"].disabled = !dimension;
  elements["zoom-in"].disabled = !dimension;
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
    if (liveCount) counts.push(number.format(liveCount) + " live");
    if (savedCount) counts.push(number.format(savedCount) + " saved detail");
    if (archiveCount) {
      const label = explored != null ? " explored chunk" : " archived chunk";
      counts.push(number.format(archiveCount) + label + (archiveCount === 1 ? "" : "s"));
    }
    setText(elements.coverage, counts.join(" · "));
    setMessage("", "");
  } else if (liveCount) {
    setText(elements.coverage, number.format(liveCount) + (liveCount === 1 ? " sampled chunk" : " sampled chunks"));
    setMessage("", "");
  } else if (state.mode === "3d" && dimension?.models.size) {
    setText(elements.coverage, "No terrain sampled");
    setMessage("", "");
  } else {
    setText(elements.coverage, dimension ? "No sampled chunks" : "Waiting for terrain");
    setMessage(dimension ? "Waiting for terrain" : "No dimension samples yet",
      "Terrain appears as Observatory samples loaded chunks.");
  }
  updateEntities(dimension);
  syncMapLayers();
  invalidateMap();
}

function selectDimension(id) {
  state.overviewScale = 0;
  state.dimension = id;
  state.selected = null;
  state.selectedStructure = null;
  state.hovered = null;
  state.drawnMarkers.clear();
  state.drawnStructures.clear();
  state.firstFit = true;
  changeFollowing(false);
  updatePanels();
  fitMap();
  if (currentDimension() && !currentArchive()) atlasFeed.initialView = { ...state.camera, dimension: id };
  syncAtlas();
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
  invalidateMap();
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
  invalidateMap();
}

function centerOn(position) {
  state.camera.x = position.x;
  if (Number.isFinite(position.y)) state.camera.y = position.y;
  state.camera.z = position.z;
  invalidateMap();
}

function followMarker(marker) {
  const { camera, followOffset } = state;
  camera.x = marker.x + (followOffset?.x ?? 0);
  camera.y = marker.y;
  camera.z = marker.z + (followOffset?.z ?? 0);
}

function translateCamera(dx, dz) {
  const { camera, followOffset } = state;
  camera.x += dx;
  camera.z += dz;
  if (followOffset) {
    followOffset.x += dx;
    followOffset.z += dz;
  }
}

function followedShipPoint() {
  const { camera, followOffset } = state;
  return followOffset ? screenPoint(camera.x - followOffset.x, camera.z - followOffset.z) : null;
}

function restoreFollowPoint(point) {
  const position = worldPoint(point.x, point.y);
  const { camera, followOffset } = state;
  translateCamera(camera.x - followOffset.x - position.x, camera.z - followOffset.z - position.z);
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
  let x0 = Infinity, y0 = dimension.lowest, z0 = Infinity;
  let x1 = -Infinity, y1 = dimension.highest, z1 = -Infinity;
  const include = (x, z, y) => {
    x0 = Math.min(x0, x);
    z0 = Math.min(z0, z);
    x1 = Math.max(x1, x);
    z1 = Math.max(z1, z);
    if (Number.isFinite(y)) {
      y0 = Math.min(y0, y);
      y1 = Math.max(y1, y);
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
  changeFollowing(false);
  if (!Number.isFinite(x0)) {
    centerOn(dimension.center);
    return;
  }
  const center = { x: (x0 + x1) / 2, y: Number.isFinite(y0) ? (y0 + y1) / 2 : state.camera.y, z: (z0 + z1) / 2 };
  let spanX = x1 - x0, spanY = z1 - z0;
  const fitScale = (x, z) => Math.max(minimumScale, Math.min(8,
    (width - 64) / Math.max(16, x), (height - 64) / Math.max(16, z)));
  state.overviewScale = fitScale(spanX, spanY);
  if (state.mode === "3d" && state.preferredMode !== "explore") {
    const unitCamera = { ...state.camera, ...center, scale: 1 };
    let right = 0, down = 0;
    for (const x of [x0, x1]) for (const z of [z0, z1]) {
      for (const y of Number.isFinite(y0) ? [y0, y1] : [center.y]) {
        const point = project3D(x, y, z, unitCamera, state.view);
        right = Math.max(right, Math.abs(point.x - width / 2));
        down = Math.max(down, Math.abs(point.y - height / 2));
      }
    }
    spanX = right * 2;
    spanY = down * 2;
  }
  state.camera.scale = fitScale(spanX, spanY);
  state.firstFit = dimension.tiles.size === 0 && !detail?.tiles.size && !archive;
  centerOn(center);
  updateViewMode(dimension);
}

function screenPoint(x, z, y = state.camera.y) {
  const { camera, view } = state;
  if (state.mode === "3d") return project3D(x, y, z, camera, view);
  return { x: view.width / 2 + (x - camera.x) * camera.scale, y: view.height / 2 + (z - camera.z) * camera.scale };
}

function worldPoint(x, y, height = state.camera.y) {
  const { camera, view } = state;
  if (state.mode === "3d") return unproject3D(x, y, height, camera, view);
  return { x: camera.x + (x - view.width / 2) / camera.scale, y: height, z: camera.z + (y - view.height / 2) / camera.scale };
}

function invalidateMap(scene = true) {
  state.sceneDirty ||= scene;
  if (!state.frame) state.frame = requestAnimationFrame(drawMap);
}

function drawAtlasPoints(archive) {
  if (!archive?.previews?.size || archive.previewSize * 16 * state.camera.scale >= 2) return false;
  const spacing = archive.previewSize * 16 / archiveGrid;
  const { width, height } = state.view;
  context.save();
  context.globalAlpha = .86;
  for (const tile of archive.previews.values()) {
    const cell = tile.heights.findIndex(height => height !== missingHeight);
    if (cell < 0) continue;
    const x = tile.x * 16 + (cell % archiveGrid + .5) * spacing;
    const z = tile.z * 16 + (Math.floor(cell / archiveGrid) + .5) * spacing;
    const point = screenPoint(x, z, tile.heights[cell]);
    if (point.x < 0 || point.x >= width || point.y < 0 || point.y >= height) continue;
    const offset = cell * 3;
    context.fillStyle = `rgb(${tile.colors[offset]}, ${tile.colors[offset + 1]}, ${tile.colors[offset + 2]})`;
    context.fillRect(Math.round(point.x) - 1, Math.round(point.y) - 1, 2, 2);
  }
  context.restore();
  return true;
}

function projectPosition({ x, y, z }) {
  return screenPoint(x, z, y);
}

function strokeDiagnostic(color, width) {
  context.strokeStyle = "#10191f";
  context.lineWidth = width + 2;
  context.stroke();
  context.strokeStyle = color;
  context.lineWidth = width;
  context.stroke();
}

function drawMobRoute(id, mob, faded) {
  const focus = id === state.selected || id === state.hovered;
  const end = focus ? mob.path.length : Math.min(mob.path.length, mob.pathIndex + 32);
  context.globalAlpha = faded ? .45 : focus ? 1 : .62;
  if (mob.pathIndex < end) {
    const start = projectPosition(mob);
    context.beginPath();
    context.moveTo(start.x, start.y);
    for (let index = mob.pathIndex; index < end; index++) {
      const point = projectPosition(mob.path[index]);
      context.lineTo(point.x, point.y);
    }
    strokeDiagnostic(mobColor, focus ? 2.5 : 1.5);
    const waypoint = projectPosition(mob.path[mob.pathIndex]);
    context.beginPath();
    context.arc(waypoint.x, waypoint.y, focus ? 4 : 2.5, 0, Math.PI * 2);
    context.fillStyle = mobColor;
    context.fill();
    context.strokeStyle = "#10191f";
    context.lineWidth = 1;
    context.stroke();
  }
  if (mob.target && (focus || state.camera.scale >= 2)) {
    const target = projectPosition(mob.target);
    const size = focus ? 5 : 3;
    context.beginPath();
    context.moveTo(target.x - size, target.y - size);
    context.lineTo(target.x + size, target.y + size);
    context.moveTo(target.x + size, target.y - size);
    context.lineTo(target.x - size, target.y + size);
    strokeDiagnostic(mobColor, focus ? 2 : 1.5);
  }
}

function structureEdges({ minX, minY, minZ, maxX, maxY, maxZ }) {
  const corners = [
    [minX, minZ], [maxX + 1, minZ], [maxX + 1, maxZ + 1], [minX, maxZ + 1]
  ];
  const ring = y => corners.map(([x, z]) => screenPoint(x, z, y));
  const bottom = ring(minY);
  const edges = bottom.map((point, index) => [point, bottom[(index + 1) % 4]]);
  if (state.mode === "3d") {
    const top = ring(maxY + 1);
    for (const [index, point] of top.entries()) edges.push([point, top[(index + 1) % 4]], [point, bottom[index]]);
  }
  return edges;
}

function drawStructure(id, edges, faded) {
  const focus = id === state.selectedStructure || id === state.hovered;
  context.globalAlpha = faded ? .4 : focus ? 1 : .78;
  if (focus && state.mode === "2d") {
    context.beginPath();
    context.moveTo(edges[0][0].x, edges[0][0].y);
    for (const [, end] of edges) context.lineTo(end.x, end.y);
    context.fillStyle = "rgba(133, 201, 255, .15)";
    context.fill();
  }
  context.beginPath();
  for (const [start, end] of edges) {
    context.moveTo(start.x, start.y);
    context.lineTo(end.x, end.y);
  }
  strokeDiagnostic(structureColor, focus ? 2.5 : 1.5);
}

function drawDiagnostics(sample) {
  state.drawnStructures.clear();
  if (!sample) return;
  const faded = !worldReady || Date.now() - sample.sampledAt > diagnosticsMaxAge;
  context.save();
  context.lineJoin = context.lineCap = "round";
  if (elements.structures.checked) {
    for (const [id, structure] of sample.structures) {
      const edges = structureEdges(structure.bounds);
      state.drawnStructures.set(id, edges);
      if (id !== state.selectedStructure && id !== state.hovered) drawStructure(id, edges, faded);
    }
    for (const id of new Set([state.selectedStructure, state.hovered])) {
      const edges = state.drawnStructures.get(id);
      if (edges) drawStructure(id, edges, faded);
    }
  }
  if (elements["mob-paths"].checked) {
    for (const [id, mob] of sample.mobs) {
      if (id !== state.selected && id !== state.hovered) drawMobRoute(id, mob, faded);
    }
    for (const id of new Set([state.selected, state.hovered])) {
      const mob = sample.mobs.get(id);
      if (mob) drawMobRoute(id, mob, faded);
    }
  }
  context.restore();
}

function drawMarker(id, marker, dimension, overheadHulls) {
  if (!isVisible(marker)) return;
  const { x, y } = screenPoint(marker.x, marker.z, marker.y);
  if (x < -10 || x > state.view.width + 10 || y < -10 || y > state.view.height + 10) return;
  const player = marker.kind === "player";
  const mob = marker.kind === "mob";
  const color = mob ? mobColor : player ? "#7fefd0" : "#f6c581";
  const focus = id === state.selected || id === state.hovered;
  const showHull = state.mode === "3d" ? !player && marker.orientation && dimension.models.has(marker.id)
    : overheadHulls?.has(marker.id);
  if (showHull && !focus && state.camera.scale >= 2.5) return;
  context.save();
  context.translate(x, y);
  if (focus) {
    context.beginPath();
    context.arc(0, 0, 11, 0, Math.PI * 2);
    context.strokeStyle = "#0c1519";
    context.lineWidth = 4;
    context.stroke();
    context.strokeStyle = color;
    context.lineWidth = 1.5;
    context.stroke();
  }
  context.fillStyle = color;
  context.strokeStyle = "#102026";
  context.lineWidth = 2;
  context.beginPath();
  if (player || mob) {
    context.arc(0, 0, mob ? 4 : 5, 0, Math.PI * 2);
  } else {
    const heading = Number.isFinite(marker.yaw);
    // Minecraft yaw is zero toward south and ninety degrees toward west.
    const yaw = marker.yaw * Math.PI / 180;
    let angle = heading ? yaw + Math.PI : 0;
    if (heading && state.mode === "3d") {
      const front = screenPoint(marker.x - Math.sin(yaw), marker.z + Math.cos(yaw), marker.y);
      angle = Math.atan2(front.x - x, y - front.y);
    }
    context.save();
    context.rotate(angle);
    context.moveTo(0, heading ? -8 : -6);
    context.lineTo(6, 0);
    context.lineTo(0, 6);
    context.lineTo(-6, 0);
    context.closePath();
    context.restore();
  }
  context.fill();
  context.stroke();
  if (focus) {
    context.font = "600 12px system-ui";
    const width = Math.min(168, Math.max(24, context.measureText(marker.label).width + 14));
    const left = x + width + 15 <= state.view.width ? 13 : -width - 13;
    context.beginPath();
    context.roundRect(left, -11, width, 22, 5);
    context.fillStyle = "rgba(14, 24, 29, .96)";
    context.fill();
    context.strokeStyle = "rgba(161, 192, 202, .32)";
    context.lineWidth = 1;
    context.stroke();
    context.fillStyle = "#edf5f5";
    context.textBaseline = "middle";
    context.fillText(marker.label, left + 7, 0, width - 14);
  }
  context.restore();
}

function drawOverheadTrail(trail) {
  if (trail.length < 2) return;
  context.save();
  context.lineCap = context.lineJoin = "round";
  context.beginPath();
  for (const { position, breakBefore } of trail) {
    const point = projectPosition(position);
    if (breakBefore) context.moveTo(point.x, point.y);
    else context.lineTo(point.x, point.y);
  }
  strokeDiagnostic("rgba(251, 206, 139, .85)", 1.5);
  context.restore();
}

function drawMap(now) {
  state.frame = 0;
  const { width, height, pixelRatio } = state.view;
  if (!width || !height) return;
  const sceneDirty = state.sceneDirty || !!zoomMotion;
  state.sceneDirty = false;
  context.setTransform(pixelRatio, 0, 0, pixelRatio, 0, 0);
  context.imageSmoothingEnabled = false;
  const dimension = currentDimension();
  if (sceneDirty) {
    updateDiagnosticsScope();
    const sample = currentDiagnostics();
    if (sample !== diagnostics.visible) {
      diagnostics.visible = sample;
      updateEntities(dimension);
    }
    state.drawnMarkers.clear();
    for (const [id, marker] of [...(dimension?.markers ?? []), ...(sample?.mobs ?? [])]) {
      if (isVisible(marker)) state.drawnMarkers.set(id, displayMarker(marker, now));
    }
    if (worldReady && state.following && (state.mode === "3d" || state.followOffset)) {
      const marker = state.drawnMarkers.get(state.selected);
      if (marker) followMarker(marker);
    }
    advanceZoom(now);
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
        relief.render({
          tiles, ships, trail, materials: materialFeed.table, refine: invalidateMap,
          archiveTiles: archive?.tiles, archivePreview: archive?.index?.previews ?? archive?.previews,
          archivePreviewSize: archive?.previewSize, focus: state.zoomFocus?.until >= now ? state.zoomFocus : null,
          surfaceStep: surfaceDetail() ? quality.surfaceStep : 1,
          camera: state.camera, view: { width, height, pixelRatio: pixelRatio * Number(settings.resolution) / 100 }
        });
      }
      context.clearRect(0, 0, width, height);
      drawAtlasPoints(archive);
    } catch {
      disableRelief();
    }
  }
  const tilted = state.mode === "3d";
  elements["trajectory-key"].hidden = !trail.some(sample => !sample.breakBefore);
  const north = tilted ? Math.atan2(-Math.sin(state.camera.azimuth),
    Math.cos(state.camera.azimuth) * Math.sin(state.camera.tilt)) : 0;
  compassNeedle.style.transform = "rotate(" + north + "rad)";
  let overheadHulls;
  if (!tilted || blendingOverhead) {
    context.save();
    context.globalAlpha = tilted ? 1 - state.exploreMix : 1;
    overheadTerrain.draw(context, { camera: state.camera, view: state.view, tiles, archive,
      materials: materialFeed.table, refine: () => invalidateMap(false) });
    drawOverheadTrail(trail);
    overheadHulls = overheadShips.draw(context, ships, materialFeed.table, state.camera, state.view);
    context.restore();
  }
  if (dimension) {
    drawDiagnostics(diagnostics.visible);
    for (const [id, marker] of state.drawnMarkers) {
      if (id !== state.selected && id !== state.hovered) drawMarker(id, marker, dimension, overheadHulls);
    }
    for (const id of new Set([state.selected, state.hovered])) {
      const marker = state.drawnMarkers.get(id);
      if (marker) drawMarker(id, marker, dimension, overheadHulls);
    }
    updateCoordinates();
    const blocks = 2 ** Math.max(0, Math.floor(Math.log2(86 / state.camera.scale)));
    setText(elements.scale, number.format(blocks) + " blocks");
    elements.scale.style.width = Math.max(34, blocks * state.camera.scale) + "px";
  } else {
    setText(elements.coords, "X —  Z —");
    setText(elements.scale, "");
  }
}

function updateCoordinates() {
  if (!currentDimension()) return;
  const position = state.pointer ? worldPoint(state.pointer.x, state.pointer.y) : state.camera;
  setText(elements.coords, coordinates(position.x, position.z));
}

function cancelZoom() {
  zoomMotion = null;
  state.zoomFocus = null;
}

function zoomPivotAt(x, y) {
  const { camera } = state;
  const base = worldPoint(x, y);
  if (state.followOffset) {
    return { x: base.x - camera.x + state.followOffset.x, y: base.y - camera.y,
      z: base.z - camera.z + state.followOffset.z };
  }
  const height = state.preferredMode === "explore" ? terrainHeightAt(base.x, base.z) : null;
  return height === null ? base : worldPoint(x, y, height);
}

function zoomAt(factor, x = state.view.width / 2, y = state.view.height / 2) {
  if (!currentDimension() || !state.view.width || !state.view.height || !(factor > 0)) return;
  if (!state.followOffset) changeFollowing(false);
  const { camera } = state;
  const now = performance.now();
  const prior = zoomMotion;
  const target = Math.max(Math.log(minimumScale), Math.min(Math.log(maximumScale),
    (prior?.target ?? Math.log(camera.scale)) + Math.log(factor)));
  const place = prior && Math.hypot(x - prior.x, y - prior.y) < 1
    ? { x: prior.x, y: prior.y, pivot: prior.pivot } : { x, y, pivot: zoomPivotAt(x, y) };
  zoomMotion = { ...place, target, at: now, lastFrame: prior?.lastFrame ?? now };
  state.zoomFocus = { x: place.x, y: place.y, until: now + zoomFocusMillis };
  state.firstFit = false;
  atlasFeed.initialView = null;
  if (reducedMotion.matches) advanceZoom(now + zoomSettleMillis);
  invalidateMap();
}

function advanceZoom(now) {
  const motion = zoomMotion;
  if (!motion) return;
  const { camera, followOffset } = state;
  const current = Math.log(camera.scale);
  const done = now - motion.at >= zoomSettleMillis || Math.abs(motion.target - current) < .001;
  const progress = done ? 1 : 1 - Math.exp(-Math.max(0, now - motion.lastFrame) / 52);
  motion.lastFrame = Math.max(motion.lastFrame, now);
  const point = followOffset ? { x: camera.x - followOffset.x + motion.pivot.x, y: camera.y + motion.pivot.y,
    z: camera.z - followOffset.z + motion.pivot.z } : motion.pivot;
  camera.scale = Math.exp(current + (motion.target - current) * progress);
  if (!followOffset && state.preferredMode === "explore") camera.y += (point.y - camera.y) * progress;
  updateViewMode(currentDimension(), true);
  const adjusted = worldPoint(motion.x, motion.y, point.y);
  translateCamera(point.x - adjusted.x, point.z - adjusted.z);
  if (done) zoomMotion = null;
  else invalidateMap();
}

function moveCamera(dx, dy) {
  cancelZoom();
  state.firstFit = false;
  atlasFeed.initialView = null;
  if (!state.followOffset) changeFollowing(false);
  const position = worldPoint(state.view.width / 2 + dx, state.view.height / 2 + dy);
  translateCamera(position.x - state.camera.x, position.z - state.camera.z);
  invalidateMap();
}

function refreshManualAngle() {
  const degrees = state.camera.tilt / radiansPerDegree;
  const preset = tiltPresets.find(value => Math.abs(value - degrees) < .000001);
  const custom = elements["custom-camera-angle"];
  custom.hidden = preset !== undefined;
  if (!custom.hidden) setText(custom, `Custom · ${Math.round(degrees)}°`);
  elements["camera-angle"].value = preset === undefined ? "custom" : String(preset);
}

function rotateCamera(turn, tilt = 0) {
  if (state.mode !== "3d") return;
  cancelZoom();
  state.firstFit = false;
  atlasFeed.initialView = null;
  const followPoint = followedShipPoint();
  const explore = state.preferredMode === "explore";
  manualView.azimuth = (state.camera.azimuth + turn) % (Math.PI * 2);
  manualView.tilt = Math.max(minimumTilt, Math.min(maximumTilt, state.camera.tilt + tilt));
  Object.assign(state.camera, manualView);
  if (explore) {
    saveViewMode("3d");
    updateViewMode(currentDimension(), true);
  }
  refreshManualAngle();
  if (followPoint) restoreFollowPoint(followPoint);
  invalidateMap();
}

function nearestMarker(point) {
  let hit = null;
  let best = 13 ** 2;
  for (const [id, marker] of state.drawnMarkers) {
    if (!isVisible(marker)) continue;
    const at = screenPoint(marker.x, marker.z, marker.y);
    const distance = (point.x - at.x) ** 2 + (point.y - at.y) ** 2;
    if (distance <= best) {
      hit = id;
      best = distance;
    }
  }
  if (hit || state.mode !== "2d" && !(state.preferredMode === "explore" && state.exploreMix < 1)) return hit;
  const hull = overheadShips.hit(point.x, point.y);
  const id = "aeronautics/" + hull;
  return hull && elements.airships.checked && state.drawnMarkers.has(id) ? id : null;
}

function nearestStructure(point) {
  if (!elements.structures.checked || !currentDiagnostics()) return null;
  let hit = null;
  let best = 8 ** 2;
  for (const [id, edges] of state.drawnStructures) {
    for (const [start, end] of edges) {
      const dx = end.x - start.x, dy = end.y - start.y;
      const length = dx ** 2 + dy ** 2;
      if (!length) continue;
      const offset = ((point.x - start.x) * dx + (point.y - start.y) * dy) / length;
      const along = Math.max(0, Math.min(1, offset));
      const distance = (point.x - start.x - along * dx) ** 2 + (point.y - start.y - along * dy) ** 2;
      if (distance < best) {
        hit = id;
        best = distance;
      }
    }
  }
  return hit;
}

function pointerPosition(event) {
  const rectangle = canvas.getBoundingClientRect();
  return { x: event.clientX - rectangle.left, y: event.clientY - rectangle.top };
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

canvas.addEventListener("pointerdown", event => {
  const rotate = state.mode === "3d" && (event.shiftKey || event.button === 2);
  if (!currentDimension() || event.button !== 0 && !rotate || state.drag) return;
  cancelZoom();
  const point = pointerPosition(event);
  state.drag = { id: event.pointerId, start: point, last: point, moved: false, rotate };
  canvas.setPointerCapture(event.pointerId);
});

canvas.addEventListener("pointermove", event => {
  const point = pointerPosition(event);
  state.pointer = point;
  const drag = state.drag;
  if (drag?.id === event.pointerId) {
    if (!drag.moved && Math.hypot(point.x - drag.start.x, point.y - drag.start.y) >= 4) {
      drag.moved = true;
      canvas.classList.add("dragging");
      state.hovered = null;
    }
    if (drag.moved) {
      const dx = drag.last.x - point.x, dy = drag.last.y - point.y;
      if (drag.rotate) rotateCamera(dx * .009, dy * .006);
      else moveCamera(dx, dy);
      drag.last = point;
    }
  } else {
    const hovered = nearestMarker(point) ?? nearestStructure(point);
    if (hovered !== state.hovered) {
      state.hovered = hovered;
      canvas.classList.toggle("over-marker", !!hovered);
      invalidateMap(false);
    }
  }
  updateCoordinates();
});

function endDrag(event) {
  const drag = state.drag;
  if (drag?.id !== event.pointerId) return;
  state.drag = null;
  canvas.classList.remove("dragging");
  if (event.type === "pointerup" && !drag.moved && !drag.rotate) {
    const point = pointerPosition(event);
    const marker = nearestMarker(point);
    if (marker) selectMarker(marker, false);
    else {
      const structure = nearestStructure(point);
      if (structure) selectStructure(structure);
    }
  }
}

canvas.addEventListener("pointerup", endDrag);
canvas.addEventListener("pointercancel", endDrag);
canvas.addEventListener("lostpointercapture", endDrag);
canvas.addEventListener("contextmenu", event => {
  if (state.mode === "3d") event.preventDefault();
});
elements.relief.addEventListener("webglcontextlost", disableRelief);
canvas.addEventListener("pointerleave", () => {
  state.pointer = null;
  const hadHover = state.hovered !== null;
  state.hovered = null;
  canvas.classList.remove("over-marker");
  updateCoordinates();
  if (hadHover) invalidateMap(false);
});

canvas.addEventListener("wheel", event => {
  if (!currentDimension() || event.ctrlKey || event.metaKey) return;
  event.preventDefault();
  const point = pointerPosition(event);
  const delta = event.deltaY * (event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? state.view.height : 1);
  zoomAt(Math.exp(Math.max(-1, Math.min(1, -delta * .002))), point.x, point.y);
}, { passive: false });

canvas.addEventListener("keydown", event => {
  if (!currentDimension() || event.ctrlKey || event.metaKey || event.altKey) return;
  switch (event.key) {
    case "ArrowLeft": moveCamera(-45, 0); break;
    case "ArrowRight": moveCamera(45, 0); break;
    case "ArrowUp": moveCamera(0, -45); break;
    case "ArrowDown": moveCamera(0, 45); break;
    case "=": case "+": zoomAt(1.45); break;
    case "-": zoomAt(1 / 1.45); break;
    case "q": case "Q": rotateCamera(-Math.PI / 4); break;
    case "e": case "E": rotateCamera(Math.PI / 4); break;
    case "f": case "F": fitMap(); break;
    case "Escape": changeFollowing(false); break;
    default: return;
  }
  event.preventDefault();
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
elements["quality-preset"].addEventListener("change", event => {
  const preset = presets[event.target.value];
  if (preset) applySettings(preset);
});
for (const [id, property] of [["terrain-quality", "terrain"], ["render-resolution", "resolution"], ["live-updates", "updates"]]) {
  elements[id].addEventListener("change", event => applySettings({ ...settings, [property]: event.target.value }));
}
elements["map-settings"].addEventListener("keydown", event => {
  if (event.key !== "Escape") return;
  elements["map-settings"].open = false;
  elements["map-settings"].querySelector("summary").focus();
});
elements["rename-airship"].addEventListener("click", toggleAirshipEditor);
elements["airship-rename"].addEventListener("submit", event => {
  event.preventDefault();
  saveAirshipName(elements["airship-name"].value);
});
elements["airship-rename"].addEventListener("keydown", event => {
  if (event.key === "Escape") {
    event.preventDefault();
    closeAirshipEditor(true);
  }
});
elements["airship-name"].addEventListener("input", event => {
  event.target.removeAttribute("aria-invalid");
  if (renameEditor.feedback?.error) {
    renameEditor.feedback = null;
    updateAirshipEditor(renameEditor.id);
  }
});
elements["reset-airship-name"].addEventListener("click", () => saveAirshipName(""));
elements["cancel-airship-rename"].addEventListener("click", () => closeAirshipEditor(true));
elements.players.addEventListener("change", updatePanels);
elements.airships.addEventListener("change", updatePanels);
for (const layer of [elements["mob-paths"], elements.structures]) {
  layer.addEventListener("change", () => {
    updateDiagnosticsScope();
    updateEntities(currentDimension());
    invalidateMap();
  });
}
elements.follow.addEventListener("click", () => {
  const marker = currentMarker();
  if (!marker) return;
  changeFollowing(!state.following, marker);
  if (state.following) centerOn(marker);
});

document.addEventListener("visibilitychange", () => {
  clearTimeout(pollTimer);
  if (document.hidden) {
    cancelZoom();
    request?.abort();
    request = null;
  } else poll();
  syncMapLayers();
  syncTelemetry();
  syncMaterials();
  syncAtlas();
  if (document.hidden) stopFeed(atlasPages);
  updateDetailScope();
  scheduleDetailHandoff();
  updateDiagnosticsScope();
  invalidateMap();
});

window.addEventListener("hashchange", () => {
  const fragment = new URLSearchParams(location.hash.slice(1));
  if (fragment.has("key") || fragment.has("manage")) location.reload();
});

elements["map-drawer"].open = matchMedia("(min-width: 760px) and (min-height: 500px)").matches;
showSettings();
updateViewMode(null);

if (key) poll();
else {
  setStatus("denied", "Access link required");
  setMessage("Open an Observatory map link", "The map link from Minecraft grants access to this tab.");
}
