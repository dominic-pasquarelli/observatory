"use strict";

const elements = Object.fromEntries([
  "map", "viewport", "connection", "updated", "dimension", "fit", "zoom-out", "zoom-in",
  "empty", "empty-title", "empty-detail", "coords", "scale", "coverage", "players", "airships",
  "integration", "entities", "count", "entity-empty", "selection", "selected-name",
  "selected-position", "follow"
].map(id => [id, document.getElementById(id)]));
const canvas = elements.map;
const context = canvas.getContext("2d");
const keyStorage = "observatory.map.key";
const pollInterval = 2500;
const minimumScale = 0.00001;
const maximumScale = 32;
const number = new Intl.NumberFormat();
const clock = new Intl.DateTimeFormat(undefined, { timeStyle: "medium" });
const knownDimensions = new Map([
  ["minecraft:overworld", "Overworld"],
  ["minecraft:the_nether", "The Nether"],
  ["minecraft:the_end", "The End"]
]);

const state = {
  dimensions: new Map(), dimension: null, selected: null, following: false, rows: new Map(),
  camera: { x: 0, z: 0, scale: 4 }, view: { width: 0, height: 0, pixelRatio: 1 },
  pointer: null, drag: null, hovered: null, frame: 0, firstFit: true
};

const key = readAccessKey();
let pollTimer;
let request;
let denied = false;

