/**
 * The browser world map. This module composes the others: it owns the shared view state and the
 * world data received from the server, wires the polling feeds (feed.js) to the decoders
 * (protocol.js), plans which terrain pages to request, and draws each frame with the terrain
 * renderers, the camera (camera.js), the overlay (overlay.js), shared waypoints and approaches
 * (navigation.js) and the panels (panels.js). The Trail camera's flight aids are drawn by
 * drawFlightAids() below from trail-camera.js, navigation-draw.js and flight-instruments.js.
 * Browser map updates are web-update.js. Where the camera is heading and how terrain pages are
 * loaded concurrently is terrain-schedule.js.
 *
 * Imports are relative: the listener serves each browser bundle under its own immutable path.
 */
import { ReliefRenderer } from "./relief.js";
import { TopAirshipRenderer } from "./airship-top.js";
import { OverheadTerrainRenderer } from "./overhead.js";
import { createFeed, createSession } from "./feed.js";
import {
  ExploreSwap, FollowCamera, PanMomentum, ZoomMotion, bindCameraInput, defaultTilt, explorePose, fitCamera,
  followCameraModes, handoverMillis,
  followMarker, followedShipPoint, maximumScale, maximumTilt, minimumScale, minimumTilt, northAngle, overheadTilt,
  pageProjection, radiansPerDegree, restoreFollowPoint, scaleBar, screenPoint, tiltPresets, translateCamera,
  viewportPages, worldPoint
} from "./camera.js";
import { Overlay } from "./overlay.js";
import { FlightInstruments, flightReadings } from "./flight-instruments.js";
import { drawFlightPath } from "./navigation-draw.js";
import { flightPathPoint, predictTrack } from "./trail-camera.js";
import {
  AirshipRenameEditor, EntityList, bindSettings, closeDrawer, coordinates, diagnosticsMessage, formatAge, formatNumber,
  readSettings, readViewFragment, readViewMode, restoreLayers, saveLayers, saveUpdateView, setMessage, setStatus,
  setText, showCameraAngle, showDimensions, showFollowCamera, showFollowing, showIntegration, showSelection,
  showSettings, showViewMode, takeUpdateView, terrainQuality, updateRates, viewFragment, writeSettings, writeViewMode
} from "./panels.js";
import {
  archiveGrid, archivePageSize, detailPage, detailRadius, indexedPages, maximumChunkCoordinate,
  maximumDetailTiles, missingHeight, readArchive, readAtlasIndex, readAtlasPage, readDiagnostics,
  readDimension, readMaterialTable, readTelemetry, readTiles, readTrajectory, sameEntries, sameList, serverAge,
  terrainMetadata, uuid, validDetailIndex, validDetailPage, validMapFrame
} from "./protocol.js";
import { MapNavigation } from "./navigation.js";
import { MapEditor } from "./map-editor.js";
import { ChartViewer } from "./chart-viewer.js";
import { ShipControls } from "./ship-controls.js";
import { MapPick } from "./map-pick.js";
import { WebUpdate } from "./web-update.js";
import { PageLanes, TerrainMotion, leadMillis, leadingProjection, nextPage } from "./terrain-schedule.js";
import { DetailHold, TextureColors, atlasPageBudget, fadeMillis, terrainTier } from "./terrain-detail.js";
import { TerrainStore } from "./terrain-store.js";
import { SeedExplorer } from "./seed-explorer.js";
import { SeedPanel } from "./seed-panel.js";

const elements = Object.fromEntries([
  "map", "viewport", "connection", "updated", "dimension", "fit", "zoom-out", "zoom-in",
  "empty", "empty-title", "empty-detail", "coords", "scale", "coverage", "players", "airships",
  "integration", "entities", "count", "entity-empty", "selection", "selected-name",
  "selected-position", "selected-age", "selected-model", "follow", "follow-controls", "follow-camera",
  "follow-adaptive", "relief", "view-explore", "view-2d", "view-3d", "rotate",
  "rotate-left", "rotate-right", "camera-angle", "automatic-camera-angle", "custom-camera-angle", "map-help", "trajectory-key", "material-key",
  "archive-key", "loading", "map-drawer", "mob-paths", "structures", "diagnostics-status", "selected-diagnostic",
  "rename-airship", "airship-rename", "airship-name", "save-airship-name", "reset-airship-name",
  "cancel-airship-rename", "rename-airship-status", "map-settings", "map-navigation", "map-waypoints",
  "map-approaches", "map-procedures", "map-zones", "map-obstructions", "flight-instruments", "quality-preset", "terrain-quality",
  "render-resolution", "live-updates", "terrain-store", "terrain-store-usage", "terrain-store-clear",
  "terrain-store-status", "map-seed"
].map(id => [id, document.getElementById(id)]));
const canvas = elements.map;
const context = canvas.getContext("2d");
const overheadTerrain = new OverheadTerrainRenderer();
const overheadShips = new TopAirshipRenderer();
// Overhead block textures appear from this many device pixels per block.
const overheadTextureScale = 2;
const keyStorage = "observatory.map.key";
const manageKeyStorage = "observatory.map.manage";
const pollInterval = 2500;
const materialInterval = 6000;
const atlasInterval = 12000;
const detailInterval = 20000;
const detailIndexInterval = 6000;
const maximumMaterialPages = 8;
// Saved pages share a bounded server texture bank with live terrain and ship models.
const materialScopeBudget = 192;
const maximumMaterialBanks = 24;
const maximumMaterialStates = 4096;
// A material key the server did not resolve is asked for again after this long.
const missingMaterialInterval = 30000;
const maximumDetailPages = 108;
const maximumDetailCacheBytes = 96 * 1024 * 1024;
const maximumRecentTiles = 256;
const maximumDetailIndexBytes = 1024 * 1024;
const maximumDetailBytes = 8 * 1024 * 1024;
const diagnosticsInterval = 1500;
const diagnosticsMaxAge = 14000;
const diagnosticsCell = 32;
const diagnosticsMinScale = .5;
const maximumArchiveBytes = 2 * 1024 * 1024;
const archivePagePixels = 96;
// Overview pages kept beyond the view's budget (terrain-detail.js `atlasPageBudget`), for panning back.
const spareArchivePages = 16;
// The 3D view draws at most this many overview pages, the nearest to the camera.
const reliefArchivePages = 32;
// Saved detail pages load through this many concurrent requests; the server builds two at once.
const detailLanes = 2;
// Overview pages load through this many. A zoomed-out view can need a few dozen, while detail waits.
const atlasLaneCount = 2;
// The first terrain reads of a visit wait this long for the browser's terrain store to open.
const storeOpenWait = 400;
// Planned pages looked up in the terrain store are remembered up to this many per visit.
const maximumKeptReads = 4096;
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
  structures: elements.structures, waypoints: elements["map-waypoints"], approaches: elements["map-approaches"],
  procedures: elements["map-procedures"], zones: elements["map-zones"], obstructions: elements["map-obstructions"] };
restoreLayers(layerInputs);
// The exact view saved before this tab opened an updated browser map, restored on the same listener run.
let pendingUpdateView = takeUpdateView();
// A view in the address fragment (from a reload or a shared link) wins over the saved view mode.
const linkedView = readViewFragment(location.hash);
let startDimension = linkedView?.dimension ?? null;
if (linkedView) {
  if (linkedView.mode) state.preferredMode = linkedView.mode;
  cameras.set(linkedView.dimension, linkedView);
}
let viewUrlTimer = null;
const overlay = new Overlay(context, state, { visible: isVisible, hulls: overheadShips });
const followCamera = new FollowCamera(state, {
  heightAt: (x, z) => terrainHeightAt(x, z),
  relayout: () => updateViewMode(currentDimension(), true),
  reducedMotion: () => reducedMotion.matches,
  lead: leadFollowedTerrain
});
const zoom = new ZoomMotion(state, {
  heightAt: (x, z) => terrainHeightAt(x, z),
  relayout: () => updateViewMode(currentDimension(), true),
  reducedMotion: () => reducedMotion.matches,
  // A zoom while following a craft sets the framing that Adaptive zoom and the follow cameras keep.
  settled: startScale => {
    followCamera.zoomed(startScale);
    if (followCamera.animated) invalidateMap();
  }
});
// A released pan glides briefly (camera.js), except under a follow camera or with reduced motion.
const momentum = new PanMomentum();
const instruments = new FlightInstruments(elements["flight-instruments"]);
let viewPresentation = "";
let appliedPreference = null;
const live = { current: null, previous: null, trail: null, requestedTrail: null, available: true };
const terrainFeed = { part: "terrain", etag: null };
const modelFeed = { part: "models", etag: null };
// One cumulative material table for the tab. `banks` holds the validator of each scoped response,
// `attempted` when each unresolved key may be requested again, and `liveAt` when the live bank is due.
const materialFeed = { table: null, banks: new Map(), attempted: new Map(), liveAt: 0, scoped: true, available: true };
const atlasFeed = { dimensions: new Map(), etag: null, source: null,
  available: true, paged: true, dimension: null, index: null, loaded: false, initialView: null };
// `kept` tracks planned pages waiting for, being read from or already looked up in the terrain kept
// in the browser (showKeptPages), and how many are read at once: overview pages decode quickly.
const atlasPages = { scopes: [], pages: new Map(), visible: null, relief: null, revision: 0,
  kept: { queue: new Map(), reading: new Set(), tried: new Set(), concurrency: 24 } };
const detailIndex = { sample: null, dimension: null, retryAt: 0, available: true };
// `pressured` holds wanted pages evicted under the cache budget, with when each may be fetched again.
// `inView` holds the planned pages the view shows, which must arrive before its detail changes (DetailHold).
const detailFeed = { scopes: [], inView: [], pages: new Map(), pressured: new Map(), recent: new Map(), visible: null,
  coverage: null, revision: 0, handoff: null,
  available: true, surfaceAvailable: true, tier: "overview", tierDimension: null,
  kept: { queue: new Map(), reading: new Set(), tried: new Set(), concurrency: 6 } };
const diagnostics = { scope: null, sample: null, visible: null, unavailable: false, delayed: false };
let relief = null;
let reliefUnavailable = false;
let reliefLost = false;
// A view restored after a browser map update keeps its height until the 3D view takes over.
let restoringUpdateRelief = false;
let tileView = null;
// Map colours matched to block textures, learned from the detail tiles drawn (terrain-detail.js).
const textureColors = new TextureColors();
let observedTiles = null;
let paletteTimer = 0;
// The saved detail drawn, swapped per view once the wanted detail is ready (terrain-detail.js).
const detailHold = new DetailHold();
let detailHoldTimer = 0;
let drawnDetailState = null;
// Explore's timed hand-over between the overhead map and 3D (camera.js).
const exploreSwap = new ExploreSwap();
let swapCapable = false;
let overheadTextureActive = false;
let reliefBuilding = false;
let overheadBuilding = false;
let terrainPlan = null;
// The camera of the last 3D render, so a frame that repeats it can spend longer building terrain.
let renderedCamera = null;
// Whether the 3D view can be shown, so a zoom destination can be planned in its projection.
let reliefCapable = false;
// The camera's motion, so terrain is requested for where the view is heading.
const terrainMotion = new TerrainMotion();
let splitMap = true;
let mapEtag = null;

