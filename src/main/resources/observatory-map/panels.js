/**
 * Browser settings and the DOM panels around the map: status, messages, the dimension picker,
 * the tracked-entity list, the selection details, the airship rename editor and the camera
 * controls. Functions here take plain data and update elements; app.js decides what to show.
 */
import { maximumScale, maximumTilt, minimumScale, minimumTilt, radiansPerDegree, tiltPresets } from "./camera.js";

const settingsStorage = "observatory.map.settings";
const viewStorage = "observatory.map.view";
const layerStorage = "observatory.map.layers";
const updateViewStorage = "observatory.map.web-update-view";
const updateViewMillis = 120000;
const maximumAirshipNameLength = 48;
const pendingNameMillis = 12000;
const maximumPendingNames = 96;
const number = new Intl.NumberFormat();
const knownDimensions = new Map([
  ["minecraft:overworld", "Overworld"],
  ["minecraft:the_nether", "The Nether"],
  ["minecraft:the_end", "The End"]
]);

/**
 * Terrain presets. `detailScale` and `reliefScale` are the device pixels per block at which saved
 * detail, then full relief, replace the coarser terrain (terrain-detail.js `terrainTier`). `pages`
 * bounds the saved-detail pages planned and drawn at once; `archivePages` the explored-overview
 * pages for a 960 × 720 view, scaled with the view's area (`atlasPageBudget`). `archiveCells`
 * bounds the 3D overview's cells, which sets how finely it can draw a wide view (relief.js
 * `archiveGrid`): each cell costs roughly 300–600 bytes of GPU memory.
 */
export const terrainQuality = {
  economy: { detailScale: .8, reliefScale: 3, pages: 12, archivePages: 28, archiveCells: 16384 },
  standard: { detailScale: .5, reliefScale: 2, pages: 44, archivePages: 56, archiveCells: 65536 },
  full: { detailScale: .4, reliefScale: 1.5, pages: 52, archivePages: 72, archiveCells: 98304 }
};
export const updateRates = {
  standard: { markers: 2500, terrain: 3500, models: 7000, telemetry: 250, trajectory: 1000 },
  reduced: { markers: 5000, terrain: 7000, models: 14000, telemetry: 500, trajectory: 2500 }
};
export const presets = {
  balanced: { terrain: "standard", resolution: "100", updates: "standard" },
  performance: { terrain: "economy", resolution: "75", updates: "reduced" },
  fidelity: { terrain: "full", resolution: "100", updates: "standard" }
};
const resolutionOptions = ["50", "75", "100"];

/** Reads the saved browser settings, or the Balanced preset. */
export function readSettings() {
  try {
    const saved = JSON.parse(localStorage.getItem(settingsStorage));
    if (Object.hasOwn(terrainQuality, saved?.terrain) && resolutionOptions.includes(saved.resolution)
        && Object.hasOwn(updateRates, saved.updates)) return saved;
  } catch {
    // The current tab can still apply view settings when storage is disabled.
  }
  return presets.balanced;
}

export function writeSettings(settings) {
  try {
    localStorage.setItem(settingsStorage, JSON.stringify(settings));
  } catch {
    // Settings remain active for this tab.
  }
}

export function readViewMode() {
  try {
    const mode = localStorage.getItem(viewStorage);
    if (mode === "2d" || mode === "3d") return mode;
  } catch {
    // The current tab can still choose a view when storage is disabled.
  }
  return "explore";
}

export function writeViewMode(mode) {
  try {
    localStorage.setItem(viewStorage, mode);
  } catch {
    // The current selection still applies in this tab.
  }
}

/** Restores the saved layer checkboxes. `inputs` maps a stable name to each checkbox. */
export function restoreLayers(inputs) {
  try {
    const saved = JSON.parse(localStorage.getItem(layerStorage));
    for (const [name, input] of Object.entries(inputs)) if (typeof saved?.[name] === "boolean") input.checked = saved[name];
  } catch {
    // The page defaults apply when storage is disabled or the saved value is unreadable.
  }
}

export function saveLayers(inputs) {
  try {
    localStorage.setItem(layerStorage, JSON.stringify(Object.fromEntries(
      Object.entries(inputs).map(([name, input]) => [name, input.checked]))));
  } catch {
    // The layers remain as chosen in this tab.
  }
}