function readAccessKey() {
  const fragment = new URLSearchParams(location.hash.slice(1));
  if (fragment.has("key")) {
    const supplied = fragment.get("key").trim();
    history.replaceState(null, "", location.pathname + location.search);
    try {
      if (supplied) sessionStorage.setItem(keyStorage, supplied);
      else sessionStorage.removeItem(keyStorage);
    } catch {
      // The supplied key still works if storage is disabled.
    }
    return supplied;
  }
  try {
    return sessionStorage.getItem(keyStorage) ?? "";
  } catch {
    return "";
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

function isVisible(marker) {
  return marker.kind === "player" ? elements.players.checked : elements.airships.checked;
}

function currentMarker() {
  const marker = currentDimension()?.markers.get(state.selected);
  return marker && isVisible(marker) ? marker : null;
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

function tileRaster(encoded) {
  if (encoded.length !== 1024) return null;
  try {
    const rgb = atob(encoded);
    if (rgb.length !== 768) return null;
    const raster = document.createElement("canvas");
    raster.width = raster.height = 16;
    const tile = raster.getContext("2d");
    const image = tile.createImageData(16, 16);
    for (let source = 0, dest = 0; source < rgb.length; source += 3, dest += 4) {
      image.data[dest] = rgb.charCodeAt(source);
      image.data[dest + 1] = rgb.charCodeAt(source + 1);
      image.data[dest + 2] = rgb.charCodeAt(source + 2);
      image.data[dest + 3] = 255;
    }
    tile.putImageData(image, 0, 0);
    return raster;
  } catch {
    return null;
  }
}

function readDimension(source, previous) {
  const tiles = new Map();
  const markers = new Map();
  for (const item of source.tiles) {
    if (!Number.isSafeInteger(item?.x) || !Number.isSafeInteger(item.z) || typeof item.rgb !== "string") continue;
    const id = item.x + "/" + item.z;
    const saved = previous?.tiles.get(id);
    const raster = saved?.rgb === item.rgb ? saved.raster : tileRaster(item.rgb);
    if (raster) tiles.set(id, { x: item.x, z: item.z, rgb: item.rgb, raster });
  }
  for (const marker of source.markers) {
    if (typeof marker?.id !== "string" || typeof marker.label !== "string"
        || !["player", "aeronautics"].includes(marker.kind)
        || !Number.isFinite(marker.x) || !Number.isFinite(marker.y) || !Number.isFinite(marker.z)) continue;
    markers.set(marker.kind + "/" + marker.id, marker);
  }
  const center = Number.isFinite(source.center?.x) && Number.isFinite(source.center.z) ? source.center : { x: 0, z: 0 };
  return { center, tiles, markers };
}

function receiveSnapshot(data) {
  if (data?.schemaVersion !== 1 || !Array.isArray(data.dimensions) || !Number.isFinite(data.sampledAt)) {
    throw new Error("Unsupported map response");
  }
  const next = new Map();
  for (const entry of data.dimensions) {
    if (typeof entry?.id !== "string" || !Array.isArray(entry.tiles) || !Array.isArray(entry.markers)) continue;
    next.set(entry.id, readDimension(entry, state.dimensions.get(entry.id)));
  }
  state.dimensions = next;
  const preferred = next.has("minecraft:overworld") ? "minecraft:overworld" : next.keys().next().value;
  if (!next.has(state.dimension)) selectDimension(preferred ?? null);
  else if (state.firstFit && currentDimension().tiles.size) fitMap();
  else if (state.following) {
    const marker = currentMarker();
    if (marker) centerOn(marker);
  }
  updateDimensions();
  updateIntegration(data.integrations);
  updatePanels();
  const sampledAt = new Date(data.sampledAt);
  if (Number.isFinite(sampledAt.getTime())) {
    elements.updated.dateTime = sampledAt.toISOString();
    elements.updated.title = sampledAt.toLocaleString();
    elements.updated.hidden = false;
    setText(elements.updated, "Updated " + clock.format(sampledAt));
  }
  const stale = Date.now() - data.sampledAt > 12000;
  setStatus(stale ? "offline" : "live", stale ? "Sample delayed" : "Live");
}

async function poll() {
  if (!key || denied || request || document.hidden) return;
  const controller = new AbortController();
  request = controller;
  const timeout = setTimeout(() => controller.abort(), 10000);
  try {
    const response = await fetch("/api/v1/map", {
      headers: { Authorization: "Bearer " + key, Accept: "application/json" },
      redirect: "error", cache: "no-store", referrerPolicy: "no-referrer",
      credentials: "omit", signal: controller.signal
    });
    if (response.status === 401 || response.status === 403) {
      denied = true;
      try {
        sessionStorage.removeItem(keyStorage);
      } catch {
        // A new link can still authorize this tab.
      }
      state.dimensions.clear();
      elements.updated.hidden = true;
      selectDimension(null);
      updateDimensions();
      updateIntegration(null);
      setStatus("denied", "Access expired");
      setMessage("Map access was rejected", "Open a new map link from Observatory.");
      return;
    }
    if (!response.ok) throw new Error("Map request failed");
    receiveSnapshot(await response.json());
  } catch {
    if (!document.hidden) {
      setStatus("offline", state.dimensions.size ? "Reconnecting" : "Server unavailable");
      if (!state.dimensions.size) setMessage("Waiting for Observatory", "The map will retry while this tab is open.");
    }
  } finally {
    clearTimeout(timeout);
    request = null;
    if (!denied && !document.hidden) pollTimer = setTimeout(poll, pollInterval);
  }
}

function coordinates(x, z) {
  return "X " + number.format(Math.floor(x)) + "  Z " + number.format(Math.floor(z));
}

function changeFollowing(follow) {
  state.following = follow;
  elements.follow.setAttribute("aria-pressed", String(follow));
  setText(elements.follow, follow ? "Stop follow" : "Follow");
}

function updateEntities(dimension) {
  const visible = [...(dimension?.markers ?? [])].filter(([, marker]) => isVisible(marker));
  visible.sort(([, first], [, second]) => first.label.localeCompare(second.label));
  const existing = [...state.rows.keys()];
  if (visible.length !== existing.length || visible.some(([id], index) => id !== existing[index])) {
    elements.entities.replaceChildren();
    state.rows.clear();
    for (const [id, marker] of visible) {
      const item = document.createElement("li");
      const button = document.createElement("button");
      button.type = "button";
      button.className = "entity-row";
      const icon = document.createElement("span");
      icon.className = marker.kind === "player" ? "marker-key player" : "marker-key airship";
      icon.setAttribute("aria-hidden", "true");
      const name = document.createElement("span");
      name.className = "entity-name";
      const location = document.createElement("span");
      location.className = "entity-location";
      button.append(icon, name, location);
      button.addEventListener("click", () => selectMarker(id, true));
      item.append(button);
      elements.entities.append(item);
      state.rows.set(id, { button, name, location });
    }
  }
  for (const [id, marker] of visible) {
    const row = state.rows.get(id);
    row.button.setAttribute("aria-pressed", String(state.selected === id));
    setText(row.name, marker.label);
    row.name.title = marker.label;
    setText(row.location, number.format(Math.floor(marker.x)) + ", " + number.format(Math.floor(marker.z)));
  }
  elements.count.hidden = !dimension;
  setText(elements.count, number.format(visible.length));
  elements["entity-empty"].hidden = visible.length > 0;
  setText(elements["entity-empty"], dimension
    ? "No visible markers in this dimension."
    : "Markers will appear here as Observatory finds them.");
  const selected = currentMarker();
  if (!selected) {
    state.selected = null;
    changeFollowing(false);
  } else {
    setText(elements["selected-name"], selected.label);
    const location = coordinates(selected.x, selected.z) + "  Y " + number.format(Math.floor(selected.y));
    setText(elements["selected-position"], location);
  }
  elements.selection.hidden = !selected;
}

function updatePanels() {
  const dimension = currentDimension();
  elements.fit.disabled = !dimension;
  elements["zoom-out"].disabled = !dimension;
  elements["zoom-in"].disabled = !dimension;
  if (dimension?.tiles.size) {
    const count = dimension.tiles.size;
    setText(elements.coverage, number.format(count) + (count === 1 ? " sampled chunk" : " sampled chunks"));
    setMessage("", "");
  } else {
    setText(elements.coverage, dimension ? "No sampled chunks" : "Waiting for terrain");
    setMessage(dimension ? "Waiting for terrain" : "No dimension samples yet",
      "Terrain appears as Observatory samples loaded chunks.");
  }
  updateEntities(dimension);
  invalidateMap();
}

function selectDimension(id) {
  state.dimension = id;
  state.selected = null;
  state.hovered = null;
  state.firstFit = true;
  changeFollowing(false);
  fitMap();
  updatePanels();
}

function selectMarker(id, center) {
  const marker = currentDimension()?.markers.get(id);
  if (!marker || !isVisible(marker)) return;
  if (state.selected !== id) changeFollowing(false);
  state.selected = id;
  if (center) centerOn(marker);
  updateEntities(currentDimension());
  invalidateMap();
}

function centerOn(position) {
  state.camera.x = position.x;
  state.camera.z = position.z;
  invalidateMap();
}

function fitMap() {
  const dimension = currentDimension();
  const { width, height } = state.view;
  if (!dimension || !width || !height) return;
  let x0 = Infinity, z0 = Infinity, x1 = -Infinity, z1 = -Infinity;
  const include = (x, z) => {
    x0 = Math.min(x0, x);
    z0 = Math.min(z0, z);
    x1 = Math.max(x1, x);
    z1 = Math.max(z1, z);
  };
  for (const tile of dimension.tiles.values()) {
    include(tile.x * 16, tile.z * 16);
    include((tile.x + 1) * 16, (tile.z + 1) * 16);
  }
  for (const marker of dimension.markers.values()) {
    if (isVisible(marker)) include(marker.x, marker.z);
  }
  changeFollowing(false);
  if (!Number.isFinite(x0)) {
    centerOn(dimension.center);
    return;
  }
  state.camera.scale = Math.max(minimumScale, Math.min(8,
    (width - 64) / Math.max(16, x1 - x0), (height - 64) / Math.max(16, z1 - z0)));
  state.firstFit = dimension.tiles.size === 0;
  centerOn({ x: (x0 + x1) / 2, z: (z0 + z1) / 2 });
}

function screenPoint(x, z) {
  const { camera, view } = state;
  return { x: view.width / 2 + (x - camera.x) * camera.scale, y: view.height / 2 + (z - camera.z) * camera.scale };
}

function worldPoint(x, y) {
  const { camera, view } = state;
  return { x: camera.x + (x - view.width / 2) / camera.scale, z: camera.z + (y - view.height / 2) / camera.scale };
}

function invalidateMap() {
  if (!state.frame) state.frame = requestAnimationFrame(drawMap);
}

function drawGrid() {
  const { camera, view } = state;
  context.fillStyle = "#10191f";
  context.fillRect(0, 0, view.width, view.height);
  context.strokeStyle = "#192830";
  context.lineWidth = 1;
  let spacing = 16;
  while (spacing * camera.scale < 31) spacing *= 2;
  const start = worldPoint(0, 0);
  const top = screenPoint(Math.floor(start.x / spacing) * spacing, Math.floor(start.z / spacing) * spacing);
  const step = spacing * camera.scale;
  context.beginPath();
  for (let x = top.x; x < view.width; x += step) {
    context.moveTo(Math.floor(x) + .5, 0);
    context.lineTo(Math.floor(x) + .5, view.height);
  }
  for (let y = top.y; y < view.height; y += step) {
    context.moveTo(0, Math.floor(y) + .5);
    context.lineTo(view.width, Math.floor(y) + .5);
  }
  context.stroke();
}

function drawTile(tile) {
  const { view } = state;
  const start = screenPoint(tile.x * 16, tile.z * 16);
  const end = screenPoint((tile.x + 1) * 16, (tile.z + 1) * 16);
  if (end.x <= 0 || start.x >= view.width || end.y <= 0 || start.y >= view.height) return;
  const x = Math.round(start.x), y = Math.round(start.y);
  const width = Math.max(1, Math.round(end.x) - x), height = Math.max(1, Math.round(end.y) - y);
  context.drawImage(tile.raster, x, y, width, height);
}

function drawMarker(id, marker) {
  if (!isVisible(marker)) return;
  const { x, y } = screenPoint(marker.x, marker.z);
  if (x < -10 || x > state.view.width + 10 || y < -10 || y > state.view.height + 10) return;
  const player = marker.kind === "player";
  const color = player ? "#7fefd0" : "#f6c581";
  const focus = id === state.selected || id === state.hovered;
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
  if (player) {
    context.arc(0, 0, 5, 0, Math.PI * 2);
  } else {
    const heading = Number.isFinite(marker.yaw);
    // Minecraft yaw is zero toward south and ninety degrees toward west.
    const angle = heading ? (marker.yaw + 180) * Math.PI / 180 : 0;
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
    context.fillStyle = "#122028";
    context.fillRect(left, -10, width, 20);
    context.fillStyle = "#edf5f5";
    context.textBaseline = "middle";
    context.fillText(marker.label, left + 7, 0, width - 14);
  }
  context.restore();
}

function drawMap() {
  state.frame = 0;
  const { width, height, pixelRatio } = state.view;
  if (!width || !height) return;
  context.setTransform(pixelRatio, 0, 0, pixelRatio, 0, 0);
  context.imageSmoothingEnabled = false;
  drawGrid();
  const dimension = currentDimension();
  if (dimension) {
    for (const tile of dimension.tiles.values()) drawTile(tile);
    for (const [id, marker] of dimension.markers) {
      if (id !== state.selected && id !== state.hovered) drawMarker(id, marker);
    }
    for (const id of new Set([state.selected, state.hovered])) {
      const marker = dimension.markers.get(id);
      if (marker) drawMarker(id, marker);
    }
    const position = state.pointer ? worldPoint(state.pointer.x, state.pointer.y) : state.camera;
    setText(elements.coords, coordinates(position.x, position.z));
    const blocks = 2 ** Math.max(0, Math.floor(Math.log2(86 / state.camera.scale)));
    setText(elements.scale, number.format(blocks) + " blocks");
    elements.scale.style.width = Math.max(34, blocks * state.camera.scale) + "px";
  } else {
    setText(elements.coords, "X —  Z —");
    setText(elements.scale, "");
  }
}

function zoomAt(factor, x = state.view.width / 2, y = state.view.height / 2) {
  if (!currentDimension()) return;
  const { camera, view } = state;
  const pivot = worldPoint(x, y);
  camera.scale = Math.min(maximumScale, Math.max(minimumScale, camera.scale * factor));
  camera.x = pivot.x - (x - view.width / 2) / camera.scale;
  camera.z = pivot.z - (y - view.height / 2) / camera.scale;
  invalidateMap();
}

function moveCamera(dx, dy) {
  changeFollowing(false);
  state.camera.x += dx / state.camera.scale;
  state.camera.z += dy / state.camera.scale;
  invalidateMap();
}

function nearestMarker(point) {
  let hit = null;
  let best = 13 ** 2;
  for (const [id, marker] of currentDimension()?.markers ?? []) {
    if (!isVisible(marker)) continue;
    const at = screenPoint(marker.x, marker.z);
    const distance = (point.x - at.x) ** 2 + (point.y - at.y) ** 2;
    if (distance <= best) {
      hit = id;
      best = distance;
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
  if (!currentDimension() || event.button !== 0 || state.drag) return;
  const point = pointerPosition(event);
  state.drag = { id: event.pointerId, start: point, last: point, moved: false };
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
      moveCamera(drag.last.x - point.x, drag.last.y - point.y);
      drag.last = point;
    }
  } else {
    state.hovered = nearestMarker(point);
    canvas.classList.toggle("over-marker", !!state.hovered);
  }
  invalidateMap();
});

function endDrag(event) {
  const drag = state.drag;
  if (drag?.id !== event.pointerId) return;
  state.drag = null;
  canvas.classList.remove("dragging");
  if (event.type === "pointerup" && !drag.moved) {
    const id = nearestMarker(pointerPosition(event));
    if (id) selectMarker(id, false);
  }
}

canvas.addEventListener("pointerup", endDrag);
canvas.addEventListener("pointercancel", endDrag);
canvas.addEventListener("lostpointercapture", endDrag);
canvas.addEventListener("pointerleave", () => {
  state.pointer = null;
  state.hovered = null;
  canvas.classList.remove("over-marker");
  invalidateMap();
});

canvas.addEventListener("wheel", event => {
  if (!currentDimension() || event.ctrlKey || event.metaKey) return;
  event.preventDefault();
  const point = pointerPosition(event);
  const delta = event.deltaY * (event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? state.view.height : 1);
  changeFollowing(false);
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
    case "f": case "F": fitMap(); break;
    case "Escape": changeFollowing(false); break;
    default: return;
  }
  event.preventDefault();
});

elements.dimension.addEventListener("change", () => selectDimension(elements.dimension.value));
elements.fit.addEventListener("click", fitMap);
elements["zoom-out"].addEventListener("click", () => zoomAt(1 / 1.45));
elements["zoom-in"].addEventListener("click", () => zoomAt(1.45));
elements.players.addEventListener("change", updatePanels);
elements.airships.addEventListener("change", updatePanels);
elements.follow.addEventListener("click", () => {
  const marker = currentMarker();
  if (!marker) return;
  changeFollowing(!state.following);
  if (state.following) centerOn(marker);
});

document.addEventListener("visibilitychange", () => {
  clearTimeout(pollTimer);
  if (document.hidden) request?.abort();
  else poll();
});

window.addEventListener("hashchange", () => {
  if (new URLSearchParams(location.hash.slice(1)).has("key")) location.reload();
});

if (key) poll();
else {
  setStatus("denied", "Access link required");
  setMessage("Open an Observatory map link", "The map link from Minecraft grants access to this tab.");
}