const access = readAccessKeys();
const key = access.key;
let worldReady = false;
const session = createSession({ key, onDenied: loseAccess });
// Saved terrain kept in this browser between visits, for the world identified by `keptWorld`.
const terrainStore = new TerrainStore();
const keptWorld = { run: undefined, id: null, waiting: [] };
const entityList = new EntityList(elements, id => selectMarker(id, true));
const rename = new AirshipRenameEditor(elements, {
  key: access.manage, ready: () => worldReady, selectedShip, selectedCraft, onKeyLost: clearManageKey,
  onChange: () => {
    updateEntities(currentDimension());
    invalidateOverlay();
  }
});
const navigation = new MapNavigation({
  session, center: centerOnNavigation, placementPoint: navigationPlacementPoint, invalidated: () => invalidateMap(false),
  onReadDenied: () => session.deny(), onWriteDenied: clearManageKey
});
// Select, drag, nudge and undo navigation items on the map with a management link.
const mapEditor = new MapEditor({
  navigation, canvas,
  elements: { readout: document.getElementById("map-edit-readout"), status: document.getElementById("map-edit-status"),
    deselect: document.getElementById("map-edit-deselect") },
  project: position => screenPoint(state, position.x, position.z, position.y),
  unproject: (point, y) => worldPoint(state, point.x, point.y, y),
  terrainPoint: navigationPlacementPoint, groundAt: (x, z) => terrainHeightAt(x, z),
  threeD: () => state.mode === "3d", scale: () => state.camera.scale
});
// Printable SID, STAR and approach charts, opened by an `observatory:open-chart` event. Reads use the map key.
new ChartViewer({ session, onDenied: () => session.deny() });
// Go to points and survey areas picked on the map for the ship panel. A pick only reads coordinates.
const mapPick = new MapPick({ banner: document.getElementById("map-pick"), map: elements.map,
  worldAt: navigationPlacementPoint, invalidated: () => invalidateMap(false), onStart: () => navigation.stopPlacement() });