/**
 * Keeps the full view in this tab's session storage across the reload that opens an updated
 * browser map, including selection, follow and the follow camera that the address fragment omits.
 */
export function saveUpdateView(view) {
  try {
    sessionStorage.setItem(updateViewStorage, JSON.stringify({ ...view, time: Date.now() }));
  } catch {
    // The map can still refresh if browser storage is disabled.
  }
}

/** Returns and forgets a view saved by saveUpdateView in the last two minutes, or null. */
export function takeUpdateView() {
  try {
    const view = JSON.parse(sessionStorage.getItem(updateViewStorage));
    sessionStorage.removeItem(updateViewStorage);
    const age = Date.now() - view?.time;
    if (age >= 0 && age < updateViewMillis) return view;
  } catch {
    // Fall back to the address fragment or the first view.
  }
  return null;
}

const viewModes = ["explore", "2d", "3d"];
const fragmentKeys = ["dim", "x", "y", "z", "zoom", "view", "yaw", "tilt"];

/**
 * Reads a view from the address fragment, for example `#dim=minecraft:overworld&x=12&y=70&z=-40&zoom=2.5&view=3d`.
 * Returns { dimension, x, y, z, scale, mode, azimuth, tilt } with only the valid fields, or null
 * without a dimension and position. The fragment never reaches the server.
 */