const shipControls = new ShipControls(document.getElementById("ship-controls"), {
  session, navigation, picker: mapPick, managementKey: () => rename.key, onKeyLost: clearManageKey,
  invalidated: () => invalidateMap(false)
});
const webUpdate = new WebUpdate({
  session, managementKey: () => rename.key, saveView: saveViewForUpdate,
  hasEdits: () => navigation.hasOpenEdit() || mapEditor.busy || Boolean(rename.id || rename.request),
  canPoll: () => worldReady && !session.paused()
});
// Biomes, structures and slime chunks predicted from the world seed, drawn on the 2D map. The server
// answers only the management link unless it shares the seed explorer (seed-explorer.js).
let seedPanel = null;
let seedShown = false;
const seedExplorer = new SeedExplorer({
  keys: () => ({ manage: rename.key, key }), invalidate: () => invalidateMap(false),
  changed: () => {
    seedPanel?.refresh();
    // Predictions are something to see where no terrain is sampled yet.
    if (seedExplorer.active !== seedShown) {
      seedShown = seedExplorer.active;
      if (currentDimension()) updateCoverage(currentDimension());
    }
  }
});
seedPanel = new SeedPanel(seedExplorer, {
  center: (x, z) => centerOnNavigation({ x, z }), twoD: () => state.mode === "2d"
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
  detailIndex: createFeed(session, { name: "detailIndex", cycle: pollDetailIndex, interval: detailIndexInterval,
    timeout: 5000, priority: "low", checkRun: true, backoff: 4,
    wanted: () => !!detailIndex.dimension && detailIndex.available }),
  // Once per listener run: which world this is, so terrain kept in the browser belongs to it.
  world: createFeed(session, { name: "world", cycle: pollWorld, interval: 30000, timeout: 5000, checkRun: true,
    backoff: 4, wanted: () => worldReady && terrainStore.supported && keptWorld.run !== session.run }),
};
const atlasLanes = new PageLanes(atlasLaneCount, index => createFeed(session, { name: "atlasPages" + index,
  cycle: request => pollAtlasPage(request, atlasLanes.lanes[index]), interval: pollInterval, timeout: 5000,
  priority: "low", checkRun: true, backoff: 8, wanted: () => wantsAtlas() && atlasFeed.paged }));
const detailRequests = new PageLanes(detailLanes, index => createFeed(session, { name: "details" + index,
  cycle: request => pollDetails(request, detailRequests.lanes[index]), interval: pollInterval, priority: "low",
  checkRun: true, backoff: 8, wanted: () => detailFeed.available }));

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
    syncNavigation();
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
  webUpdate.sync();
  const restored = restoreUpdateView(run);
  const preferred = [startDimension, "minecraft:overworld"].find(id => id && next.has(id)) ?? next.keys().next().value;
  startDimension = null;
  if (restored) {
    // restoreUpdateView placed the camera and refreshed the panels.
  } else if (!next.has(state.dimension)) {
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
  if (state.firstFit && !atlasFeed.loaded && !atlasFeed.initialView && currentDimension() && !state.cameraRestored) {
    atlasFeed.initialView = { ...state.camera, dimension: state.dimension };
  }
  feeds.world.sync();
  syncAtlas();
  syncMapLayers();
}

/**
 * Learns the world's ID for this listener run (navigation responses carry it) and opens the
 * terrain kept in the browser for that world. A different world clears what was kept.
 */
async function pollWorld(request) {
  const run = session.run;
  const dimension = state.dimension ?? "minecraft:overworld";
  try {
    const response = await request.fetch("/api/v1/markers?" + new URLSearchParams({ dimension }));
    if (response.status === 503) return pollInterval;
    if (!response.ok) {
      // Without navigation routes there is no world identity, so nothing is kept.
      if (response.status === 404) keptWorld.run = run;
      return response.status === 404 ? null : undefined;
    }
    const data = await request.json(response);
    keptWorld.run = run;
    keptWorld.id = typeof data?.worldId === "string" && uuid.test(data.worldId) ? data.worldId : null;
    if (keptWorld.id && await terrainStore.open(keptWorld.id) && keptWorld.run === session.run) {
      // Show kept pages for the current plan.
      terrainPlan = null;
      invalidateMap();
    }
    showKeptTerrain();
    return null;
  } finally {
    for (const resolve of keptWorld.waiting.splice(0)) resolve();
  }
}

/** Shows Settings → Terrain in this browser while the store is open, with how much it holds. */
async function showKeptTerrain() {
  const section = elements["terrain-store"];
  section.hidden = !terrainStore.ready;
  if (section.hidden || !elements["map-settings"].open) return;
  const usage = await terrainStore.usage();
  if (!usage) return;
  const megabytes = usage.bytes / (1024 * 1024);
  setText(elements["terrain-store-usage"], usage.entries
    ? (megabytes < .1 ? "< 0.1" : megabytes.toFixed(1)) + " MB · " + formatNumber(usage.entries)
      + (usage.entries === 1 ? " page" : " pages") : "Empty");
}

async function clearKeptTerrain() {
  const button = elements["terrain-store-clear"];
  button.disabled = true;
  const cleared = await terrainStore.clear();
  // Pages read this visit may be kept again once the server sends them anew.
  for (const pages of [atlasPages, detailFeed]) pages.kept.tried.clear();
  button.disabled = false;
  setText(elements["terrain-store-status"], cleared ? "Cleared. Terrain on screen stays until you leave the map."
    : "This browser did not allow the terrain to be cleared.");
  showKeptTerrain();
}

/** Resolves once this listener run's world is known, or after `millis`, so kept terrain can be read. */
function worldIdentified(millis) {
  if (!terrainStore.supported || keptWorld.run === session.run) return Promise.resolve();
  return new Promise(resolve => {
    keptWorld.waiting.push(resolve);
    setTimeout(resolve, millis);
  });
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
  atlasLanes.stop();
  detailRequests.stop();
  detailFeed.available = true;
  feeds.terrain.stop();
  feeds.models.stop();
  terrainFeed.etag = modelFeed.etag = null;
  atlasFeed.etag = null;
  materialFeed.banks.clear();
  materialFeed.attempted.clear();
  materialFeed.liveAt = 0;
  materialFeed.scoped = true;
  if (atlasFeed.index) atlasFeed.index.etag = null;
  if (detailIndex.sample) detailIndex.sample.etag = null;
  for (const page of atlasPages.pages.values()) {
    page.retryAt = 0;
    page.etag = null;
  }
  detailFeed.scopes = [];
  detailFeed.inView = [];
  detailFeed.pressured.clear();
  detailFeed.surfaceAvailable = true;
  detailFeed.tier = "overview";
  detailFeed.tierDimension = null;
  terrainPlan = null;
  detailIndex.dimension = null;
  detailIndex.retryAt = 0;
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
    webUpdate.sync();
    syncMapLayers();
    rename.update(selectedShip());
    syncTelemetry();
    syncMaterials();
    syncAtlas();
    atlasLanes.stop();
    updateDetailScope();
    updateDiagnosticsScope();
    syncNavigation();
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
  if (response.status === 200 || response.status === 304) seedExplorer.offer(response.headers.get("X-Observatory-Seed"));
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
  let index = atlasFeed.index?.dimension === dimension ? atlasFeed.index : null;
  const paged = atlasFeed.paged;
  request.settle(syncAtlas);
  const target = paged ? "/api/v1/atlas-index?" + new URLSearchParams({ dimension }) : "/api/v1/atlas";
  // A reopened map shows the explored overview kept in the browser at once, then asks whether it changed.
  if (paged && !index) {
    const kept = await keptTerrain(request, dimension, target);
    const next = kept && readAtlasIndex(kept.data, dimension, null, kept.etag);
    if (next && wantsAtlas()) {
      atlasFeed.index = index = next;
      atlasIndexReceived();
    }
  }
  const response = await request.fetch(target, paged ? index?.etag : atlasFeed.etag);
  let delay = atlasInterval;
  if (response.status === 404) {
    if (paged) {
      atlasFeed.paged = false;
      delay = 0;
    } else atlasFeed.available = false;
  }
  if (response.status === 503) delay = pollInterval;
  if (response.status === 304 && paged) terrainStore.touch(target);
  if (!response.ok) return delay; // Includes an unchanged 304 response and a temporary 503 while loading.
  const source = await request.text(response, maximumArchiveBytes);
  if (source === null || !wantsAtlas()) return delay;
  const etag = response.headers.get("ETag");
  if (paged) {
    const next = readAtlasIndex(JSON.parse(source), dimension, index, etag);
    if (!next) return delay;
    atlasFeed.index = next;
    terrainStore.write(dimension, target, etag, source);
  } else {
    if (source === atlasFeed.source) {
      atlasFeed.etag = etag;
      return delay;
    }
    const dimensions = readArchive(JSON.parse(source), atlasFeed.dimensions);
    if (!dimensions) return delay;
    Object.assign(atlasFeed, { dimensions, source, etag });
  }
  atlasIndexReceived();
  return delay;
}

/** Applies a new explored-overview index: the first one fits the view unless the camera was placed. */
function atlasIndexReceived() {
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
}

/**
 * The response kept in the browser for `path` (terrain-store.js), with its parsed `data`, or null.
 * Waits briefly for the store to open on the first read of a visit, and returns null if `request`
 * was superseded or the kept body no longer parses.
 */
async function keptTerrain(request, dimension, path) {
  if (!terrainStore.supported) return null;
  await worldIdentified(storeOpenWait);
  await terrainStore.settled(storeOpenWait);
  const kept = await terrainStore.read(dimension, path);
  if (!kept || !request.current()) return null;
  try {
    return { ...kept, data: JSON.parse(kept.body) };
  } catch {
    return null;
  }
}

function visibleAtlasScopes(index, projection, scene = state) {
  if (scene.camera.scale * archivePageSize * 16 < archivePagePixels) return [];
  const candidates = [];
  const append = (x, z, tile) => {
    const distance = projection(x, z, archivePageSize, tile.lowest, tile.highest, 48);
    if (Number.isFinite(distance)) candidates.push({ x, z, distance });
  };
  if (index.previewSize === archivePageSize) {
    const { minX, minZ, maxX, maxZ } = viewportPages(scene, archivePageSize, index.lowest, index.highest, 48);
    const slots = ((maxX - minX) / archivePageSize + 1) * ((maxZ - minZ) / archivePageSize + 1);
    if (slots < index.previews.size) {
      for (let z = minZ; z <= maxZ; z += archivePageSize) for (let x = minX; x <= maxX; x += archivePageSize) {
        const tile = index.previews.get(x + "/" + z);
        if (tile) append(x, z, tile);
      }
    } else for (const tile of index.previews.values()) append(tile.x, tile.z, tile);
  } else {
    const origin = (position, size) => Math.floor(position / size) * size;
    const x = origin(scene.camera.x / 16, archivePageSize), z = origin(scene.camera.z / 16, archivePageSize);
    for (let dz = -4; dz <= 4; dz++) for (let dx = -4; dx <= 4; dx++) {
      const pageX = x + dx * archivePageSize, pageZ = z + dz * archivePageSize;
      if (pageX > index.maxX || pageZ > index.maxZ || pageX + archivePageSize <= index.minX
          || pageZ + archivePageSize <= index.minZ) continue;
      const preview = index.previews.get(origin(pageX, index.previewSize) + "/" + origin(pageZ, index.previewSize));
      if (preview) append(pageX, pageZ, preview);
    }
  }
  // Enough pages to cover the view, so a zoomed-out view has no coarse ring beyond a fixed count.
  const budget = atlasPageBudget(state.view, terrainQuality[settings.terrain]);
  return candidates.sort((a, b) => a.distance - b.distance).slice(0, budget).map(({ x, z }) => {
    const { dimension } = index;
    return { id: x + "/" + z, x, z, dimension, query: "?" + new URLSearchParams({ dimension, x, z }) };
  });
}

function updateAtlasScope(projection, plan) {
  const index = atlasFeed.paged && atlasFeed.index?.dimension === state.dimension ? atlasFeed.index : null;
  const scopes = index?.count ? visibleAtlasScopes(index, plan.projection, plan.scene) : [];
  atlasPages.scopes = scopes;
  // A page in flight finishes and stays cached while it leaves the plan, unless it is far off screen.
  if (!wantsAtlas() || atlasLanes.scopes().some(page => page.dimension !== state.dimension)) atlasLanes.stop();
  if (scopes.length && wantsAtlas()) {
    showKeptPages(atlasPages, scopes, scope => "/api/v1/atlas-region" + scope.query, installKeptAtlasPage,
      scheduleAtlasPages);
    if (!zoom.active) {
      cancelDistantPages(atlasLanes, plan.projection, () => [archivePageSize, index.lowest, index.highest], scopes);
    }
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
  if (sameList(previous?.pages, pages)) {
    if (previous.index !== index) atlasPages.visible = { ...index, index, pages, tiles: previous.tiles, regions: previous.regions };
    return;
  }
  const tiles = new Map(), regions = new Map();
  for (const page of pages) {
    for (const [id, tile] of page.tiles) tiles.set(id, tile);
    for (const [id, region] of page.regions) regions.set(id, region);
  }
  atlasPages.visible = { ...index, index, pages, tiles, regions };
}

/**
 * The overview tiles the 3D view draws: every visible page, or for a view wider than the 3D
 * budget the pages nearest the camera, so the far edge falls back to the coarse preview.
 */
function reliefArchiveTiles(archive) {
  const pages = archive?.pages;
  if (!pages || pages.length <= reliefArchivePages) return archive?.tiles;
  const side = archivePageSize * 16;
  const centerX = Math.floor(state.camera.x / side), centerZ = Math.floor(state.camera.z / side);
  const cached = atlasPages.relief;
  if (cached?.source === archive && cached.x === centerX && cached.z === centerZ) return cached.tiles;
  const distance = page => Math.hypot((page.x + archivePageSize / 2) * 16 - state.camera.x,
    (page.z + archivePageSize / 2) * 16 - state.camera.z);
  const nearest = [...pages].sort((a, b) => distance(a) - distance(b)).slice(0, reliefArchivePages)
    .sort((a, b) => a.z - b.z || a.x - b.x);
  let tiles = cached?.pages && sameList(cached.pages, nearest) ? cached.tiles : null;
  if (!tiles) {
    tiles = new Map();
    for (const page of nearest) for (const [id, tile] of page.tiles) tiles.set(id, tile);
  }
  atlasPages.relief = { source: archive, x: centerX, z: centerZ, pages: nearest, tiles };
  return tiles;
}

function scheduleAtlasPages() {
  if (!atlasPages.scopes.length || !wantsAtlas()) return;
  const next = Math.min(...atlasPages.scopes.filter(scope => !atlasLanes.has(scope.query))
    .map(scope => atlasPages.pages.get(scope.query)?.retryAt ?? 0));
  if (Number.isFinite(next)) atlasLanes.expedite(Math.max(0, next - performance.now()));
}

async function pollAtlasPage(request, lane) {
  const scope = nextTerrainPage(atlasPages, atlasLanes, candidate => atlasPages.pages.get(candidate.query)?.retryAt ?? 0);
  if (!scope) {
    request.settle(scheduleAtlasPages);
    return null;
  }
  const previous = atlasPages.pages.get(scope.query);
  atlasLanes.claim(lane, scope);
  let page = previous ?? scope;
  request.settle(delay => {
    atlasLanes.release(lane, scope);
    page.retryAt = performance.now() + delay;
    retainAtlasPage(page);
    scheduleAtlasPages();
    if (page !== previous) {
      atlasPages.revision++;
      invalidateMap();
    }
    updateLoading();
  });
  const path = "/api/v1/atlas-region" + scope.query;
  const response = await request.fetch(path, previous?.etag);
  if (response.status === 304) terrainStore.touch(path);
  if (response.status === 304 || response.status === 404) return atlasInterval;
  if (!response.ok) return;
  const source = await request.text(response, maximumArchiveBytes);
  if (source === null) return;
  const etag = response.headers.get("ETag");
  const received = readAtlasPage(JSON.parse(source), scope, previous, etag);
  if (received) {
    page = received;
    terrainStore.write(scope.dimension, path, etag, source);
  }
  return atlasInterval;
}

/** Caches an overview page, evicting the least recently refreshed pages outside the plan. */
function retainAtlasPage(page) {
  atlasPages.pages.delete(page.query);
  atlasPages.pages.set(page.query, page);
  const capacity = atlasPageBudget(state.view, terrainQuality[settings.terrain]) + spareArchivePages;
  const active = new Set(atlasPages.scopes.map(candidate => candidate.query));
  for (const query of [...atlasPages.pages.keys()]) {
    if (atlasPages.pages.size <= capacity) break;
    if (!active.has(query)) atlasPages.pages.delete(query);
  }
}

/** The next page of `pages`' plan for a lane of `lanes` to load, or undefined when none is due. */
function nextTerrainPage(pages, lanes, retryAt) {
  return nextPage(pages.scopes, { retryAt, now: performance.now(),
    loading: scope => lanes.has(scope.query) || pages.kept.queue.has(scope.query),
    loaded: scope => !!pages.pages.get(scope.query)?.tiles });
}

/**
 * Shows the pages of a plan that the browser kept from an earlier visit (terrain-store.js) while
 * the lanes revalidate them with the server. Each planned page that is not in memory is read from
 * the store once per visit; `install(scope, kept)` decodes and caches it. `alternate(scope)` may
 * name another page that also serves it, read when the planned one was not kept. A lane does not
 * request a page while it is being read.
 */
function showKeptPages(pages, scopes, path, install, reschedule, alternate = () => null) {
  if (!terrainStore.ready) return;
  const { queue, reading, tried } = pages.kept;
  const shown = scope => !!pages.pages.get(scope.query)?.tiles;
  const planned = new Set(scopes.map(scope => scope.query));
  for (const [query, target] of queue) if (!planned.has(query) && !reading.has(target.query)) queue.delete(query);
  // Only pages the store holds wait for it; the lanes fetch the rest straight away. Like the
  // lanes, the store gives light surfaces first, then full relief. A surface page that was not
  // kept waits for its kept full form, which covers it.
  for (const scope of scopes) {
    if (shown(scope) || queue.has(scope.query) || tried.has(scope.query)) continue;
    const other = alternate(scope);
    const target = terrainStore.has(path(scope)) ? scope
      : other && !shown(other) && terrainStore.has(path(other)) ? other : null;
    if (target) queue.set(scope.query, target);
  }
  // A few reads at a time in the plan's order, so the nearest pages decode and show first.
  for (const scope of scopes) {
    if (reading.size >= pages.kept.concurrency) break;
    const target = queue.get(scope.query);
    if (!target || reading.has(target.query)) continue;
    if (tried.size >= maximumKeptReads) tried.clear();
    tried.add(scope.query);
    tried.add(target.query);
    reading.add(target.query);
    terrainStore.read(target.dimension, path(target)).then(kept => {
      reading.delete(target.query);
      for (const [query, waiting] of queue) if (waiting.query === target.query) queue.delete(query);
      if (kept && target.dimension === state.dimension && !shown(target) && !session.denied) {
        try {
          if (install(target, kept)) invalidateMap();
        } catch {
          // A kept page that no longer decodes is fetched again like any missing page.
        }
      }
      showKeptPages(pages, pages.scopes, path, install, reschedule, alternate);
      reschedule();
      updateLoading();
    });
  }
}

/**
 * The saved-detail tier of `scene`, the view on screen or one the planner looks ahead to, from its
 * on-screen block size (terrain-detail.js). The current tier is kept a little past its threshold.
 */
function detailTier(scene = state) {
  const previous = detailFeed.tierDimension === state.dimension ? detailFeed.tier : "overview";
  return terrainTier({ pixels: terrainPixelScale(scene), threeD: scene.mode === "3d",
    quality: terrainQuality[settings.terrain], previous });
}

/** Whether saved detail is shown in `scene`. */
function detailEnabled(scene = state) {
  return detailTier(scene) !== "overview";
}

/** Whether `scene` uses block surfaces without full relief. */
function surfaceDetail(scene = state) {
  return detailTier(scene) !== "relief";
}

/** Device pixels per block on the terrain canvas, including the 3D render resolution. */
function terrainPixelScale(scene = state) {
  const resolution = scene.mode === "3d" ? Number(settings.resolution) / 100 : 1;
  return scene.camera.scale * state.view.pixelRatio * resolution;
}

/**
 * Saved detail in the current dimension from the detail index: chunk ids and page origins. Drawn
 * detail blends into the overview only toward these, where more detail lies beyond what is drawn.
 */
function savedDetail() {
  const sample = detailIndex.sample;
  if (!sample || sample.dimension !== state.dimension) return null;
  sample.saved ??= { chunks: new Set(sample.pages.flatMap(page => page.chunks)),
    pages: new Set(sample.pages.map(page => page.x + "/" + page.z)) };
  return sample.saved;
}

/** How long new terrain fades in over the coarser level: not at all with the reduced-motion preference. */
function terrainFadeMillis() {
  return reducedMotion.matches ? 0 : fadeMillis;
}

/** The surface mesh step, in blocks, for the current terrain pixel scale. */
function terrainSurfaceStep() {
  const pixels = terrainPixelScale();
  return pixels >= .9 ? 1 : pixels >= .4 ? 2 : 4;
}

function overheadTextures() {
  return state.camera.scale * state.view.pixelRatio >= overheadTextureScale;
}

function surfacePage(page) {
  if (!detailFeed.surfaceAvailable) return page;
  // A full page already holds the surface: requesting the lighter profile again would replace it.
  if (fullPageCovers(page, detailFeed.pages.get(page.query))) return page;
  return { ...page, surface: true, fullQuery: page.query, query: page.query + "&profile=surface" };
}

function fullPageCovers(page, full) {
  return full?.tiles?.size && (!page.chunks || page.chunks.every(id => full.tiles.has(id)));
}

function terrainFocus() {
  const focus = state.zoomFocus;
  return focus?.until > performance.now() ? focus : null;
}

/** The projection a zoom destination uses: Explore tilts and leaves the overhead map as it zooms. */
function poseAt(scale) {
  if (state.preferredMode !== "explore") return null;
  const pose = explorePose(scale, state.overviewScale, exploreSwap.target === 1);
  return { mode: reliefCapable && pose.threeD ? "3d" : "2d", tilt: reliefCapable ? pose.tilt : overheadTilt, azimuth: 0 };
}

/**
 * Where terrain is requested for: the view a zoom in progress settles at, or the view on screen,
 * with pages the camera's motion is about to reveal ranked next (terrain-schedule.js). `scene` is
 * that view, `projection` ranks pages for it, and `enabled` and `surface` are its detail tier.
 */
function terrainPlanning(focus, now = performance.now()) {
  const scene = zoom.destination(poseAt) ?? state;
  const target = scene === state ? detailProjection(focus) : pageProjection(scene, focus);
  const ahead = terrainMotion.predict(scene.camera, state.view, now);
  const projection = ahead ? leadingProjection(target, pageProjection({ ...scene, camera: ahead }, null),
    Math.hypot(state.view.width, state.view.height)) : target;
  // Planning changes with the destination and the direction of travel, not only the camera.
  const key = [scene === state ? 0 : Math.round(Math.log(scene.camera.scale) * 20), scene.mode,
    ahead ? Math.round(Math.atan2(ahead.z - scene.camera.z, ahead.x - scene.camera.x) * 4) : null];
  return { scene, projection, enabled: detailEnabled(scene), surface: surfaceDetail(scene), key: key.join() };
}

function updateTerrainView(dimension) {
  const { camera, view, mode } = state;
  const enabled = detailEnabled();
  const surface = surfaceDetail();
  const focus = terrainFocus();
  const plan = terrainPlanning(focus);
  const inputs = [state.dimension, dimension?.tiles, mode, view.width, view.height, view.pixelRatio,
    settings.terrain, settings.resolution,
    atlasFeed.index, atlasFeed.dimensions, atlasPages.revision, detailIndex.sample,
    detailIndex.available, detailFeed.revision, detailFeed.surfaceAvailable, detailFeed.available,
    worldReady, session.denied, document.hidden, surface, enabled, focus?.x, focus?.y, plan.key];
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
  updateAtlasScope(projection, plan);
  updateDetailScope(plan);
  const visible = visibleDetail(projection, dimension, detailFeed.visible);
  if (detailFeed.visible !== visible) {
    detailFeed.visible = visible;
    updatePanels();
  }
}

function detailProjection(focus = terrainFocus()) {
  return pageProjection(state, focus);
}

/**
 * Aborts pages in flight that left the plan and its view by a wide margin, so a large move loads
 * the newly visible area first. `extent(page)` returns [side, lowest, highest, centred]. A page
 * still in `planned` keeps loading: the plan ranks pages with their own height estimates, and
 * cancelling one it still wants only asks for it again on the next frame.
 */
function cancelDistantPages(lanes, projection, extent, planned) {
  const wanted = new Set(planned.map(scope => scope.query));
  for (const page of lanes.scopes()) {
    if (page.dimension === state.dimension && wanted.has(page.query)) continue;
    const [side, lowest, highest, centered = false] = extent(page);
    const offset = centered ? side / 2 : 0;
    if (page.dimension !== state.dimension
        || !Number.isFinite(projection(page.x - offset, page.z - offset, side, lowest, highest, 160))) {
      lanes.cancel(page.query);
    }
  }
}

function updateDetailIndex(dimension) {
  if (dimension !== detailIndex.dimension) {
    feeds.detailIndex.stop();
    detailIndex.dimension = dimension;
  }
  if (dimension && detailIndex.available) {
    // Zooming out of detail and back in keeps the index's own refresh interval.
    const wait = dimension === detailIndex.sample?.dimension ? detailIndex.retryAt - performance.now() : 0;
    feeds.detailIndex.schedule(Math.max(0, wait));
  }
}

async function pollDetailIndex(request) {
  const dimension = detailIndex.dimension;
  const previous = detailIndex.sample;
  request.settle(delay => {
    if (delay === null) return;
    detailIndex.retryAt = performance.now() + delay;
    feeds.detailIndex.sync(delay);
  });
  const url = "/api/v1/detail-index?" + new URLSearchParams({ dimension });
  let current = previous?.dimension === dimension ? previous : null;
  // The saved-detail index kept in the browser lets kept pages show at once while it revalidates.
  if (!current) {
    const kept = await keptTerrain(request, dimension, url);
    const data = kept?.data;
    if (data && validDetailIndex(data, dimension) && detailIndex.dimension === dimension) {
      current = detailIndex.sample = { dimension, pages: indexedPages(dimension, data.tiles), source: kept.body,
        etag: kept.etag };
      invalidateMap();
    }
  }
  const response = await request.fetch(url, current?.etag ?? null);
  if (response.status === 404) {
    detailIndex.available = false;
    detailIndex.sample = null;
    invalidateMap();
    return null;
  }
  if (response.status === 503) return pollInterval;
  if (response.status === 304) terrainStore.touch(url);
  if (!response.ok) return;
  const source = await request.text(response, maximumDetailIndexBytes);
  if (source === null) return;
  const etag = response.headers.get("ETag");
  terrainStore.write(dimension, url, etag, source);
  if (current?.source === source) {
    current.etag = etag;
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

function visibleDetailScopes({ projection, surface }) {
  const dimension = state.dimension;
  const indexed = detailIndex.sample?.dimension === dimension ? detailIndex.sample.pages : null;
  if (!detailIndex.available && !indexed) {
    const chunk = value => Math.max(-maximumChunkCoordinate, Math.min(maximumChunkCoordinate, Math.round(value / 64) * 4));
    const focus = terrainFocus();
    const point = focus ? worldPoint(state, focus.x, focus.y) : state.camera;
    const page = detailPage(dimension, chunk(point.x), chunk(point.z), null);
    const preview = surfacePage(page);
    detailFeed.inView = [surface ? preview : page];
    return surface || preview === page ? [preview] : [preview, page];
  }
  detailFeed.inView = [];
  if (!indexed?.length) return [];
  const coverage = detailCoverage(indexed, currentArchive()?.tiles, currentDimension()?.tiles);
  const candidates = [];
  for (const { page, low, high } of coverage) {
    const resident = detailFeed.pages.get(page.query) ?? detailFeed.pages.get(page.query + "&profile=surface");
    const estimateLow = Number.isFinite(low) ? low : resident?.lowest;
    const estimateHigh = Number.isFinite(high) ? high : resident?.highest;
    const lowest = Number.isFinite(estimateLow) ? estimateLow - 32 : -64;
    const highest = Number.isFinite(estimateHigh) ? estimateHigh + 24 : 320;
    // Plan only the chunks a page actually holds, so a sparse page off screen is not requested.
    const width = page.maxX - page.minX + 1, depth = page.maxZ - page.minZ + 1;
    const visible = projection(page.minX, page.minZ, width, lowest, highest, 0, depth);
    const distance = Number.isFinite(visible) ? visible : projection(page.minX, page.minZ, width, lowest, highest, 96, depth);
    if (Number.isFinite(distance)) candidates.push({ page, distance, inView: Number.isFinite(visible) });
  }
  const quality = terrainQuality[settings.terrain];
  const ordered = candidates.sort((a, b) => Number(b.inView) - Number(a.inView) || a.distance - b.distance);
  const visible = ordered.filter(page => page.inView).slice(0, quality.pages).map(({ page }) => page);
  const ahead = ordered.filter(page => !page.inView).slice(0, Math.min(3, quality.pages - visible.length))
    .map(({ page }) => surfacePage(page));
  detailFeed.inView = surface ? visible.map(surfacePage) : visible;
  if (surface) return [...detailFeed.inView, ...ahead];
  // Fill the viewport quickly with surfaces, then refine every visible page inside the budget.
  // Off-screen prefetch never takes a relief slot needed on screen.
  return [...visible.map(surfacePage).filter(page => page.surface), ...visible, ...ahead];
}

function updateDetailScope(plan = terrainPlanning(terrainFocus())) {
  const active = worldReady && !session.paused() && !!state.dimension && detailFeed.available;
  const dimension = active && plan.enabled ? state.dimension : null;
  updateDetailIndex(dimension);
  detailFeed.inView = [];
  detailFeed.scopes = dimension ? visibleDetailScopes(plan) : [];
  // Cache eviction prefers pages the plan stopped asking for longest ago.
  const now = performance.now();
  for (const scope of detailFeed.scopes) {
    const page = detailFeed.pages.get(scope.query);
    if (page) page.wantedAt = now;
  }
  // A page in flight finishes and stays cached while it leaves the plan, unless it is far off screen.
  if (!active || detailRequests.scopes().some(page => page.dimension !== state.dimension)) detailRequests.stop();
  if (detailFeed.scopes.length) {
    showKeptPages(detailFeed, detailFeed.scopes, scope => "/api/v1/detail" + scope.query, installKeptDetailPage,
      scheduleDetails, fullScope);
    if (!zoom.active) cancelDistantPages(detailRequests, plan.projection, page => [page.size ?? detailRadius * 2 + 1,
      state.camera.y - 48, state.camera.y + 64, !page.size], detailFeed.scopes);
    scheduleDetails();
  }
}

/** Starts idle detail lanes when a planned page is due, without waiting on a page another lane loads. */
function scheduleDetails() {
  if (!detailFeed.scopes.length) return;
  const next = Math.min(...detailFeed.scopes.filter(scope => !detailRequests.has(scope.query)).map(detailRetryAt));
  if (Number.isFinite(next)) detailRequests.expedite(Math.max(0, next - performance.now()));
}

function detailRetryAt(scope) {
  if (scope.surface && fullPageCovers(scope, detailFeed.pages.get(scope.fullQuery))) return Infinity;
  return Math.max(detailFeed.pages.get(scope.query)?.retryAt ?? 0, detailFeed.pressured.get(scope.query) ?? 0);
}

/**
 * The saved detail to draw: the wanted tier and sample once every page planned in view has been
 * answered and their materials asked for, until then the detail already drawn (DetailHold). Pages
 * then appear together, at one level, instead of one by one.
 */
function drawnDetail(now) {
  const wanted = { dimension: state.dimension, tier: detailFeed.tier, sample: currentDetail() };
  const shown = detailHold.update(wanted, () => detailReady(wanted.sample), now);
  const due = detailHold.due;
  if (due !== null && !detailHoldTimer) {
    detailHoldTimer = setTimeout(() => {
      detailHoldTimer = 0;
      // Only a view still holding its detail back needs a frame to take it.
      if (detailHold.due !== null) invalidateMap();
    }, Math.max(0, due - now) + 20);
    updateLoading();
  }
  return shown;
}

/** Whether each planned page in view was answered, failed or waits on the cache budget, and `sample`'s materials were asked for. */
function detailReady(sample) {
  for (const scope of detailFeed.inView) {
    if (detailFeed.pages.has(scope.query) || detailFeed.pressured.has(scope.query)) continue;
    if (scope.surface && fullPageCovers(scope, detailFeed.pages.get(scope.fullQuery))) continue;
    return false;
  }
  if (!sample || !wantsMaterials()) return true;
  const table = materialFeed.table;
  for (const { keys } of sample.origins.values()) for (const key of keys) {
    if (!table?.materials.has(key) && !table?.models.has(key) && !materialFeed.attempted.has(key)) return false;
  }
  return true;
}

/**
 * Caches a received page within the page and byte budgets. Pages outside the plan go first: those
 * not drawn before those on screen, each least recently wanted first. If the plan alone exceeds
 * the budget, distant refinements are dropped and not asked for again until a later refresh, so
 * the cache does not churn every frame.
 *
 * A page that has just arrived was wanted when it was requested. A zoom or pan can move the plan
 * past it while it loads; it stays behind every page wanted longer ago, so it is not evicted on
 * arrival and fetched again when the plan returns to it.
 */
function retainPage(page) {
  detailFeed.pages.delete(page.query);
  detailFeed.pressured.delete(page.query);
  if (!page.surface && page.tiles?.size) {
    const preview = detailFeed.pages.get(page.query + "&profile=surface");
    if (preview?.tiles && [...preview.tiles.keys()].every(id => page.tiles.has(id))) detailFeed.pages.delete(preview.query);
  }
  page.wantedAt = performance.now();
  detailFeed.pages.set(page.query, page);
  let bytes = 0;
  for (const candidate of detailFeed.pages.values()) bytes += candidate.wireBytes ?? 0;
  if (detailFeed.pages.size <= maximumDetailPages && bytes <= maximumDetailCacheBytes) return;
  const wanted = new Set(detailFeed.scopes.map(scope => scope.query));
  const display = detailFeed.visible;
  const outside = [...detailFeed.pages.values()].filter(candidate => !wanted.has(candidate.query))
    .map(candidate => ({ query: candidate.query, drawn: pageInDisplay(candidate, display), wantedAt: candidate.wantedAt ?? 0 }))
    .sort((a, b) => Number(a.drawn) - Number(b.drawn) || a.wantedAt - b.wantedAt);
  const active = [...detailFeed.scopes].reverse();
  const evict = [...outside, ...active.filter(scope => !scope.surface), ...active.filter(scope => scope.surface)];
  for (const candidate of evict) {
    if (detailFeed.pages.size <= maximumDetailPages && bytes <= maximumDetailCacheBytes) break;
    const discarded = detailFeed.pages.get(candidate.query);
    if (!discarded) continue;
    bytes -= discarded.wireBytes ?? 0;
    detailFeed.pages.delete(candidate.query);
    if (wanted.has(candidate.query)) detailFeed.pressured.set(candidate.query, performance.now() + detailInterval * 3);
  }
  while (detailFeed.pressured.size > maximumDetailPages) {
    detailFeed.pressured.delete(detailFeed.pressured.keys().next().value);
  }
}

function pageInDisplay(page, display) {
  return page.dimension === display?.dimension && !!page.tiles
    && [...page.tiles.keys()].some(id => display.tiles.has(id));
}

async function pollDetails(request, lane) {
  const scope = nextTerrainPage(detailFeed, detailRequests, detailRetryAt);
  if (!scope) {
    request.settle(scheduleDetails);
    return null;
  }
  const previous = detailFeed.pages.get(scope.query);
  detailRequests.claim(lane, scope);
  let page = { ...previous, ...scope };
  let handoff = false;
  request.settle(delay => {
    detailRequests.release(lane, scope);
    retainPage({ ...page, retryAt: performance.now() + delay });
    if (detailFeed.available) scheduleDetails();
    if (handoff) scheduleDetailHandoff();
    if (handoff || page.tiles !== previous?.tiles) {
      detailFeed.revision++;
      invalidateMap();
    }
    updateLoading();
  });
  const path = "/api/v1/detail" + scope.query;
  const response = await request.fetch(path, previous?.etag);
  if (scope.surface && (response.status === 400 || response.status === 404)) {
    detailFeed.surfaceAvailable = false;
    detailFeed.scopes = [];
    detailFeed.inView = [];
    invalidateMap();
    return;
  }
  if (response.status === 404) detailFeed.available = false;
  if (response.status === 304) {
    terrainStore.touch(path);
    return detailInterval;
  }
  if (!response.ok) return;
  const source = await request.text(response, maximumDetailBytes);
  if (source === null) return;
  const data = JSON.parse(source);
  if (!validDetailPage(data, scope)) return;
  terrainStore.write(scope.dimension, path, response.headers.get("ETag"), source);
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
  // An unchanged page keeps its identity, so the terrain plan and renderer caches stay as they are.
  page = previous?.tiles && sameEntries(previous.tiles, tiles) ? { ...previous, ...scope, etag: response.headers.get("ETag") }
    : { ...scope, etag: response.headers.get("ETag"), tiles, ...terrainMetadata(tiles),
      capturedAt: performance.now(), wireBytes: source.length };
  return detailInterval;
}

/**
 * Caches a saved-detail page kept in the browser from an earlier visit. It counts as older than
 * any page fetched in this visit, and is due for revalidation at once.
 */
function installKeptDetailPage(scope, kept) {
  const data = JSON.parse(kept.body);
  if (!validDetailPage(data, scope)) return false;
  const counterpart = detailFeed.pages.get(scope.fullQuery ?? scope.query + "&profile=surface");
  const tiles = readTiles(data.tiles, maximumDetailTiles, new Map(counterpart?.tiles), scope);
  if (!tiles.size) return false;
  retainPage({ ...scope, etag: kept.etag, tiles, ...terrainMetadata(tiles), capturedAt: -1,
    wireBytes: kept.body.length, retryAt: 0 });
  detailFeed.revision++;
  return true;
}

/** Caches an overview page kept in the browser from an earlier visit, due for revalidation at once. */
function installKeptAtlasPage(scope, kept) {
  const page = readAtlasPage(JSON.parse(kept.body), scope, null, kept.etag);
  if (!page?.tiles?.size) return false;
  page.retryAt = 0;
  retainAtlasPage(page);
  atlasPages.revision++;
  return true;
}

/** The full-relief form of a planned surface page, which also covers the surface. */
function fullScope(scope) {
  if (!scope.surface) return null;
  const { surface, fullQuery, ...rest } = scope;
  return { ...rest, query: fullQuery };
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

/**
 * The saved detail to draw: whole pages near the view, grouped by page origin, newest capture
 * last so its tiles win. Pages are kept ready a little beyond the screen; the renderers clip their
 * own draws. Returns the previous value when nothing changed, so renderer caches survive.
 */
function visibleDetail(projection, live, previous) {
  if (!live || !detailEnabled()) return null;
  const previousOrigins = previous?.dimension === state.dimension ? previous.origins : null;
  const groups = new Map();
  for (const page of detailFeed.pages.values()) {
    if (page.dimension !== state.dimension || !page.tiles?.size) continue;
    const id = page.fullQuery ?? page.query;
    const retained = previousOrigins?.has(id);
    const side = page.size ?? detailRadius * 2 + 1;
    const start = page.size ? 0 : detailRadius;
    const lowest = Number.isFinite(page.lowest) ? page.lowest : state.camera.y;
    const highest = Number.isFinite(page.highest) ? page.highest : lowest;
    const inView = Number.isFinite(projection(page.x - start, page.z - start, side, lowest - 32, highest + 32, 0));
    const distance = projection(page.x - start, page.z - start, side, lowest - 32, highest + 32, retained ? 224 : 128);
    if (!Number.isFinite(distance)) continue;
    const group = groups.get(id) ?? { id, pages: [], distance: Infinity, inView: false };
    group.pages.push(page);
    group.inView ||= inView;
    group.distance = Math.min(group.distance, distance - (retained ? 64 : 0));
    groups.set(id, group);
  }

  const selected = [...groups.values()].sort((a, b) => Number(b.inView) - Number(a.inView) || a.distance - b.distance)
    .slice(0, terrainQuality[settings.terrain].pages);
  const origins = new Map();
  const tiles = new Map();
  for (const group of selected.sort((a, b) => a.id.localeCompare(b.id))) {
    group.pages.sort((a, b) => a.capturedAt - b.capturedAt);
    const last = group.pages.at(-1);
    const saved = new Map();
    for (const page of group.pages) for (const [id, tile] of page.tiles) {
      const prior = saved.get(id);
      const unchangedTop = prior && prior.rgb === tile.rgb && prior.height === tile.height
        && prior.materials === tile.materials && sameList(prior.palette, tile.palette);
      // A surface capture of the same top does not replace a full relief profile.
      if (prior?.reliefSource && !tile.reliefSource && unchangedTop) continue;
      saved.set(id, tile);
    }
    origins.set(group.id, { page: last, keys: new Set(group.pages.flatMap(page => [...(page.materialKeys ?? [])])) });
    for (const [id, tile] of saved) if (!live.tiles.has(id)) tiles.set(id, tile);
  }
  const now = performance.now();
  for (const [key, { dimension, id, tile, replaceAfter }] of detailFeed.recent) {
    if (dimension !== state.dimension || live.tiles.has(id)) continue;
    const saved = tiles.get(id);
    if (replaceAfter <= now && saved && (surfaceDetail() || saved.reliefSource || !tile.reliefSource)) {
      detailFeed.recent.delete(key);
      continue;
    }
    const low = Number.isFinite(tile.lowest) ? tile.lowest : state.camera.y;
    const high = Number.isFinite(tile.highest) ? tile.highest : low;
    if (Number.isFinite(projection(tile.x, tile.z, 1, low, high, 160))) tiles.set(id, tile);
  }
  if (!tiles.size) return null;
  if (previous?.dimension === state.dimension && sameEntries(previous.tiles, tiles)
      && sameList([...previous.origins.keys()], [...origins.keys()])) return previous;
  return { dimension: state.dimension, origins, tiles, ...terrainMetadata(tiles) };
}

function updateMaterialKey() {
  const liveKeys = currentDimension()?.materialKeys;
  const savedKeys = currentDetail()?.materialKeys;
  const legend = elements["material-key"];
  legend.hidden = state.mode !== "3d" && !overheadTextures() || !(liveKeys?.size || savedKeys?.size);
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
  const terrain = (state.mode === "3d" || overheadTextures())
    && (dimension?.materialKeys.size || currentDetail()?.materialKeys.size);
  return !!(terrain || dimension?.models.size && elements.airships.checked);
}

/**
 * The next material request: the scoped bank for the nearest saved pages with unresolved keys,
 * or the live bank. `missing` lists the keys it asks for; `at` is when it is due, which is later
 * than `now` when every unresolved key was asked for recently.
 */
function materialRequest(now) {
  const table = materialFeed.table;
  const attempts = materialFeed.attempted;
  const unresolved = key => !table?.materials.has(key) && !table?.models.has(key);
  const live = currentDimension()?.materialKeys ?? [];
  const liveMissing = [];
  for (const key of live) {
    if (unresolved(key) && (attempts.get(key) ?? 0) <= now) liveMissing.push(key);
    if (liveMissing.length >= maximumMaterialStates) break;
  }
  const saved = currentDetail();
  let retry = Infinity;
  if (materialFeed.scoped && saved && (state.mode === "3d" || overheadTextures())) {
    const pages = [], missing = new Set(liveMissing), bankKeys = new Set();
    const projection = detailProjection();
    const ranked = [...saved.origins.values()].map(origin => {
      const { page } = origin;
      return { ...origin, distance: projection(page.x, page.z, page.size ?? 1, page.lowest, page.highest, 96) };
    }).sort((a, b) => a.distance - b.distance);
    for (const { page, keys } of ranked) {
      const needed = [];
      for (const key of keys) {
        if (!unresolved(key)) continue;
        const at = attempts.get(key) ?? 0;
        if (at > now) retry = Math.min(retry, at);
        else needed.push(key);
        if (needed.length >= maximumMaterialStates) break;
      }
      if (!needed.length) continue;
      if (!page.size) return { query: page.query, missing: [...needed, ...liveMissing], at: now };
      // If a page would oversubscribe the server's bounded bank, it goes into the following request.
      if (pages.length && bankKeys.size + [...keys].filter(key => !bankKeys.has(key)).length > materialScopeBudget) break;
      pages.push(page.x + ":" + page.z);
      for (const key of keys) bankKeys.add(key);
      for (const key of needed) missing.add(key);
      if (pages.length === maximumMaterialPages || missing.size >= maximumMaterialStates) break;
    }
    if (pages.length) {
      const query = new URLSearchParams({ dimension: saved.dimension, regions: pages.sort().join(",") });
      if (surfaceDetail() && detailFeed.surfaceAvailable) query.set("profile", "surface");
      return { query: "?" + query, missing, at: now };
    }
  }
  const liveAt = live.size || !materialFeed.scoped ? materialFeed.liveAt : Infinity;
  return { query: "", missing: liveMissing, at: liveMissing.length ? now : Math.min(liveAt, retry) };
}

/** Schedules the material feed for the next due request, or stops it when textures aren't shown. */
function syncMaterials() {
  updateMaterialKey();
  if (!worldReady || session.paused()) feeds.materials.stop();
  else if (wantsMaterials()) {
    const now = performance.now();
    const { at } = materialRequest(now);
    if (Number.isFinite(at)) feeds.materials.expedite(Math.max(100, at - now));
  } else feeds.materials.clearTimer();
}

async function pollMaterials(request) {
  const now = performance.now();
  const desired = materialRequest(now);
  if (desired.at > now) {
    request.settle(syncMaterials);
    return null;
  }
  let succeeded = false;
  request.settle(next => {
    // Keys this request asked for and did not receive wait before they are asked for again.
    const completeAt = performance.now();
    const delay = succeeded ? materialInterval : next ?? pollInterval;
    materialFeed.liveAt = completeAt + delay;
    const retryAt = completeAt + (succeeded ? missingMaterialInterval : delay);
    for (const key of desired.missing) {
      materialFeed.attempted.delete(key);
      materialFeed.attempted.set(key, retryAt);
    }
    while (materialFeed.attempted.size > maximumMaterialStates * 2) {
      materialFeed.attempted.delete(materialFeed.attempted.keys().next().value);
    }
    syncMaterials();
  });
  let query = desired.query;
  const fetchBank = scope => request.fetch("/api/v1/materials" + scope, materialFeed.banks.get(scope));
  let response = await fetchBank(query);
  if (query && (response.status === 404 || response.status === 400)) {
    materialFeed.scoped = false;
    query = "";
    response = await fetchBank(query);
  }
  if (response.status === 404) materialFeed.available = false;
  if (response.status !== 304) {
    if (!response.ok) return pollInterval;
    const source = await request.text(response, maximumDetailBytes);
    if (source === null) return pollInterval;
    const decoded = readMaterialTable(source, materialFeed.table, relief?.textureLimit);
    if (!decoded) return pollInterval;
    if (decoded.eviction) {
      // Dropped entries are asked for again later, and no bank validator still matches the table.
      materialFeed.banks.clear();
      const retry = performance.now() + missingMaterialInterval;
      const prior = materialFeed.table;
      for (const keys of [prior?.materials.keys() ?? [], prior?.models.keys() ?? []]) {
        for (const key of keys) {
          if (!decoded.table.materials.has(key) && !decoded.table.models.has(key)) materialFeed.attempted.set(key, retry);
        }
      }
    }
    if (decoded.table !== materialFeed.table) {
      materialFeed.table = decoded.table;
      invalidateMap();
    }
    materialFeed.banks.delete(query);
    const etag = response.headers.get("ETag");
    if (etag) materialFeed.banks.set(query, etag);
    if (materialFeed.banks.size > maximumMaterialBanks) materialFeed.banks.delete(materialFeed.banks.keys().next().value);
  }
  succeeded = true;
  return materialInterval;
}

function loseAccess() {
  cancelZoom();
  mapEtag = null;
  webUpdate.sync();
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
  atlasLanes.stop();
  atlasPages.scopes = [];
  atlasPages.pages.clear();
  atlasPages.visible = null;
  detailFeed.scopes = [];
  detailFeed.pages.clear();
  detailFeed.pressured.clear();
  detailFeed.recent.clear();
  scheduleDetailHandoff();
  detailFeed.visible = null;
  detailFeed.coverage = null;
  detailRequests.stop();
  detailIndex.sample = detailIndex.dimension = null;
  materialFeed.table = null;
  materialFeed.banks.clear();
  materialFeed.attempted.clear();
  // Revoked access also removes the terrain this browser kept for the map.
  keptWorld.id = null;
  terrainStore.clear(true).then(showKeptTerrain);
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
  const frame = readTelemetry(data, live.current);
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
  // A follow camera reacts to speed and course, so a velocity change counts even for a craft at rest.
  const velocity = ship => ship.velocity ?? { x: 0, y: 0, z: 0 };
  const va = velocity(a), vb = velocity(b);
  return a.dimension === b.dimension && a.yaw === b.yaw && same(a.position, b.position, ["x", "y", "z"])
    && same(a.orientation, b.orientation, ["x", "y", "z", "w"])
    && Math.hypot(va.x - vb.x, va.y - vb.y, va.z - vb.z) < .001;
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
  return { position, orientation, yaw: ship.yaw, velocity: ship.velocity, moving: distance > .00001 || turning };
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
    velocity: ship?.velocity ?? null, moving: ship?.moving === true, live: !!ship };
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
    || elements.airships.checked && (!!dimension?.models.size
      || !!state.followOffset && followCamera.mode !== "fixed" && !!dimension?.markers.has(state.selected)));
  if (hasRelief && !relief && state.preferredMode !== "2d") {
    try {
      relief = new ReliefRenderer(elements.relief);
    } catch {
      hasRelief = false;
      reliefUnavailable = true;
    }
  }
  const explore = state.preferredMode === "explore";
  const pose = explore ? explorePose(state.camera.scale, state.overviewScale, exploreSwap.target === 1) : null;
  const capable = hasRelief && !!relief;
  reliefCapable = capable;
  // Entering Explore shows the right view at once; zooming within it hands over with a short fade.
  if (!explore || !capable) exploreSwap.set(0);
  else if (appliedPreference !== "explore" || !worldReady || !swapCapable) exploreSwap.set(pose.threeD ? 1 : 0);
  else exploreSwap.aim(pose.threeD ? 1 : 0, performance.now());
  swapCapable = explore && capable;
  state.exploreMix = exploreSwap.mix;
  // The 3D view also renders, unseen under the overhead map, while it prepares to take over: from
  // the start of a zoom that will end in 3D, so its terrain is built by the time it is needed.
  const preparing = explore && capable && exploreSwap.target === 0 && zoom.destination(poseAt)?.mode === "3d";
  const mode = capable && (state.preferredMode === "3d" || exploreSwap.mix > 0 || exploreSwap.target > 0 || preparing)
    ? "3d" : "2d";
  const changed = mode !== state.mode || appliedPreference !== state.preferredMode;
  const followPoint = changed && !duringZoom ? followedShipPoint(state) : null;
  state.mode = mode;
  appliedPreference = state.preferredMode;
  if (explore) {
    state.camera.azimuth = 0;
    // The camera tilts only as far as 3D is on screen, so the overhead map is never seen tilted.
    state.camera.tilt = capable ? overheadTilt + (pose.tilt - overheadTilt) * exploreSwap.mix : overheadTilt;
  } else if (mode === "3d" && changed) {
    Object.assign(state.camera, manualView);
  }
  if (changed) {
    state.hovered = null;
    canvas.classList.remove("over-marker");
    if (followPoint) restoreFollowPoint(state, followPoint);
    // A remembered, linked or updated-map camera keeps its own height when 3D becomes available after loading.
    else if (mode === "3d" && !explore && !duringZoom && dimension && !state.cameraRestored && !restoringUpdateRelief) {
      state.camera.y = referenceHeight(dimension);
    }
  }
  if (mode === "3d" || reliefUnavailable) restoringUpdateRelief = false;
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
  // Orbit and Chase need the 3D view; another view returns the followed craft to a fixed camera.
  // Trail also leads the craft in north-up 2D, but not in Explore.
  if (mode !== "3d" && followCamera.mode !== "fixed" && !(mode === "2d" && followCamera.mode === "trail")) {
    followCamera.select("fixed");
    refreshFollowCamera();
  }
  saveViewMode(mode);
  state.firstFit = false;
  atlasFeed.initialView = null;
  updatePanels();
}

function changeFollowing(follow, marker) {
  if (state.following !== follow) cancelZoom();
  if (!follow) terrainMotion.release("follow");
  state.following = follow;
  state.followOffset = follow && marker?.kind === "aeronautics" ? { x: 0, z: 0 } : null;
  followCamera.follow(state.followOffset ? marker : null);
  if (state.followOffset) {
    state.firstFit = false;
    atlasFeed.initialView = null;
  }
  showFollowing(elements, follow);
  refreshFollowCamera();
}

function refreshFollowCamera() {
  showFollowCamera(elements, { visible: !!state.followOffset, mode: followCamera.mode, adaptive: followCamera.adaptive,
    tiltedAvailable: !reliefUnavailable });
}

function selectFollowCamera(mode) {
  if (!state.followOffset || !followCameraModes.includes(mode)
      || mode !== "fixed" && mode !== "trail" && reliefUnavailable) {
    refreshFollowCamera();
    return;
  }
  followCamera.select(mode);
  if (mode !== "fixed" && state.preferredMode !== "3d" && !(mode === "trail" && reliefUnavailable)) {
    manualView.azimuth = state.camera.azimuth;
    manualView.tilt = state.mode === "3d" && state.camera.tilt <= maximumTilt ? state.camera.tilt : defaultTilt;
    selectViewMode("3d");
  } else updateViewMode(currentDimension());
  refreshFollowCamera();
  invalidateMap();
}

/** Saves the exact view, selection and follow camera before the tab opens an updated browser map. */
function saveViewForUpdate() {
  saveUpdateView({
    run: session.run, dimension: state.dimension, camera: { ...state.camera }, manualView: { ...manualView },
    preferredMode: state.preferredMode, wasTilted: state.mode === "3d", overviewScale: state.overviewScale,
    selected: state.selected, following: state.following, offset: state.followOffset,
    layers: Object.fromEntries(Object.entries(layerInputs).map(([name, input]) => [name, input.checked])),
    followCamera: followCamera.save()
  });
}

/**
 * Restores the view saved before a browser map update, once the first snapshot arrives from the
 * same listener run. Returns whether it did; otherwise the address fragment or a fit applies.
 */
function restoreUpdateView(run) {
  const view = pendingUpdateView;
  if (!view || !state.dimensions.size) return false;
  pendingUpdateView = null;
  const camera = view.camera;
  if (!run || view.run !== run || typeof view.dimension !== "string" || !state.dimensions.has(view.dimension) || !camera
      || !["x", "y", "z", "scale", "azimuth", "tilt"].every(axis => Number.isFinite(camera[axis]))
      || camera.scale < minimumScale || camera.scale > maximumScale) return false;
  state.dimension = view.dimension;
  state.firstFit = false;
  state.cameraRestored = true;
  atlasFeed.initialView = null;
  if (["2d", "3d", "explore"].includes(view.preferredMode)) state.preferredMode = view.preferredMode;
  if (Number.isFinite(view.overviewScale)) state.overviewScale = view.overviewScale;
  for (const [name, input] of Object.entries(layerInputs)) {
    if (typeof view.layers?.[name] === "boolean") input.checked = view.layers[name];
  }
  const marker = currentDimension().markers.get(view.selected);
  state.selected = marker ? view.selected : null;
  changeFollowing(Boolean(marker && view.following), marker);
  if (state.followOffset && Number.isFinite(view.offset?.x) && Number.isFinite(view.offset?.z)) {
    state.followOffset = { x: view.offset.x, z: view.offset.z };
  }
  Object.assign(state.camera, { x: camera.x, y: camera.y, z: camera.z, scale: camera.scale,
    azimuth: camera.azimuth, tilt: camera.tilt });
  if (Number.isFinite(view.manualView?.azimuth) && Number.isFinite(view.manualView?.tilt)) {
    Object.assign(manualView, { azimuth: view.manualView.azimuth, tilt: view.manualView.tilt });
  }
  restoringUpdateRelief = view.wasTilted === true && !reliefUnavailable;
  followCamera.restore(view.followCamera);
  updatePanels();
  return true;
}

function clearManageKey() {
  rename.key = "";
  try {
    sessionStorage.removeItem(manageKeyStorage);
  } catch {
    // The current tab no longer holds the key.
  }
  syncNavigation();
  webUpdate.render();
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
  shipControls.show(airshipId(selected), selected, { ready: worldReady, reduced: settings.updates === "reduced" });
  refreshFollowCamera();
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
  syncNavigation();
  if (scene) invalidateMap();
  else invalidateOverlay();
}

/** Tells the navigation panel what the map shows: dimension, listener run, access and the dimension's airships. */
function syncNavigation() {
  const ships = [];
  for (const marker of currentDimension()?.markers.values() ?? []) {
    const id = airshipId(marker);
    if (id) ships.push({ id, label: airshipLabel(marker) });
  }
  navigation.setScope({ dimension: state.dimension, run: session.run, key, manage: rename.key,
    active: worldReady && !session.paused(), selectedShip: selectedShip() ?? "", ships,
    reduced: settings.updates === "reduced" });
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
    // Leave visible markers and seed predictions uncovered; the footer explains the missing terrain.
    if (dimension && ([...dimension.markers.values()].some(isVisible) || state.mode === "2d" && seedExplorer.active)) {
      setMessage(elements, "", "");
    }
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
  momentum.stop();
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
  syncNavigation();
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
  syncNavigation();
  revealSelection();
  invalidateOverlay();
}

function centerOn(position) {
  momentum.stop();
  state.camera.x = position.x;
  if (Number.isFinite(position.y)) state.camera.y = position.y;
  state.camera.z = position.z;
  invalidateMap();
}

function centerOnNavigation(position) {
  changeFollowing(false);
  state.firstFit = false;
  atlasFeed.initialView = null;
  centerOn(position);
}

/**
 * The world point for placing a waypoint or gate at viewport `point`, or at the camera when null.
 * In 3D it is reprojected onto sampled terrain; the altitude stays editable.
 */
function navigationPlacementPoint(point) {
  let position = point ? worldPoint(state, point.x, point.y) : { x: state.camera.x, y: state.camera.y, z: state.camera.z };
  for (let pass = 0; pass < 4; pass++) {
    const y = terrainHeightAt(position.x, position.z);
    if (y === null || y === position.y) break;
    position = point ? worldPoint(state, point.x, point.y, y) : { ...position, y };
  }
  return Object.fromEntries(["x", "y", "z"].map(axis => [axis, Math.round(position[axis] * 10) / 10]));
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
  // A Fit made before any terrain is known, around markers alone, gives way to the explored
  // coverage when it arrives. Remember the camera it left, so that later Fit recognises it.
  if (state.firstFit && !atlasFeed.loaded && atlasFeed.initialView) {
    atlasFeed.initialView = { ...state.camera, dimension: state.dimension };
  }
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
  // A released pan keeps gliding until it slows to a stop; following a craft ends it.
  if (momentum.active) {
    const step = state.followOffset ? null : momentum.advance(now);
    if (step) {
      panBy(step.dx, step.dy);
      state.sceneDirty = true;
      if (momentum.active) invalidateMap();
    } else momentum.stop();
  }
  // Terrain and 3D content re-render only for a scene change. Markers, diagnostics and craft
  // poses refresh the 2D overlay unless a followed or visible 3D craft moves.
  // Explore's hand-over fades in time once the incoming view has its terrain (camera.js ExploreSwap).
  if (exploreSwap.active) {
    const mix = exploreSwap.mix;
    if (exploreSwap.advance(now, handoverReady(), reducedMotion.matches ? 0 : handoverMillis)) invalidateMap();
    if (exploreSwap.mix !== mix) {
      updateViewMode(currentDimension(), true);
      state.sceneDirty = true;
    }
  }
  let sceneDirty = state.sceneDirty || zoom.active;
  const overlayDirty = sceneDirty || state.overlayDirty;
  state.sceneDirty = state.overlayDirty = false;
  context.setTransform(pixelRatio, 0, 0, pixelRatio, 0, 0);
  context.imageSmoothingEnabled = false;
  const dimension = currentDimension();
  seedExplorer.setDimension(dimension ? state.dimension : null);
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
        const before = { ...state.camera };
        followMarker(state, marker);
        // Orbit, Chase and Adaptive zoom pause while the user drags or zooms, then resume from there.
        const framing = followCamera.advance(marker, now, cameraInput.dragging || zoom.active || document.hidden);
        if (state.camera.azimuth !== before.azimuth) manualView.azimuth = state.camera.azimuth;
        // Trail tilts with the climb; the angle picker shows the nearest whole degree.
        if (state.camera.tilt !== before.tilt) {
          manualView.tilt = state.camera.tilt;
          if (Math.round(state.camera.tilt / radiansPerDegree) !== Math.round(before.tilt / radiansPerDegree)) {
            showCameraAngle(elements, state.camera.tilt);
          }
        }
        if (framing.animating) invalidateMap();
        if (["x", "y", "z", "scale", "azimuth", "tilt"].some(axis => state.camera[axis] !== before[axis])) sceneDirty = true;
      }
    }
  }
  if (sceneDirty) {
    if (zoom.advance(now)) invalidateMap();
    // A zoom moves the camera to keep its anchor still; that is not travel to look ahead along.
    if (zoom.active) terrainMotion.reset();
    else terrainMotion.observe(state.camera, now);
    updateTerrainView(dimension);
  }
  const withOverheadTextures = state.mode === "2d" && overheadTextures();
  if (overheadTextureActive !== withOverheadTextures) {
    overheadTextureActive = withOverheadTextures;
    syncMaterials();
  }
  const archive = currentArchive();
  const drawn = drawnDetail(now);
  if (drawn !== drawnDetailState) {
    drawnDetailState = drawn;
    sceneDirty = true;
  }
  const detail = drawn.sample;
  const tiles = dimension ? terrainTiles(dimension, detail) : null;
  const trail = selectedTrail();
  const ships = [];
  // The overhead map draws while it is on screen, and unseen while it prepares to take over from 3D.
  const blendingOverhead = state.preferredMode === "explore" && (state.exploreMix < 1 || exploreSwap.target < 1);
  if (dimension && (sceneDirty || state.mode === "2d" || blendingOverhead)) {
    for (const marker of state.drawnMarkers.values()) {
      if (marker.kind !== "aeronautics") continue;
      const model = dimension.models.get(marker.id);
      ships.push({ id: marker.id, position: marker, orientation: marker.orientation, ...model });
    }
  }
  if (tiles && tiles !== observedTiles) {
    observedTiles = tiles;
    textureColors.observe(tiles.values());
  }
  if (state.mode === "3d" && dimension) {
    try {
      if (sceneDirty) {
        reliefBuilding = false;
        const settled = !!renderedCamera && Object.keys(renderedCamera).every(axis => renderedCamera[axis] === state.camera[axis]);
        renderedCamera = { ...state.camera };
        relief.render({ settled,
          tiles, ships, trail, materials: materialFeed.table, refine: (redraw = true) => {
            reliefBuilding = true;
            // Mesh workers call refine() again when a mesh is ready; until then no frame is needed.
            if (redraw) invalidateMap();
          },
          archiveTiles: reliefArchiveTiles(archive), archivePreview: archive?.index?.previews ?? archive?.previews,
          archivePreviewSize: archive?.previewSize, focus: state.zoomFocus?.until >= now ? state.zoomFocus : null,
          surfaceStep: terrainSurfaceStep(), fullRelief: drawn.tier === "relief", fadeMillis: terrainFadeMillis(),
          savedDetail: savedDetail()?.chunks ?? null, palette: overviewPalette(now),
          archiveCells: terrainQuality[settings.terrain].archiveCells,
          animate: () => invalidateMap(),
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
      materials: overheadTextures() ? materialFeed.table : null, refine: () => {
        overheadBuilding = true;
        invalidateMap(false);
      }, fadeMillis: terrainFadeMillis(), animate: () => invalidateMap(false),
      savedPages: savedDetail()?.pages ?? null });
    if (dimension) seedExplorer.draw(context, { camera: state.camera, view: state.view });
    overlay.trail(trail);
    overheadHulls = overheadShips.draw(context, ships, materialFeed.table, state.camera, state.view,
      () => invalidateMap(false));
    context.restore();
  }
  if (dimension) {
    const sample = diagnostics.visible;
    overlay.diagnostics(sample, { structures: elements.structures.checked, mobs: elements["mob-paths"].checked,
      faded: !!sample && diagnosticsStale(sample) });
    const project = position => screenPoint(state, position.x, position.z, position.y);
    const aided = flightAidsCraft();
    navigation.draw(context, project, state.view, { threeD: tilted, craft: aided?.marker,
      tunnel: !!aided && navigation.state.ship === aided.ship });
    drawFlightAids(context, project, aided);
    shipControls.draw(context, project, state.dimension);
    overlay.markers(dimension.models, overheadHulls, marker => markerAge(marker) !== null);
    mapEditor.draw(context, state.view, { threeD: tilted });
    updateCoordinates();
    const bar = scaleBar(state.camera.scale);
    setText(elements.scale, formatNumber(bar.blocks) + " blocks");
    elements.scale.style.width = bar.width + "px";
  } else {
    setText(elements.coords, "X —  Z —");
    setText(elements.scale, "");
    instruments.show(null);
  }
  if (sceneDirty) scheduleViewUrl();
  if (!tilted) reliefBuilding = false;
  if (tilted && !blendingOverhead) overheadBuilding = false;
  updateLoading();
}

/**
 * The texture-matched overview palette at `now`. A change held back by its publishing interval is
 * drawn when the interval ends, even if nothing else redraws the map by then.
 */
function overviewPalette(now) {
  const palette = textureColors.resolve(materialFeed.table, now);
  const retryAt = textureColors.retryAt;
  if (retryAt !== null && !paletteTimer) {
    paletteTimer = setTimeout(() => {
      paletteTimer = 0;
      // Redraw only for a palette that draws differently: a settled view stays idle.
      if (textureColors.resolve(materialFeed.table, performance.now()) !== palette) invalidateMap();
      else overviewPalette(performance.now());
      updateLoading();
    }, Math.max(0, retryAt - performance.now()) + 16);
    updateLoading();
  }
  return palette;
}

/**
 * Whether the view Explore is handing over to can cover the screen: 3D once every visible overview
 * region has a mesh at the current resolution, the overhead map once its rasters are built, both
 * drawn since the hand-over began. ExploreSwap fades anyway after a short wait.
 */
function handoverReady() {
  if (exploreSwap.target === 1) {
    const coverage = relief?.coverage;
    return !!coverage && coverage.at >= exploreSwap.aimedAt && coverage.missing === 0 && coverage.stale === 0;
  }
  const plan = overheadTerrain.plan;
  return !!plan && plan.at >= exploreSwap.aimedAt && !plan.pending;
}

/**
 * The followed airship while the Trail camera frames it, with its live marker and craft UUID, or
 * null. The flight aids (docs/WORLD_MAP.md#flight-aids) are shown only then.
 */
function flightAidsCraft() {
  if (!worldReady || !state.following || !state.followOffset || !followCamera.trailing) return null;
  const marker = state.drawnMarkers.get(state.selected);
  const ship = selectedShip();
  return marker && ship ? { marker, ship } : null;
}

/**
 * Draws the flight-path vector and predicted track, and updates the instrument readout. Both come
 * from the Trail camera's smoothed motion estimate, so they move only while following.
 */
function drawFlightAids(context, project, aided) {
  navigation.announceConflicts(!aided);
  if (!aided) {
    instruments.show(null);
    return;
  }
  const motion = followCamera.trail.motion;
  if (motion.valid) {
    drawFlightPath(context, project, state.view, { position: aided.marker, vector: flightPathPoint(motion, 3),
      track: predictTrack(motion, 10) });
  }
  const { guidance, conflicts, bowOffset } = navigation.flightContext(aided.ship);
  const age = markerAge(aided.marker);
  const nearest = conflicts?.list[0];
  const alert = !nearest ? "" : nearest.inside ? `Inside the buffer of ${nearest.name}` : `Conflict ahead with ${nearest.name}`;
  instruments.show(flightReadings({ craft: aided.marker, guidance, conflicts, bowOffset }),
    { stale: age === null ? null : formatAge(age) + " ago", alert });
}

/**
 * The follow camera's lead hook: the craft's own velocity tells the terrain planner where the view
 * is going. Trail frames the view ahead of the craft and also reports the view it expects a few
 * seconds out, so the prediction is offset to arrive there rather than `leadMillis` along.
 */
function leadFollowedTerrain(velocity, now, ahead) {
  if (!velocity) {
    terrainMotion.release("follow");
    return;
  }
  const seconds = leadMillis / 1000;
  const offset = ahead ? { x: ahead.x - state.camera.x - velocity.x * seconds, z: ahead.z - state.camera.z - velocity.z * seconds }
    : null;
  terrainMotion.lead("follow", velocity, now, 600, offset);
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
  // A view holding its detail back, or a palette change waiting to recolour the overview, will still change.
  const building = reliefBuilding || overheadBuilding || !!paletteTimer || detailHold.due !== null;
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

/** Stops eased camera motion: a zoom in progress and a gliding pan. */
function cancelZoom() {
  zoom.cancel();
  momentum.stop();
}

function zoomAt(factor, x = state.view.width / 2, y = state.view.height / 2, immediate = false) {
  if (!currentDimension() || !state.view.width || !state.view.height || !(factor > 0)) return;
  momentum.stop();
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
  panBy(dx, dy);
  invalidateMap();
}

/** Moves the view by `dx`, `dy` viewport pixels. */
function panBy(dx, dy) {
  const position = worldPoint(state, state.view.width / 2 + dx, state.view.height / 2 + dy);
  translateCamera(state, position.x - state.camera.x, position.z - state.camera.z);
}

/** A pan released while moving glides on, unless a follow camera frames the view or motion is reduced. */
function glide(velocity) {
  if (state.followOffset || reducedMotion.matches || !currentDimension()) return;
  if (momentum.start(velocity, performance.now())) invalidateMap();
}

function hoverAt(point) {
  // A handle of the item selected for editing comes first.
  const handle = mapEditor.hover(point);
  const hovered = point && !handle ? nearestMarker(point) ?? nearestStructure(point) : null;
  // Waypoints and gates sit under markers: a marker at the same point takes the hover.
  const navigationHit = point && !hovered && !handle ? navigation.hit(point) : null;
  navigation.hover(navigationHit);
  // Seed explorer icons sit under everything else and answer only on the 2D map.
  const seedHit = point && !hovered && !handle && !navigationHit && state.mode === "2d" ? seedExplorer.hit(point) : null;
  if (seedExplorer.hover(seedHit)) invalidateMap(false);
  canvas.classList.toggle("over-marker", !!hovered || !!navigationHit || !!seedHit);
  if (hovered === state.hovered) return;
  state.hovered = hovered;
  invalidateMap(false);
}

function nearestMarker(point) {
  return overlay.nearestMarker(point, elements.airships.checked);
}

function nearestStructure(point) {
  return elements.structures.checked && currentDiagnostics() ? overlay.nearestStructure(point) : null;
}

function selectAt(point) {
  // While a waypoint or gate is being placed, a click places it instead of selecting.
  if (navigation.placeAt(point)) return;
  // A Go to point or survey corner being picked for the ship panel.
  if (mapPick.placeAt(point)) return;
  // An open airfield, SID, STAR or approach form takes zones and waypoints from the map.
  if (mapEditor.pick(point)) return;
  const marker = nearestMarker(point);
  if (marker) selectMarker(marker, false);
  else {
    const structure = nearestStructure(point);
    if (structure) selectStructure(structure);
    else {
      const navigationHit = navigation.hit(point, mapEditor.tapRadius());
      const seedHit = !navigationHit && state.mode === "2d" ? seedExplorer.hit(point) : null;
      if (seedHit) {
        seedExplorer.select(seedHit);
        elements["map-seed"].open = true;
      } else {
        if (seedExplorer.selected) seedExplorer.select(null);
        navigation.select(navigationHit);
      }
    }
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
  followCamera.turned(turn, manualView.tilt - state.camera.tilt);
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

const cameraInput = bindCameraInput(canvas, {
  enabled: () => !!currentDimension(),
  tilted: () => state.mode === "3d",
  interrupt: cancelZoom,
  pan: moveCamera,
  zoom: zoomAt,
  rotate: rotateCamera,
  fit: fitMap,
  // Escape cancels placing a waypoint or gate, leaves the drawer holding focus, cancels a handle
  // drag or deselects the item selected for editing, then stops following, then closes an open drawer.
  escape: () => {
    if (navigation.stopPlacement(true)) return true;
    if (mapPick.stop(true)) return true;
    if (closeDrawer(elements, false)) return true;
    if (mapEditor.escape()) return true;
    if (state.following) {
      changeFollowing(false);
      return true;
    }
    return closeDrawer(elements, true);
  },
  pointer: point => {
    state.pointer = point;
    updateCoordinates();
    mapEditor.pointer(point);
    mapPick.pointer(point);
    seedPanel.showPointer(point && state.mode === "2d" ? worldPoint(state, point.x, point.y) : null);
  },
  hover: hoverAt,
  tap: selectAt,
  grab: (point, event) => mapEditor.grab(point, event),
  key: event => mapEditor.key(event),
  // A follow camera held during the gesture resumes.
  release: () => {
    if (followCamera.animated) invalidateMap();
  },
  fling: glide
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
elements["terrain-store-clear"].addEventListener("click", clearKeptTerrain);
elements["map-settings"].addEventListener("toggle", () => {
  if (elements["map-settings"].open) {
    setText(elements["terrain-store-status"], "");
    showKeptTerrain();
  }
});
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
  if (state.following) {
    centerOn(marker);
    updateViewMode(currentDimension());
  }
});
elements["follow-camera"].addEventListener("change", event => selectFollowCamera(event.target.value));
elements["follow-adaptive"].addEventListener("change", event => {
  zoom.finish();
  followCamera.setAdaptive(event.target.checked);
  invalidateMap();
});

document.addEventListener("visibilitychange", () => {
  if (document.hidden) {
    cancelZoom();
    session.stop();
    atlasLanes.stop();
    detailRequests.stop();
  } else feeds.markers.schedule(0);
  syncMapLayers();
  syncTelemetry();
  syncMaterials();
  syncAtlas();
  updateDetailScope();
  scheduleDetailHandoff();
  updateDiagnosticsScope();
  syncNavigation();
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