export function readViewFragment(hash) {
  const fragment = new URLSearchParams(hash.replace(/^#/, ""));
  const finite = (name, limit) => {
    if (!fragment.has(name)) return undefined;
    const value = Number(fragment.get(name));
    return Number.isFinite(value) && Math.abs(value) <= limit ? value : undefined;
  };
  const dimension = fragment.get("dim");
  const x = finite("x", 30_000_000), z = finite("z", 30_000_000), y = finite("y", 32_767);
  const scale = finite("zoom", maximumScale);
  if (!dimension || dimension.length > 256 || x === undefined || z === undefined || !(scale >= minimumScale)) return null;
  const view = { dimension, x, y, z, scale };
  const mode = fragment.get("view");
  if (viewModes.includes(mode)) view.mode = mode;
  const yaw = finite("yaw", 360), tilt = finite("tilt", 90);
  if (yaw !== undefined) view.azimuth = yaw * radiansPerDegree;
  if (tilt !== undefined) view.tilt = Math.max(minimumTilt, Math.min(maximumTilt, tilt * radiansPerDegree));
  return view;
}

/** Writes the view into the address fragment, keeping any other fragment parameters. */
export function viewFragment(hash, { dimension, camera, mode }) {
  const fragment = new URLSearchParams(hash.replace(/^#/, ""));
  for (const key of fragmentKeys) fragment.delete(key);
  const round = (value, places) => String(Number(value.toFixed(places)));
  fragment.set("dim", dimension);
  fragment.set("x", round(camera.x, 0));
  fragment.set("y", round(camera.y, 0));
  fragment.set("z", round(camera.z, 0));
  fragment.set("zoom", String(Number(camera.scale.toPrecision(4))));
  fragment.set("view", mode);
  if (mode === "3d") {
    fragment.set("yaw", round(camera.azimuth / radiansPerDegree, 1));
    fragment.set("tilt", round(camera.tilt / radiansPerDegree, 1));
  }
  return "#" + fragment.toString().replaceAll("%3A", ":");
}

/** Shows `settings` in the Settings form, naming the matching preset or Custom. */
export function showSettings(elements, settings) {
  elements["terrain-quality"].value = settings.terrain;
  elements["render-resolution"].value = settings.resolution;
  elements["live-updates"].value = settings.updates;
  elements["quality-preset"].value = Object.entries(presets).find(([, preset]) => preset.terrain === settings.terrain
    && preset.resolution === settings.resolution && preset.updates === settings.updates)?.[0] ?? "custom";
}

/** Calls `onChange(next)` when a preset or an individual setting is chosen. */
export function bindSettings(elements, current, onChange) {
  elements["quality-preset"].addEventListener("change", event => {
    const preset = presets[event.target.value];
    if (preset) onChange(preset);
  });
  for (const [id, property] of [["terrain-quality", "terrain"], ["render-resolution", "resolution"], ["live-updates", "updates"]]) {
    elements[id].addEventListener("change", event => onChange({ ...current(), [property]: event.target.value }));
  }
}

/**
 * Closes the Settings or Layers drawer that holds focus, returning focus to its toggle.
 * Otherwise closes an open drawer only when `orOpen` is set. Returns whether one closed.
 */
export function closeDrawer(elements, orOpen) {
  const drawers = [elements["map-settings"], elements["map-seed"], elements["map-navigation"], elements["map-drawer"]].filter(Boolean);
  const focused = drawers.find(drawer => drawer.open && drawer.contains(document.activeElement));
  const drawer = focused ?? (orOpen ? drawers.find(candidate => candidate.open) : null);
  if (!drawer) return false;
  drawer.open = false;
  if (focused) drawer.querySelector("summary").focus();
  return true;
}

export function setText(element, value) {
  if (element.textContent !== value) element.textContent = value;
}

export function setStatus(elements, status, label) {
  elements.connection.dataset.state = status;
  elements.connection.title = label;
  setText(elements.connection, label);
}

/** Shows the centred map message, or hides it when `title` is empty. */
export function setMessage(elements, title, detail) {
  setText(elements["empty-title"], title);
  setText(elements["empty-detail"], detail);
  elements.empty.hidden = !title;
}

export function formatNumber(value) {
  return number.format(value);
}

export function coordinates(x, z) {
  return "X " + number.format(Math.floor(x)) + "  Z " + number.format(Math.floor(z));
}

/** "minecraft:village_plains" → "Village Plains". */
/** "4 s", "3 min" or "2 h", for "last seen … ago". */
export function formatAge(milliseconds) {
  const seconds = Math.max(0, Math.round(milliseconds / 1000));
  if (seconds < 60) return number.format(seconds) + " s";
  if (seconds < 3600) return number.format(Math.floor(seconds / 60)) + " min";
  return number.format(Math.floor(seconds / 3600)) + " h";
}

export function registryLabel(kind) {
  return kind.split(":").pop().split(/[_/]/)
    .map(word => word.charAt(0).toUpperCase() + word.slice(1)).join(" ");
}

export function dimensionLabel(id) {
  return knownDimensions.get(id) ?? id;
}

/** Lists dimension `ids` in the picker and selects `selected`. */
export function showDimensions(elements, ids, selected) {
  const existing = [...elements.dimension.options].map(option => option.value);
  if (ids.length !== existing.length || ids.some((id, index) => id !== existing[index])) {
    elements.dimension.replaceChildren();
    if (ids.length === 0) elements.dimension.add(new Option("No dimensions sampled", ""));
    for (const id of ids) elements.dimension.add(new Option(dimensionLabel(id), id));
  }
  if (selected) elements.dimension.value = selected;
  elements.dimension.disabled = ids.length === 0;
}

export function showIntegration(elements, integrations) {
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

/**
 * The diagnostics layer status line.
 * @param {object} context
 * @param {string} context.layers requested layers ("mobs", "structures" or both), or ""
 * @param context.sample the diagnostics sample in view, or null
 * @param {boolean} context.ready whether the world is live
 * @param {boolean} context.unavailable whether the server lacks diagnostics
 * @param {boolean} context.dimension whether a dimension is selected
 * @param {boolean} context.zoomedOut whether the camera is too far out for diagnostics
 * @param {boolean} context.stale whether the sample is older than its freshness limit
 * @param {boolean} context.delayed whether the last request failed
 * @param {boolean} context.current whether the sample answers the current request
 */
export function diagnosticsMessage({ layers, sample, ready, unavailable, dimension, zoomedOut, stale, delayed, current }) {
  if (!ready) return sample ? "Reconnecting · showing last sample" : "Waiting for world data…";
  if (unavailable) return "Diagnostics unavailable on this server.";
  if (!dimension) return "Waiting for world data…";
  if (zoomedOut) return "Zoom in to see nearby diagnostics.";
  if (sample && stale) return "Diagnostics delayed · showing last sample";
  if (delayed) return sample ? "Reconnecting · showing last sample" : "Diagnostics temporarily unavailable. Retrying…";
  if (!sample || !current) return "Sampling nearby diagnostics…";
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
  return summaries.join(" · ");
}

/** The tracked-entity list. Rows are reused by id so focus and scroll survive updates. */
export class EntityList {
  constructor(elements, onSelect) {
    this.elements = elements;
    this.onSelect = onSelect;
    this.rows = new Map();
  }

  /**
   * @param {Array<[string, object, number|null]>} entries visible markers in display order, resolved for
   *   display, each with the milliseconds since it was last observed, or null while it is live
   * @param {string|null} selected
   * @param {boolean} hasDimension
   */
  show(entries, selected, hasDimension) {
    const { elements, rows } = this;
    const ids = new Set(entries.map(([id]) => id));
    const focused = document.activeElement;
    for (const [id, row] of rows) {
      if (!ids.has(id)) {
        row.item.remove();
        rows.delete(id);
      }
    }
    entries.forEach(([id, marker, age], index) => {
      let row = rows.get(id);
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
        button.addEventListener("click", () => this.onSelect(id));
        item.append(button);
        row = { item, button, name, location };
        rows.set(id, row);
      }
      const existing = elements.entities.children[index];
      if (row.item !== existing) elements.entities.insertBefore(row.item, existing ?? null);
      row.button.setAttribute("aria-pressed", String(selected === id));
      row.button.dataset.stale = String(age !== null);
      setText(row.name, marker.label);
      row.name.title = age === null ? marker.label : marker.label + " · last seen " + formatAge(age) + " ago";
      setText(row.location, number.format(Math.floor(marker.x)) + ", " + number.format(Math.floor(marker.z)));
    });
    if (focused !== document.activeElement && elements.entities.contains(focused)) {
      focused.focus({ preventScroll: true });
    }
    elements.count.hidden = !hasDimension;
    setText(elements.count, number.format(entries.length));
    elements["entity-empty"].hidden = entries.length > 0;
    setText(elements["entity-empty"], hasDimension
      ? "No visible markers in this dimension."
      : "Markers will appear here as Observatory finds them.");
  }
}

/**
 * Fills the selection details for a marker or a structure.
 * @param elements
 * @param marker the selected marker resolved for display, or null
 * @param structure the selected structure, or null
 * @param {string|null} model a description of the craft's captured geometry, or null to hide it
 * @param {number|null} age milliseconds since the marker was last observed, or null while it is live
 */
export function showSelection(elements, marker, structure, model, age = null) {
  if (marker) {
    setText(elements["selected-name"], marker.label);
    elements["selected-name"].title = marker.kind === "mob" ? marker.type : marker.label;
    const location = coordinates(marker.x, marker.z) + "  Y " + number.format(Math.floor(marker.y));
    setText(elements["selected-position"], location);
  }
  if (structure) {
    const { minX, minY, minZ, maxX, maxY, maxZ } = structure.bounds;
    setText(elements["selected-name"], registryLabel(structure.kind));
    elements["selected-name"].title = structure.kind;
    setText(elements["selected-position"], coordinates(minX, minZ) + "  Y " + number.format(minY));
    setText(elements["selected-diagnostic"],
      "to " + coordinates(maxX, maxZ) + "  Y " + number.format(maxY) + " · " + structure.kind);
  }
  const mob = marker?.kind === "mob" ? marker : null;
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
  elements["selected-age"].hidden = !marker || age === null;
  if (marker && age !== null) setText(elements["selected-age"], "Last seen " + formatAge(age) + " ago");
  elements.follow.hidden = Boolean(structure);
  elements["selected-model"].hidden = model === null;
  if (model !== null) setText(elements["selected-model"], model);
  elements.selection.hidden = !marker && !structure;
}

export function showFollowing(elements, following) {
  elements.follow.setAttribute("aria-pressed", String(following));
  setText(elements.follow, following ? "Stop follow" : "Follow");
}

/**
 * Shows the follow camera controls while an airship is followed. Orbit and Chase need the 3D view,
 * so they are disabled while it is unavailable; Trail also works overhead.
 */
export function showFollowCamera(elements, { visible, mode, adaptive, tiltedAvailable }) {
  elements["follow-controls"].hidden = !visible;
  const camera = elements["follow-camera"];
  const overhead = new Set(["fixed", "trail"]);
  for (const option of camera.options) option.disabled = !overhead.has(option.value) && !tiltedAvailable;
  camera.value = tiltedAvailable || overhead.has(mode) ? mode : "fixed";
  elements["follow-adaptive"].checked = adaptive;
}

/** Shows the tilt in the camera-angle picker: a preset or "Custom · N°". */
export function showCameraAngle(elements, tilt) {
  const degrees = tilt / radiansPerDegree;
  const preset = tiltPresets.find(value => Math.abs(value - degrees) < .000001);
  const custom = elements["custom-camera-angle"];
  custom.hidden = preset !== undefined;
  if (!custom.hidden) setText(custom, `Custom · ${Math.round(degrees)}°`);
  elements["camera-angle"].value = preset === undefined ? "custom" : String(preset);
}

/**
 * Updates the view buttons, camera controls and help for the chosen and displayed views.
 * @param {{preferred: string, mode: string, hasRelief: boolean, unavailable: boolean, restoring: boolean,
 *   tilt: number}} view `restoring` marks a lost WebGL context that the browser may restore
 */
export function showViewMode(elements, { preferred, mode, hasRelief, unavailable, restoring, tilt }) {
  const explore = preferred === "explore";
  const tilted = mode === "3d";
  elements.viewport.dataset.mode = mode;
  elements["view-explore"].setAttribute("aria-pressed", String(explore));
  elements["view-2d"].setAttribute("aria-pressed", String(!explore && !tilted));
  elements["view-3d"].setAttribute("aria-pressed", String(!explore && tilted));
  elements["view-3d"].disabled = !hasRelief;
  elements["view-3d"].title = restoring ? "Restoring 3D graphics · overhead map active"
    : unavailable ? "WebGL2 unavailable · overhead map active"
    : hasRelief ? "Fixed tilted view" : "Waiting for elevation or craft data";
  elements.relief.hidden = elements.rotate.hidden = !tilted;
  elements["automatic-camera-angle"].hidden = !explore;
  if (explore) {
    elements["custom-camera-angle"].hidden = true;
    elements["camera-angle"].value = "auto";
  } else showCameraAngle(elements, tilt);
  setText(elements["map-help"], explore
    ? "Scroll or pinch over a place to zoom in and tilt. Drag to pan, or press F to fit the map."
    : tilted ? "Drag to pan. Right-drag or Shift-drag to tilt and turn, or twist two fingers to turn. Scroll or pinch to zoom. Q and E rotate, and F fits the map."
      : "Drag to pan. Scroll or pinch to zoom. Use the arrow keys, + or −, and F to fit.");
}

/**
 * The airship rename form, for holders of the management key. Saved names show immediately
 * and give way to the server's label once a snapshot carries it.
 */
export class AirshipRenameEditor {
  /**
   * @param elements
   * @param {object} options
   * @param {string} options.key management key, or ""
   * @param {() => boolean} options.ready whether the world is live
   * @param {() => string|null} options.selectedShip UUID of the selected craft
   * @param {() => {id: string, label: string}|null} options.selectedCraft the selected, visible craft and its label
   * @param {() => void} options.onKeyLost the server rejected the management key
   * @param {() => void} options.onChange a name was saved or the editor changed
   */
  constructor(elements, { key, ready, selectedShip, selectedCraft, onKeyLost, onChange }) {
    this.elements = elements;
    this.key = key;
    this.hooks = { ready, selectedShip, selectedCraft, onKeyLost, onChange };
    this.id = null;
    this.request = null;
    this.feedback = null;
    this.names = new Map();
    const { "rename-airship": pencil, "airship-rename": form, "airship-name": input } = elements;
    pencil.addEventListener("click", () => this.toggle());
    form.addEventListener("submit", event => {
      event.preventDefault();
      this.save(input.value);
    });
    form.addEventListener("keydown", event => {
      if (event.key === "Escape") {
        event.preventDefault();
        this.close(true);
      }
    });
    input.addEventListener("input", event => {
      event.target.removeAttribute("aria-invalid");
      if (this.feedback?.error) {
        this.feedback = null;
        this.update(this.id);
      }
    });
    elements["reset-airship-name"].addEventListener("click", () => this.save(""));
    elements["cancel-airship-rename"].addEventListener("click", () => this.close(true));
  }

  /** The label to show for a craft, including a name saved moments ago. */
  label(marker, id) {
    if (!this.names.size) return marker.label;
    const pending = this.names.get(id);
    if (!pending) return marker.label;
    if (marker.label === pending.name || performance.now() > pending.until) {
      this.names.delete(id);
      return marker.label;
    }
    return pending.name;
  }

  /** Shows the editor state for craft `id`, or hides the pencil when it can't be renamed. */
  update(id) {
    const { elements } = this;
    const pencil = elements["rename-airship"];
    const form = elements["airship-rename"];
    const status = elements["rename-airship-status"];
    const ready = this.hooks.ready();
    const editable = Boolean(id && this.key);
    if (!editable || this.id !== id) this.id = null;
    if (this.feedback?.id !== id) this.feedback = null;
    const pending = Boolean(this.request);
    const open = this.id !== null;
    pencil.hidden = !editable;
    pencil.disabled = !ready || pending;
    pencil.setAttribute("aria-expanded", String(open));
    form.hidden = !open;
    elements["airship-name"].readOnly = pending;
    elements["save-airship-name"].disabled = !ready || pending;
    elements["reset-airship-name"].disabled = !ready || pending;
    status.hidden = !this.feedback;
    setText(status, this.feedback?.message ?? "");
    status.dataset.error = String(Boolean(this.feedback?.error));
  }

  close(restoreFocus = false) {
    this.id = null;
    this.feedback = null;
    this.update(this.hooks.selectedShip());
    const pencil = this.elements["rename-airship"];
    if (restoreFocus && !pencil.hidden) pencil.focus();
  }

  /** Opens the editor for the selected craft with its current name filled in, or closes it. */
  toggle() {
    if (this.id) return this.close(true);
    const craft = this.hooks.selectedCraft();
    if (!craft || !this.key || !this.hooks.ready() || this.request) return;
    this.id = craft.id;
    this.feedback = null;
    this.update(craft.id);
    const input = this.elements["airship-name"];
    input.value = craft.label;
    input.removeAttribute("aria-invalid");
    input.select();
    input.focus();
  }

  /** Forgets saved names and aborts a pending save, for example after access is lost. */
  reset() {
    this.request?.abort();
    this.names.clear();
  }

  async save(value) {
    const id = this.id;
    if (!id || !this.key || !this.hooks.ready() || this.request) return;
    const name = value.trim();
    const input = this.elements["airship-name"];
    if ([...name].length > maximumAirshipNameLength || /[\u0000-\u001f\u007f-\u009f\u2028\u2029]/.test(name)) {
      this.feedback = { id, message: "Use up to 48 characters on one line.", error: true };
      this.update(id);
      input.setAttribute("aria-invalid", "true");
      input.focus();
      return;
    }
    input.removeAttribute("aria-invalid");
    const controller = new AbortController();
    this.request = controller;
    this.feedback = { id, message: name ? "Saving name…" : "Resetting name…" };
    this.update(id);
    const timeout = setTimeout(() => controller.abort(), 10000);
    let message = "Couldn’t save the name. Try again.";
    let saved = false;
    try {
      const response = await fetch("/api/v1/airships/" + id + "/name", {
        method: "POST",
        headers: { Authorization: "Bearer " + this.key, "Content-Type": "application/json" },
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
          this.names.set(id, { name: renamed.name, until: performance.now() + pendingNameMillis });
          while (this.names.size > maximumPendingNames) this.names.delete(this.names.keys().next().value);
          message = name ? "Name saved." : "Name reset.";
          saved = true;
        }
      } else if (response.status === 401 || response.status === 403) {
        this.hooks.onKeyLost();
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
      this.request = null;
    }
    const editorOpen = this.id === id;
    if (editorOpen && saved) this.id = null;
    if (this.hooks.selectedShip() === id) this.feedback = { id, message, error: !saved };
    this.hooks.onChange();
    if (editorOpen && saved) this.elements["rename-airship"].focus();
  }
}
