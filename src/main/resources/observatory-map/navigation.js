/**
 * Shared waypoints and airship approaches (docs/NAVIGATION.md): the Navigation drawer, editing
 * with a management link, live approach guidance, and their drawing and hit testing on the map.
 *
 * The waypoint and approach lists and the guidance readout are feeds on the map's session
 * (feed.js): they share its key and listener run, pause while the page is hidden, and stop when
 * access is lost. Edits are single requests with the management key.
 */
import { createFeed } from "./feed.js";

const categories = new Map([
  ["waypoint", ["Waypoint", "#e0e7ec"]], ["base", ["Base", "#85c9ff"]], ["dock", ["Dock", "#f2bd75"]],
  ["landing_pad", ["Landing pad", "#6de5c8"]], ["entrance", ["Entrance", "#b9a4ff"]],
  ["contact", ["Contact", "#ffad90"]], ["event", ["Event", "#f8d884"]]
]);
const gatesLimit = 32;
const worldLimit = 30_000_000;
const idPattern = /^[a-zA-Z0-9_-]{1,64}$/;
const angle = Math.PI / 180;
const metric = new Intl.NumberFormat(undefined, { maximumFractionDigits: 1 });
const plain = { x: 0, y: 0, z: 0 };
const statusLabels = {
  stale: "Waiting for fresh telemetry", airship_unavailable: "Airship no longer tracked",
  telemetry_unavailable: "Flight telemetry unavailable", reference_unavailable: "Ship orientation unavailable",
  wrong_dimension: "Airship is in another dimension"
};

function categoryName(category) {
  if (categories.has(category)) return categories.get(category)[0];
  return category.replaceAll("_", " ").replaceAll("-", " ").replace(/^./, character => character.toUpperCase());
}

function categoryColor(category) { return categories.get(category)?.[1] ?? "#e0e7ec"; }

function coordinates({ x, y, z }) { return `${metric.format(x)}  ${metric.format(y)}  ${metric.format(z)}`; }

function pointIsValid(point) {
  return point != null && [point.x, point.y, point.z].every(value => Number.isFinite(value) && Math.abs(value) <= worldLimit);
}

function readNumber(input) { return input.value === "" ? null : input.valueAsNumber; }

function markerKey(marker) { return marker.source + "/" + marker.id; }

function signed(value, unit, positive, negative) {
  if (!Number.isFinite(value)) return "—";
  const magnitude = metric.format(Math.abs(value));
  return magnitude === "0" ? magnitude + unit : magnitude + unit + " " + (value > 0 ? positive : negative);
}

function measured(value, unit) { return Number.isFinite(value) ? metric.format(value) + unit : "—"; }

function setOptions(select, entries, placeholder, selected) {
  const signature = JSON.stringify(entries);
  if (select.dataset.options !== signature) {
    const options = entries.map(([value, label]) => new Option(label, value));
    if (placeholder) options.unshift(new Option(placeholder, ""));
    select.replaceChildren(...options);
    select.dataset.options = signature;
  }
  if (select.value !== selected) select.value = selected;
}

function coordinateInputs(container, prefix) {
  for (const axis of ["x", "y", "z"]) {
    const label = document.createElement("label");
    label.textContent = axis.toUpperCase();
    const input = document.createElement("input");
    input.type = "number";
    input.step = "any";
    input.min = -worldLimit;
    input.max = worldLimit;
    input.name = prefix + axis;
    input.required = true;
    label.append(input);
    container.append(label);
  }
}

function readCoordinates(form, prefix) {
  return Object.fromEntries(["x", "y", "z"].map(axis => [axis, readNumber(form.elements.namedItem(prefix + axis))]));
}

function writeCoordinates(form, prefix, position) {
  for (const axis of ["x", "y", "z"]) form.elements.namedItem(prefix + axis).value = position[axis] ?? "";
}

function rowButton({ name, description, selected, leading, className }) {
  const button = document.createElement("button");
  button.type = "button";
  button.setAttribute("aria-pressed", String(selected));
  const icon = document.createElement("span");
  icon.setAttribute("aria-hidden", "true");
  icon.className = className ?? "";
  icon.textContent = leading ?? "";
  const title = document.createElement("b");
  title.textContent = name;
  title.title = name;
  const subtitle = document.createElement("small");
  subtitle.textContent = description;
  button.append(icon, title, subtitle);
  return button;
}

function defaultGate(index, position, headingDegrees = 0) {
  return { name: ["Entry", "Lineup", "Final", "Dock"][index] ?? `Gate ${index + 1}`, ...position,
    headingDegrees, horizontalTolerance: 4, verticalTolerance: 2, headingToleranceDegrees: 15 };
}

function deployedDraft(draft) {
  return draft?.id && draft.revision ? draft : null;
}

async function requestJson(path, token, signal, etag, method = "GET", body) {
  const headers = { Authorization: "Bearer " + token, Accept: "application/json" };
  if (body) headers["Content-Type"] = "application/json";
  if (etag) headers["If-None-Match"] = etag;
  const response = await fetch(path, { method, headers, signal, body: body ? JSON.stringify(body) : undefined,
    cache: "no-store", credentials: "omit", redirect: "error", referrerPolicy: "no-referrer" });
  const result = { status: response.status, etag: response.headers.get("ETag"), run: response.headers.get("X-Observatory-Run") };
  if (response.status !== 204 && response.status !== 304) {
    try { result.data = await response.json(); } catch { /* Older builds can return plain text. */ }
  }
  return result;
}

export class MapNavigation {
  /**
   * @param {object} options
   * @param options.session the map's feed session
   * @param {(position: {x: number, y: number, z: number}) => void} options.center moves the map to a position
   * @param {(point: {x: number, y: number}|null) => {x: number, y: number, z: number}} options.placementPoint the
   *   world position under a viewport point, or at the map centre for null
   * @param {() => void} options.invalidated repaints the map overlay
   * @param {() => void} options.onReadDenied the map key was rejected
   * @param {() => void} options.onWriteDenied the management key was rejected
   */
  constructor({ session, center, placementPoint, invalidated, onReadDenied, onWriteDenied }) {
    Object.assign(this, { session, center, placementPoint, invalidated, onReadDenied, onWriteDenied });
    const ids = ["map", "map-navigation", "map-waypoints", "map-approaches", "waypoints-tab", "approaches-tab",
      "waypoints-panel", "approaches-panel", "waypoint-new", "waypoint-edit", "waypoint-remove-external", "waypoint-form", "waypoint-cancel",
      "waypoint-delete", "waypoint-pick", "waypoint-detail", "waypoint-title", "waypoint-description", "waypoints-list",
      "waypoints-empty", "waypoint-category-filter", "waypoint-coordinates", "approach-select", "approach-new", "approaches-empty",
      "approach-ship", "bow-offset", "approach-draft", "approach-tools", "approach-detail", "approach-title", "approach-edit",
      "approach-focus", "approach-form", "approach-cancel", "approach-delete", "gate-add", "gate-remove", "gate-earlier",
      "gate-later", "gate-pick", "gate-fields", "gate-coordinates", "gate-editor-list", "approach-guidance", "active-gate",
      "next-gate", "guidance-status", "guidance-metrics", "altitude-profile", "approach-length", "profile-chart",
      "navigation-placement", "navigation-placement-label", "navigation-placement-cancel", "navigation-feedback",
      "navigation-delete-dialog", "navigation-delete-title"];
    this.ui = Object.fromEntries(ids.map(id => [id, document.getElementById(id)]));
    this.scope = {};
    this.state = { tab: "waypoints", markers: [], approaches: [], marker: null, approach: "", ship: "", activeGate: 0,
      filter: "", placement: null, waypointEditor: null, approachEditor: null, guidance: null };
    this.lists = { markers: { path: "/api/v1/markers" }, approaches: { path: "/api/v1/approaches" } };
    this.scopeAbort = new AbortController();
    this.hitPoints = [];
    this.markerRows = new Map();
    this.listFeed = createFeed(session, {
      name: "navigationLists", cycle: request => this.pollLists(request), timeout: 8000, checkRun: true,
      interval: () => this.listInterval(), wanted: () => this.listsWanted()
    });
    this.guidanceFeed = createFeed(session, {
      name: "guidance", cycle: request => this.pollGuidance(request), timeout: 3500, priority: "high", checkRun: true,
      backoff: 4, interval: () => this.scope.reduced ? 1000 : 500, wanted: () => this.guidanceWanted()
    });
    this.bind();
    this.refresh();
  }

  bind() {
    const { ui, state } = this;
    const click = (id, action) => ui[id].addEventListener("click", action);
    coordinateInputs(ui["waypoint-coordinates"], "");
    coordinateInputs(ui["gate-coordinates"], "gate-");
    click("waypoints-tab", () => this.setTab("waypoints"));
    click("approaches-tab", () => this.setTab("approaches"));
    for (const tab of [ui["waypoints-tab"], ui["approaches-tab"]]) {
      tab.addEventListener("keydown", event => {
        if (!["ArrowLeft", "ArrowRight", "Home", "End"].includes(event.key)) return;
        event.preventDefault();
        const next = event.key === "Home" ? "waypoints" : event.key === "End" ? "approaches"
          : state.tab === "waypoints" ? "approaches" : "waypoints";
        this.setTab(next);
        ui[next + "-tab"].focus();
      });
    }
    ui["map-navigation"].addEventListener("toggle", () => {
      if (!ui["map-navigation"].open) this.stopPlacement();
      this.scheduleLists(0);
    });
    ui["map-navigation"].addEventListener("keydown", event => {
      if (event.key !== "Escape") return;
      event.preventDefault();
      if (!this.stopPlacement(true)) {
        ui["map-navigation"].open = false;
        ui["map-navigation"].querySelector("summary").focus();
      }
    });
    for (const id of ["map-waypoints", "map-approaches"]) {
      ui[id].addEventListener("change", () => {
        this.scheduleLists(0);
        this.invalidated();
      });
    }
    ui["waypoint-category-filter"].addEventListener("change", event => {
      state.filter = event.target.value;
      this.refresh();
    });
    click("waypoint-new", () => this.editWaypoint());
    click("waypoint-edit", () => this.editWaypoint(this.selectedWaypoint()));
    click("waypoint-remove-external", () => this.confirmDelete("waypoint", this.selectedWaypoint()));
    click("waypoint-delete", () => this.confirmDelete("waypoint"));
    click("waypoint-cancel", () => this.closeEditor("waypoint", true));
    click("waypoint-pick", () => this.togglePlacement("waypoint"));
    ui["waypoint-form"].addEventListener("input", () => {
      const editor = state.waypointEditor;
      if (editor) Object.assign(editor, this.waypointValues());
      this.invalidated();
    });
    ui["waypoint-form"].addEventListener("submit", event => {
      event.preventDefault();
      this.saveWaypoint();
    });
    ui["approach-select"].addEventListener("change", event => this.chooseApproach(event.target.value));
    ui["approach-ship"].addEventListener("change", event => {
      state.ship = event.target.value;
      this.restoreOffset();
      this.resetGuidance();
      this.refresh();
    });
    ui["bow-offset"].addEventListener("input", () => {
      if (ui["bow-offset"].validity.valid && this.scope.worldId && state.ship) {
        try { localStorage.setItem(this.offsetKey(), String(this.bowOffset())); } catch { /* Current tab keeps the value. */ }
      }
      this.resetGuidance();
      this.refresh();
    });
    click("approach-new", () => this.editApproach());
    click("approach-draft", () => this.capture());
    click("approach-edit", () => this.editApproach(this.selectedApproach()));
    click("approach-focus", () => {
      const selected = this.selectedApproach();
      if (selected) this.center(selected.gates[state.activeGate]);
    });
    click("approach-delete", () => this.confirmDelete("approach"));
    click("approach-cancel", () => this.closeEditor("approach", true));
    for (const [id, action] of [["gate-add", () => this.addGate()], ["gate-remove", () => this.removeGate()],
      ["gate-earlier", () => this.moveGate(-1)], ["gate-later", () => this.moveGate(1)],
      ["gate-pick", () => this.togglePlacement("gate")]]) click(id, action);
    ui["approach-form"].addEventListener("input", () => {
      this.readGateFields();
      this.renderGateList();
      this.renderProfile();
      this.invalidated();
    });
    ui["approach-form"].addEventListener("submit", event => {
      event.preventDefault();
      this.saveApproach();
    });
    ui["active-gate"].addEventListener("change", event => this.chooseGate(Number(event.target.value)));
    click("next-gate", () => {
      const approach = this.selectedApproach();
      if (approach && state.activeGate < approach.gates.length - 1) this.chooseGate(state.activeGate + 1);
    });
    click("navigation-placement-cancel", () => this.stopPlacement(true));
    ui["navigation-delete-dialog"].addEventListener("close", event => {
      const action = this.deleteAction;
      this.deleteAction = null;
      if (action && event.target.returnValue === "delete") this.deleteSaved(action.kind, action.record);
    });
  }

  setScope(next) {
    const former = this.scope;
    const differentRun = former.run !== next.run || former.key !== next.key;
    const newDimension = former.dimension !== next.dimension;
    const newScope = differentRun || newDimension;
    const connectionLost = former.active && !next.active;
    const worldId = differentRun ? null : former.worldId;
    this.scope = { ...next, worldId };
    if (newScope || connectionLost) {
      this.scopeAbort.abort();
      this.scopeAbort = new AbortController();
      this.listFeed.stop();
      this.operation = null;
      this.resetGuidance();
    }
    if (newScope) {
      const { state } = this;
      const previousApproach = this.selectedApproach();
      this.resume = differentRun && !newDimension && former.key === next.key && former.worldId
        ? { worldId: former.worldId, marker: state.marker, approach: previousApproach?.id,
          revision: previousApproach?.revision, ship: state.ship, gate: state.activeGate } : null;
      Object.assign(state, { markers: [], approaches: [], marker: null, approach: "", ship: "", activeGate: 0,
        filter: "", waypointEditor: null, approachEditor: null, guidance: null });
      for (const list of Object.values(this.lists)) Object.assign(list, { etag: null, status: null });
      this.hitPoints = [];
      this.deleteAction = null;
      this.ui["navigation-delete-dialog"].close();
      this.stopPlacement();
      this.setFeedback("");
    }
    if (!next.active || !next.manage) this.stopPlacement();
    const liveShip = next.selectedShip ?? "";
    const changedSelection = former.selectedShip !== liveShip;
    if ((changedSelection || !this.state.ship) && liveShip && next.ships.some(ship => ship.id === liveShip)) {
      if (liveShip !== this.state.ship) {
        this.state.ship = liveShip;
        this.restoreOffset();
        this.resetGuidance();
      }
    }
    if (newScope || newDimension || former.active !== next.active || former.manage !== next.manage
        || former.selectedShip !== next.selectedShip || former.ships?.map(ship => ship.id + "\0" + ship.label).join("\n")
          !== next.ships.map(ship => ship.id + "\0" + ship.label).join("\n")) this.refresh();
    this.scheduleLists(newScope || !former.active ? 0 : undefined);
    this.scheduleGuidance(0);
  }

  setTab(tab) {
    if (this.state.tab === tab) return;
    this.state.tab = tab;
    this.stopPlacement();
    this.setFeedback("");
    for (const id of ["waypoints", "approaches"]) {
      const selected = id === tab;
      this.ui[id + "-tab"].setAttribute("aria-selected", String(selected));
      this.ui[id + "-tab"].tabIndex = selected ? 0 : -1;
      this.ui[id + "-panel"].hidden = !selected;
    }
    this.refresh();
  }

  isWritable() { return !!(this.scope.active && this.scope.manage && !this.operation); }
  hasOpenEdit() {
    return Boolean(this.state.waypointEditor || this.state.approachEditor || this.operation || this.deleteAction);
  }
  selectedWaypoint() { return this.state.markers.find(marker => markerKey(marker) === this.state.marker); }
  selectedApproach() { return this.state.approaches.find(approach => approach.id === this.state.approach); }
  bowOffset() { return readNumber(this.ui["bow-offset"]) ?? 0; }
  offsetKey() { return "observatory.navigation.bow." + this.scope.worldId + "." + this.state.ship; }

  restoreOffset() {
    let offset = 0;
    if (this.scope.worldId && this.state.ship) {
      try { offset = Number(localStorage.getItem(this.offsetKey())); } catch { /* Storage can be unavailable. */ }
    }
    this.ui["bow-offset"].value = Number.isFinite(offset) && Math.abs(offset) <= 360 ? offset : 0;
  }

  trackWaypoint(id, center = false) {
    const marker = this.state.markers.find(candidate => markerKey(candidate) === id);
    if (!marker) return false;
    this.state.marker = id;
    this.ui["map-navigation"].open = true;
    this.setTab("waypoints");
    if (center) this.center(marker);
    this.refresh();
    this.invalidated();
    return true;
  }

  chooseApproach(id) {
    this.state.approach = id;
    this.state.activeGate = 0;
    this.resetGuidance();
    this.refresh();
    this.invalidated();
  }

  chooseGate(index, open = false) {
    const approach = this.selectedApproach();
    if (!approach?.gates[index]) return false;
    this.state.activeGate = index;
    if (open) {
      this.ui["map-navigation"].open = true;
      this.setTab("approaches");
    }
    this.resetGuidance();
    this.refresh();
    this.invalidated();
    return true;
  }

  shownMarkers() {
    const now = Date.now();
    return this.state.markers.filter(marker => (!this.state.filter || marker.category === this.state.filter)
      && (marker.expiresAt == null || this.scope.active && marker.expiresAt > now));
  }

  refresh() {
    this.renderWaypoints();
    this.renderApproaches();
    this.renderGuidance();
    this.renderProfile();
  }

  renderWaypoints() {
    const { ui, state } = this;
    const writable = this.isWritable();
    const available = this.lists.markers.status === 200;
    const editor = state.waypointEditor;
    const selected = this.selectedWaypoint();
    ui["waypoint-form"].hidden = !editor;
    ui["waypoint-new"].disabled = !writable || !available || !!editor;
    ui["waypoint-new"].title = this.scope.manage ? "Place a waypoint" : "Open a map management link to make changes";
    ui["waypoint-detail"].hidden = !selected || !!editor;
    ui["waypoint-edit"].hidden = selected?.source !== "manual";
    ui["waypoint-edit"].disabled = !writable;
    ui["waypoint-remove-external"].hidden = !selected || selected.source === "manual" || !this.scope.manage;
    ui["waypoint-remove-external"].disabled = !writable;
    ui["waypoint-delete"].hidden = !editor?.id;
    ui["waypoint-form"].querySelector('button[type="submit"]').disabled = !writable;
    const filters = [...new Set(state.markers.map(marker => marker.category))]
      .map(category => [category, categoryName(category)]).sort((a, b) => a[1].localeCompare(b[1]));
    if (!filters.some(([id]) => id === state.filter)) state.filter = "";
    setOptions(ui["waypoint-category-filter"], filters, "All categories", state.filter);
    ui["waypoint-category-filter"].disabled = !filters.length;
    const markers = this.shownMarkers();
    const list = ui["waypoints-list"];
    const keys = new Set(markers.map(markerKey));
    for (const [id, row] of this.markerRows) {
      if (keys.has(id)) continue;
      row.remove();
      this.markerRows.delete(id);
    }
    for (const [index, marker] of markers.entries()) {
      const id = markerKey(marker);
      let row = this.markerRows.get(id);
      if (!row) {
        row = document.createElement("li");
        const button = rowButton({ name: marker.label, description: "", selected: false, className: "waypoint-dot" });
        button.addEventListener("click", () => this.trackWaypoint(id, true));
        row.append(button);
        this.markerRows.set(id, row);
      }
      const [icon, name, type] = row.firstElementChild.children;
      icon.style.color = categoryColor(marker.category);
      if (name.textContent !== marker.label) name.textContent = name.title = marker.label;
      const description = categoryName(marker.category) + (marker.expiresAt != null ? " · Live" : "");
      if (type.textContent !== description) type.textContent = description;
      row.firstElementChild.setAttribute("aria-pressed", String(state.marker === id));
      if (list.children[index] !== row) list.insertBefore(row, list.children[index] ?? null);
    }
    ui["waypoints-empty"].hidden = markers.length > 0 || !!editor;
    ui["waypoints-empty"].textContent = this.listMessage("markers", state.filter ? "No waypoints in this category" : "No waypoints in this dimension");
    if (selected) {
      ui["waypoint-title"].textContent = selected.label;
      const source = selected.source === "manual" ? "" : ` · ${selected.source}`;
      ui["waypoint-description"].textContent = `XYZ ${coordinates(selected)} · ${categoryName(selected.category)}${source}`;
    }
  }

  renderApproaches() {
    const { ui, state } = this;
    const editor = state.approachEditor;
    const selected = this.selectedApproach();
    const available = this.lists.approaches.status === 200;
    const writable = this.isWritable();
    ui["approach-new"].disabled = !writable || !available || !!editor;
    ui["approach-new"].title = this.scope.manage ? "Create an approach" : "Open a map management link to make changes";
    setOptions(ui["approach-select"], state.approaches.map(approach => [approach.id, approach.name]), "Select approach", state.approach);
    ui["approach-select"].disabled = !!editor || !state.approaches.length;
    ui["approaches-empty"].hidden = !!selected || !!editor || state.approaches.length > 0;
    ui["approaches-empty"].textContent = this.listMessage("approaches", "No saved approaches in this dimension");
    ui["approach-tools"].hidden = !selected && (!this.scope.manage || !this.scope.ships?.length) || !!editor;
    const ships = (this.scope.ships ?? []).map(ship => [ship.id, ship.label]);
    if (state.ship && !ships.some(([id]) => id === state.ship)) ships.push([state.ship, "Airship unavailable"]);
    setOptions(ui["approach-ship"], ships, "Select airship", state.ship);
    ui["approach-ship"].disabled = !ships.length;
    ui["bow-offset"].disabled = !state.ship;
    ui["approach-draft"].hidden = !this.scope.manage;
    ui["approach-draft"].disabled = !writable || !available || !this.canUseShip();
    ui["approach-detail"].hidden = !selected || !!editor;
    ui["approach-title"].textContent = selected ? selected.name + " · v" + selected.revision : "";
    ui["approach-edit"].disabled = !writable;
    ui["approach-edit"].hidden = !this.scope.manage;
    ui["approach-form"].hidden = !editor;
    ui["approach-delete"].hidden = !deployedDraft(editor);
    ui["approach-form"].querySelector('button[type="submit"]').disabled = !writable || (editor?.gates.length ?? 0) < 2;
    ui["gate-add"].disabled = !writable || (editor?.gates.length ?? 0) >= gatesLimit;
  }

  listMessage(name, empty) {
    if (!this.scope.active) return "Waiting for world";
    const status = this.lists[name].status;
    if (status === 404) return "Navigation is unavailable in this version";
    if (status === 200) return empty;
    return status == null ? "Loading…" : "Unable to refresh. Retrying…";
  }

  canUseShip() {
    return this.scope.ships?.some(ship => ship.id === this.state.ship) && this.ui["bow-offset"].validity.valid;
  }

  listInterval() { return this.scope.reduced ? 5000 : 2750; }

  /** Lists refresh while they are shown: the drawer is open, waypoints are drawn, or an approach is selected. */
  listsWanted() {
    return !this.operation && !!this.scope.active && !!this.scope.dimension
      && (this.ui["map-navigation"].open || this.ui["map-waypoints"].checked || !!this.state.approach);
  }

  scheduleLists(delay = this.listInterval()) {
    this.listFeed.sync(delay);
    if (delay === 0 && this.listFeed.scheduled) this.listFeed.expedite(0);
  }

  async pollLists(request) {
    const { dimension } = this.scope;
    const query = "?" + new URLSearchParams({ dimension });
    // A list from another listener run or a failed request leaves that list as it was.
    const results = await Promise.allSettled(Object.entries(this.lists).map(async ([name, feed]) => {
      const response = await request.fetch(feed.path + query, feed.etag);
      let data;
      if (response.status === 200) {
        try { data = await request.json(response); } catch (error) { if (!request.current()) throw error; }
      }
      return [name, response, data];
    }));
    if (!request.current() || this.scope.dimension !== dimension) return null;
    let changed = false;
    for (const result of results) {
      if (result.status !== "fulfilled") continue;
      const [name, response, data] = result.value;
      const { status } = response;
      const feed = this.lists[name];
      if (status === 304) {
        feed.status = 200;
        continue;
      }
      feed.status = status;
      if (status !== 200) continue;
      if (data?.schemaVersion !== 1 || data.dimension !== dimension || !Array.isArray(data[name])) {
        feed.status = 422;
        continue;
      }
      if (data.worldId && this.scope.worldId && data.worldId !== this.scope.worldId) continue;
      if (data.worldId && !this.scope.worldId) {
        this.scope.worldId = data.worldId;
        this.restoreOffset();
      }
      const previous = this.selectedApproach();
      this.state[name] = this.readList(name, data[name], dimension);
      this.restoreSelection(name, data.worldId);
      feed.etag = response.headers.get("ETag");
      changed = true;
      if (name === "approaches") {
        const next = this.selectedApproach();
        if (!next && this.state.approach) this.state.approach = "";
        if (previous?.revision !== next?.revision) {
          this.state.activeGate = Math.min(this.state.activeGate, Math.max(0, (next?.gates.length ?? 1) - 1));
          this.resetGuidance();
        }
      }
    }
    this.refresh();
    if (changed || this.state.markers.some(marker => marker.expiresAt != null)) this.invalidated();
  }

  restoreSelection(name, worldId) {
    const resume = this.resume;
    if (!resume || !worldId) return;
    if (resume.worldId !== worldId) {
      this.resume = null;
      return;
    }
    if (name === "markers" && resume.marker) {
      if (this.state.markers.some(marker => markerKey(marker) === resume.marker)) this.state.marker = resume.marker;
      resume.marker = null;
    }
    if (name === "approaches" && resume.approach) {
      const restored = this.state.approaches.find(approach => approach.id === resume.approach);
      if (restored) {
        this.state.approach = restored.id;
        this.state.activeGate = restored.revision === resume.revision ? resume.gate : 0;
        if (this.scope.ships.some(ship => ship.id === resume.ship)) {
          this.state.ship = resume.ship;
          this.restoreOffset();
        }
      }
      resume.approach = null;
    }
    if (!resume.marker && !resume.approach) this.resume = null;
  }

  readList(name, values, dimension) {
    const rows = values.filter(item => item?.dimension === dimension && typeof item.id === "string" && idPattern.test(item.id));
    if (name === "markers") return rows.filter(item => pointIsValid(item) && typeof item.source === "string"
      && typeof item.label === "string" && typeof item.category === "string")
      .sort((a, b) => a.label.localeCompare(b.label));
    return rows.filter(item => typeof item.name === "string" && Number.isSafeInteger(item.revision) && item.revision > 0
      && this.validGates(item.gates)).sort((a, b) => a.name.localeCompare(b.name));
  }

  validGates(gates) {
    return Array.isArray(gates) && gates.length >= 2 && gates.length <= gatesLimit
      && gates.every(gate => typeof gate?.name === "string" && pointIsValid(gate) && Number.isFinite(gate.headingDegrees));
  }

  resetGuidance() {
    this.guidanceFeed.stop();
    this.state.guidance = null;
    this.scheduleGuidance(0);
  }

  guidanceWanted() {
    return !!this.scope.active && !!this.selectedApproach() && !this.state.approachEditor && this.canUseShip();
  }

  scheduleGuidance(delay = this.scope.reduced ? 1000 : 500) {
    this.guidanceFeed.sync(delay);
  }

  async pollGuidance(request) {
    const { run, worldId } = this.scope;
    const { ship, activeGate } = this.state;
    const approach = this.selectedApproach();
    let guidance = null;
    // A failed or rejected reading clears the readout rather than leaving a stale one.
    request.settle(delay => {
      this.state.guidance = guidance;
      this.renderGuidance();
      this.renderProfile();
      this.invalidated();
      if (delay !== null) this.scheduleGuidance(delay);
    });
    const query = new URLSearchParams({ airshipId: ship, gate: String(activeGate), bowOffsetDegrees: String(this.bowOffset()) });
    const response = await request.fetch(`/api/v1/approaches/${approach.id}/guidance?${query}`);
    if (response.status !== 200) return;
    const data = await request.json(response);
    const responseRun = response.headers.get("X-Observatory-Run");
    guidance = (!responseRun || !run || responseRun === run)
      && (!data?.worldId || !worldId || data.worldId === worldId) && data?.approachId === approach.id
      && data.revision === approach.revision && data.gateIndex === activeGate && data.airshipId === ship ? data : null;
  }

  renderGuidance() {
    const { ui, state } = this;
    const approach = this.selectedApproach();
    ui["approach-guidance"].hidden = !approach || !!state.approachEditor;
    if (!approach) return;
    const active = state.activeGate;
    setOptions(ui["active-gate"], approach.gates.map((gate, index) => [String(index), `${index + 1} · ${gate.name}`]), null, String(active));
    ui["next-gate"].disabled = active >= approach.gates.length - 1;
    const guidance = state.guidance;
    const ready = guidance?.status === "ready";
    const status = ui["guidance-status"];
    const label = ready ? guidance.withinGate ? "Inside gate" : "Live guidance"
      : (guidance && statusLabels[guidance.status]) ?? (!state.ship ? "Select an airship for live guidance"
        : !this.canUseShip() ? "Airship telemetry unavailable" : "Waiting for live guidance");
    if (status.textContent !== label) status.textContent = label;
    status.dataset.state = ready ? "live" : "pending";
    const metrics = ui["guidance-metrics"];
    metrics.hidden = !ready;
    if (!ready) return;
    const rows = [["Centerline", signed(guidance.crossTrack, " b", "right", "left")],
      ["Gate altitude", signed(guidance.altitudeError, " b", "high", "low")],
      ["Nose correction", signed(guidance.headingErrorDegrees, "°", "right", "left")],
      ["Glide path", signed(guidance.verticalPathError, " b", "high", "low")],
      ["Distance to gate", measured(guidance.distanceToGate, " b")], ["Course", measured(guidance.courseDegrees, "°")],
      ["Nose", measured(guidance.noseHeadingDegrees, "°")], ["Ground track", measured(guidance.groundTrackDegrees, "°")],
      ["Speed", measured(guidance.currentSpeed, " b/s")]];
    const signature = JSON.stringify(rows);
    if (metrics.dataset.values === signature) return;
    for (const [index, [name, value]] of rows.entries()) {
      let row = metrics.children[index];
      if (!row) {
        row = document.createElement("div");
        const title = document.createElement("dt");
        title.textContent = name;
        row.append(title, document.createElement("dd"));
        metrics.append(row);
      }
      if (row.lastElementChild.textContent !== value) row.lastElementChild.textContent = value;
    }
    metrics.dataset.values = signature;
  }

  editWaypoint(waypoint) {
    if (!this.isWritable()) return;
    const { state, ui } = this;
    const form = ui["waypoint-form"];
    const position = waypoint ?? this.placementPoint(null) ?? plain;
    state.waypointEditor = { id: waypoint?.id, label: waypoint?.label ?? "", category: waypoint?.category ?? "waypoint",
      x: position.x, y: position.y, z: position.z };
    form.elements.label.value = state.waypointEditor.label;
    const select = form.elements.category;
    if (!Array.from(select.options).some(option => option.value === state.waypointEditor.category)) {
      select.add(new Option(categoryName(state.waypointEditor.category), state.waypointEditor.category));
    }
    select.value = state.waypointEditor.category;
    writeCoordinates(form, "", position);
    this.setFeedback("");
    this.refresh();
    this.invalidated();
    if (waypoint) form.elements.label.focus();
    else this.startPlacement("waypoint");
  }

  waypointValues() {
    const { "waypoint-form": form } = this.ui;
    return { label: form.elements.label.value.trim(), category: form.elements.category.value,
      dimension: this.scope.dimension, ...readCoordinates(form, "") };
  }

  editApproach(approach) {
    if (!this.isWritable()) return;
    const { state, ui } = this;
    const isNew = !approach;
    const center = this.placementPoint(null) ?? plain;
    state.approachEditor = { id: approach?.id, revision: approach?.revision ?? 0, name: approach?.name ?? "",
      gates: approach?.gates.map(gate => ({ ...gate })) ?? [defaultGate(0, center)], gateIndex: 0 };
    ui["approach-form"].elements.name.value = state.approachEditor.name;
    this.setFeedback("");
    this.resetGuidance();
    this.renderGateEditor();
    this.refresh();
    this.invalidated();
    if (isNew) this.startPlacement("gate");
    else ui["approach-form"].elements.name.focus();
  }

  readGateFields() {
    const editor = this.state.approachEditor;
    if (!editor) return;
    const { elements } = this.ui["approach-form"];
    editor.name = elements.name.value.trim();
    const gate = editor.gates[editor.gateIndex];
    if (!gate) return;
    Object.assign(gate, readCoordinates(this.ui["approach-form"], "gate-"), { name: elements.gateName.value.trim() });
    for (const field of ["headingDegrees", "horizontalTolerance", "verticalTolerance", "headingToleranceDegrees", "maxSpeed"]) {
      gate[field] = readNumber(elements[field]);
    }
  }

  renderGateEditor() {
    const { ui, state } = this;
    const editor = state.approachEditor;
    const gate = editor?.gates[editor.gateIndex];
    ui["gate-fields"].hidden = !gate;
    const form = ui["approach-form"];
    if (gate) {
      form.elements.gateName.value = gate.name;
      writeCoordinates(form, "gate-", gate);
      for (const field of ["headingDegrees", "horizontalTolerance", "verticalTolerance", "headingToleranceDegrees", "maxSpeed"]) {
        form.elements[field].value = gate[field] ?? "";
      }
    }
    if (editor) {
      ui["gate-earlier"].disabled = !gate || editor.gateIndex < 1;
      ui["gate-later"].disabled = !gate || editor.gateIndex >= editor.gates.length - 1;
      ui["gate-remove"].disabled = editor.gates.length < 2;
    }
    this.renderGateList();
  }

  renderGateList() {
    const editor = this.state.approachEditor;
    if (!editor) return;
    const list = this.ui["gate-editor-list"];
    while (list.children.length > editor.gates.length) list.lastElementChild.remove();
    for (const [index, gate] of editor.gates.entries()) {
      let row = list.children[index];
      if (!row) {
        row = document.createElement("li");
        const button = rowButton({ name: "", description: "", leading: String(index + 1), selected: false });
        button.addEventListener("click", () => this.editGate(index));
        row.append(button);
        list.append(row);
      }
      const [step, label, position] = row.firstElementChild.children;
      const name = gate.name || "New gate";
      if (label.textContent !== name) label.textContent = label.title = name;
      step.textContent = String(index + 1);
      position.textContent = Number.isFinite(gate.y) ? "Y " + metric.format(gate.y) : "";
      row.firstElementChild.setAttribute("aria-pressed", String(index === editor.gateIndex));
    }
  }

  editGate(index) {
    const editor = this.state.approachEditor;
    if (!editor?.gates[index]) return false;
    this.readGateFields();
    this.stopPlacement();
    editor.gateIndex = index;
    this.renderGateEditor();
    this.renderProfile();
    this.invalidated();
    return true;
  }

  addGate() {
    const editor = this.state.approachEditor;
    if (!editor || editor.gates.length >= gatesLimit) return;
    this.readGateFields();
    const last = editor.gates.at(-1);
    const position = this.placementPoint(null) ?? plain;
    editor.gateIndex = editor.gates.length;
    editor.gates.push(defaultGate(editor.gateIndex, position, last?.headingDegrees ?? 0));
    this.renderGateEditor();
    this.refresh();
    this.invalidated();
    this.startPlacement("gate");
  }

  removeGate() {
    const editor = this.state.approachEditor;
    if (!editor || editor.gates.length < 2) return;
    this.readGateFields();
    this.stopPlacement();
    editor.gates.splice(editor.gateIndex, 1);
    editor.gateIndex = Math.min(editor.gateIndex, editor.gates.length - 1);
    this.renderGateEditor();
    this.refresh();
    this.invalidated();
  }

  moveGate(delta) {
    const editor = this.state.approachEditor;
    if (!editor) return;
    const index = editor.gateIndex + delta;
    if (!editor.gates[index]) return;
    this.readGateFields();
    this.stopPlacement();
    [editor.gates[editor.gateIndex], editor.gates[index]] = [editor.gates[index], editor.gates[editor.gateIndex]];
    editor.gateIndex = index;
    this.renderGateEditor();
    this.renderProfile();
    this.invalidated();
  }

  closeEditor(kind, returnFocus = false) {
    this.stopPlacement();
    this.state[kind + "Editor"] = null;
    this.setFeedback("");
    this.refresh();
    this.scheduleGuidance(0);
    this.invalidated();
    if (returnFocus) this.ui[kind + "-new"].focus();
  }

  startPlacement(type) {
    const { ui, state } = this;
    if (!this.isWritable()) return;
    this.stopPlacement();
    state.placement = type;
    ui[type + "-pick"].setAttribute("aria-pressed", "true");
    ui["navigation-placement"].hidden = false;
    ui["navigation-placement-label"].textContent = type === "gate" ? "Click the map to place this gate" : "Click the map to place this waypoint";
    ui.map.classList.add("placing-navigation");
    ui["map-navigation"].classList.add("placing-navigation");
    ui.map.focus({ preventScroll: true });
  }

  stopPlacement(returnFocus = false) {
    const { ui, state } = this;
    const type = state.placement;
    if (!type) return false;
    state.placement = null;
    ui[type + "-pick"].setAttribute("aria-pressed", "false");
    ui["navigation-placement"].hidden = true;
    ui.map.classList.remove("placing-navigation");
    ui["map-navigation"].classList.remove("placing-navigation");
    if (returnFocus && ui["map-navigation"].open) ui[type + "-pick"].focus();
    return true;
  }

  togglePlacement(type) {
    if (this.state.placement === type) this.stopPlacement();
    else this.startPlacement(type);
  }

  placeAt(click) {
    const type = this.state.placement;
    if (!type) return false;
    const position = this.placementPoint(click);
    if (!pointIsValid(position)) return true;
    if (type === "waypoint") {
      const form = this.ui["waypoint-form"];
      const existing = !!this.state.waypointEditor?.id;
      Object.assign(this.state.waypointEditor, position);
      writeCoordinates(form, "", position);
      this.stopPlacement();
      if (existing) this.ui["waypoint-pick"].focus();
      else form.elements.label.focus();
    } else {
      const editor = this.state.approachEditor;
      Object.assign(editor.gates[editor.gateIndex], position);
      this.renderGateEditor();
      this.renderProfile();
      this.stopPlacement();
      this.ui["approach-form"].elements[editor.name ? "gate-y" : "name"].focus();
    }
    this.invalidated();
    return true;
  }

  confirmDelete(kind, record = this.state[kind + "Editor"]) {
    if (!record?.id || !this.isWritable()) return;
    this.deleteAction = { kind, record };
    this.ui["navigation-delete-title"].textContent = `Delete ${kind} “${record.name ?? record.label}”?`;
    this.ui["navigation-delete-dialog"].returnValue = "cancel";
    this.ui["navigation-delete-dialog"].showModal();
  }

  async deleteSaved(kind, record) {
    const source = record.source || "manual";
    const query = kind === "approach" ? `?expectedRevision=${record.revision}` : source === "manual" ? "" : "?source=" + encodeURIComponent(source);
    const response = await this.submit(`/api/v1/${kind === "approach" ? "approaches" : "markers"}/${record.id}${query}`, "DELETE");
    if (response?.status !== 204) return;
    if (kind === "approach") {
      this.state.approaches = this.state.approaches.filter(route => route.id !== record.id);
      if (this.state.approach === record.id) this.state.approach = "";
      this.lists.approaches.etag = null;
      this.resetGuidance();
    } else {
      const key = markerKey({ id: record.id, source });
      this.state.markers = this.state.markers.filter(marker => markerKey(marker) !== key);
      if (this.state.marker === key) this.state.marker = null;
      this.lists.markers.etag = null;
    }
    this.closeEditor(kind, true);
    this.setFeedback(kind === "approach" ? "Approach deleted" : "Waypoint deleted");
    this.scheduleLists(0);
  }

  async saveWaypoint() {
    const editor = this.state.waypointEditor;
    if (!editor) return;
    const body = this.waypointValues();
    if (!body.label || !pointIsValid(body)) {
      this.setFeedback("Enter a name and valid coordinates", "error");
      return;
    }
    const id = editor.id ?? crypto.randomUUID();
    const response = await this.submit("/api/v1/markers/" + id, "PUT", body);
    if (!response || response.status < 200 || response.status >= 300) return;
    const saved = { ...body, source: "manual", id };
    this.state.markers = this.readList("markers", [...this.state.markers.filter(marker => markerKey(marker) !== markerKey(saved)), saved], body.dimension);
    this.state.marker = markerKey(saved);
    this.lists.markers.etag = null;
    this.closeEditor("waypoint", true);
    this.setFeedback("Waypoint saved", "live");
    this.scheduleLists(0);
  }

  async saveApproach() {
    const editor = this.state.approachEditor;
    if (!editor) return;
    this.readGateFields();
    const badGate = editor.gates.findIndex(gate => !gate.name || !pointIsValid(gate)
      || !Number.isFinite(gate.headingDegrees) || Math.abs(gate.headingDegrees) > 360
      || ![gate.horizontalTolerance, gate.verticalTolerance].every(value => Number.isFinite(value) && value >= .125 && value <= 1024)
      || !Number.isFinite(gate.headingToleranceDegrees) || gate.headingToleranceDegrees < 0 || gate.headingToleranceDegrees > 180
      || gate.maxSpeed != null && (!Number.isFinite(gate.maxSpeed) || gate.maxSpeed < 0 || gate.maxSpeed > 1024));
    if (badGate !== -1) {
      this.editGate(badGate);
      if (this.ui["approach-form"].reportValidity()) this.setFeedback("Check the gate’s name, heading, and tolerances", "error");
      return;
    }
    if (!editor.name || !this.validGates(editor.gates)) {
      this.setFeedback("Enter a name and add at least two gates", "error");
      return;
    }
    const id = editor.id ?? crypto.randomUUID();
    const body = { name: editor.name, dimension: this.scope.dimension, expectedRevision: editor.revision,
      gates: editor.gates.map(({ maxSpeed, ...gate }) => maxSpeed == null ? gate : { ...gate, maxSpeed }) };
    const response = await this.submit("/api/v1/approaches/" + id, "PUT", body);
    if (!response || response.status < 200 || response.status >= 300) return;
    const saved = response.data;
    if (saved?.id !== id || !this.validGates(saved.gates) || !Number.isSafeInteger(saved.revision)) {
      this.setFeedback("Approach saved. Refreshing the list…");
      this.scheduleLists(0);
      return;
    }
    this.state.approaches = this.readList("approaches", [...this.state.approaches.filter(route => route.id !== id), saved], body.dimension);
    this.lists.approaches.etag = null;
    this.closeEditor("approach", true);
    this.chooseApproach(id);
    this.setFeedback("Approach saved", "live");
    this.scheduleLists(0);
  }

  async capture() {
    if (!this.isWritable() || !this.canUseShip()) return;
    const { active, dimension, key, run } = this.scope;
    const { ship } = this.state;
    const query = new URLSearchParams({ airshipId: ship, bowOffsetDegrees: String(this.bowOffset()) });
    const result = await this.execute("/api/v1/approaches/draft?" + query, { token: key, method: "GET", loading: "Reading recent flight…" });
    if (!result || this.scope.run !== run || this.scope.dimension !== dimension || !active || this.state.ship !== ship) return;
    const draft = result.data;
    if (result.status < 200 || result.status >= 300 || draft?.dimension !== dimension || !this.validGates(draft.gates)) {
      const message = result.status === 404 || result.status === 409 || result.status === 422
        ? "Fly a continuous arrival, then try again while the flight is recent" : "Couldn’t draft an approach from this flight";
      this.setFeedback(message, "error");
      return;
    }
    this.editApproach(draft);
    this.setFeedback(draft.inferredHeadings ? "Draft from recent flight. Check the inferred nose headings before saving"
      : "Draft from recent flight. Review the gates, then save the approach");
  }

  async submit(path, method, body) {
    if (!this.isWritable()) return null;
    const result = await this.execute(path, { token: this.scope.manage, method, body, loading: method === "DELETE" ? "Deleting…" : "Saving…" });
    if (!result || result.status >= 200 && result.status < 300) return result;
    const { status } = result;
    const messages = { 401: "Open a new map management link", 403: "Open a new map management link", 404: "This item is no longer available",
      409: "This item changed. Cancel and reopen it to load the latest version", 503: "Waiting for world" };
    this.setFeedback(messages[status] ?? "Couldn’t save these changes. Check the fields and try again", "error");
    return null;
  }

  async execute(path, { token, method, body, loading }) {
    if (this.operation) return null;
    this.listFeed.stop();
    const operation = {};
    this.operation = operation;
    const { run, dimension } = this.scope;
    this.setFeedback(loading);
    this.refresh();
    const signal = AbortSignal.any([this.scopeAbort.signal, AbortSignal.timeout(9000)]);
    try {
      const response = await requestJson(path, token, signal, null, method, body);
      if (this.operation !== operation || this.scope.dimension !== dimension || this.scope.run !== run
          || response.run && run && response.run !== run) return null;
      if (response.status === 401 || response.status === 403) {
        if (method === "GET") this.onReadDenied();
        else this.onWriteDenied();
      }
      return response;
    } catch {
      if (this.operation === operation) this.setFeedback("Connection interrupted. Try again", "error");
      return null;
    } finally {
      if (this.operation === operation) {
        this.operation = null;
        this.refresh();
        this.scheduleLists();
      }
    }
  }

  setFeedback(message, state = "pending") {
    const feedback = this.ui["navigation-feedback"];
    feedback.textContent = message;
    feedback.dataset.state = state;
    feedback.hidden = !message;
  }

  renderProfile() {
    const { state, ui } = this;
    const editor = state.approachEditor;
    const approach = editor ?? this.selectedApproach();
    const gates = approach?.gates ?? [];
    const figure = ui["altitude-profile"];
    figure.hidden = gates.length < 2 || !gates.every(pointIsValid);
    if (figure.hidden) return;
    const active = editor?.gateIndex ?? state.activeGate;
    const ship = !editor && state.guidance?.status === "ready" && pointIsValid(state.guidance.position) ? state.guidance.position : null;
    const ranges = [0];
    for (let index = 1; index < gates.length; index++) {
      ranges.push(ranges[index - 1] + Math.hypot(gates[index].x - gates[index - 1].x, gates[index].z - gates[index - 1].z));
    }
    const total = ranges.at(-1);
    ui["approach-length"].textContent = measured(total, " b");
    const canvas = ui["profile-chart"];
    const context = canvas.getContext("2d");
    if (!context) return;
    const width = canvas.width / 2, height = canvas.height / 2;
    const border = { left: 43, right: 8, top: 13, bottom: 23 };
    const highest = Math.max(...gates.map(gate => gate.y), ship?.y ?? -Infinity);
    const lowest = Math.min(...gates.map(gate => gate.y), ship?.y ?? Infinity);
    const span = Math.max(4, highest - lowest);
    const transformX = distance => border.left + distance / Math.max(total, 1) * (width - border.left - border.right);
    const transformY = y => border.top + ((highest + lowest) / 2 + span / 2 - y) / span * (height - border.top - border.bottom);
    context.setTransform(2, 0, 0, 2, 0, 0);
    context.clearRect(0, 0, width, height);
    context.font = "10px ui-monospace, monospace";
    context.textBaseline = "middle";
    context.lineWidth = 1;
    for (const y of new Set([highest, lowest])) {
      context.beginPath();
      context.moveTo(border.left, transformY(y));
      context.lineTo(width - border.right, transformY(y));
      context.strokeStyle = "#30424c";
      context.stroke();
      context.fillStyle = "#b0c3ce";
      context.fillText("Y " + metric.format(y), 0, transformY(y), border.left - 4);
    }
    context.beginPath();
    for (const [index, gate] of gates.entries()) context.lineTo(transformX(ranges[index]), transformY(gate.y));
    context.strokeStyle = "#6de5c8";
    context.lineWidth = 1.5;
    context.stroke();
    let lastLabelX = -Infinity;
    for (const [index, gate] of gates.entries()) {
      const x = transformX(ranges[index]), y = transformY(gate.y);
      context.fillStyle = index === active ? "#f2bd75" : "#6de5c8";
      context.beginPath();
      context.arc(x, y, index === active ? 4.5 : 3, 0, 2 * Math.PI);
      context.fill();
      if (x - lastLabelX >= 20 || index === active) {
        context.fillText(String(index + 1), x - 2, height - 8);
        lastLabelX = x;
      }
    }
    if (ship) {
      const gate = gates[active];
      const entry = gates[active - 1];
      let distance = ranges[active];
      if (entry && ranges[active] > ranges[active - 1]) {
        const fraction = ((ship.x - entry.x) * (gate.x - entry.x) + (ship.z - entry.z) * (gate.z - entry.z))
          / (ranges[active] - ranges[active - 1]) ** 2;
        distance = ranges[active - 1] + Math.max(0, Math.min(1, fraction)) * (ranges[active] - ranges[active - 1]);
      }
      const x = transformX(distance), y = transformY(ship.y);
      context.strokeStyle = "#eef3f4";
      context.strokeRect(x - 4.5, y - 4.5, 9, 9);
    }
    const summary = gates.map(gate => `${gate.name}, Y ${metric.format(gate.y)}`).join(". ");
    canvas.setAttribute("aria-label", "Approach altitude profile. " + summary + (ship ? `. Airship Y ${metric.format(ship.y)}` : ""));
  }

  draw(context, project, view) {
    this.hitPoints.length = 0;
    context.save();
    if (this.ui["map-waypoints"].checked) this.drawWaypoints(context, project, view);
    if (this.ui["map-approaches"].checked) this.drawApproach(context, project, view);
    context.restore();
  }

  drawWaypoints(context, project, view) {
    const editor = this.state.waypointEditor;
    const entries = this.shownMarkers().map(marker => ({ marker, id: markerKey(marker) }));
    if (editor && pointIsValid(editor)) entries.push({ marker: { ...editor, label: editor.label || "New waypoint" }, id: null });
    const labels = new Set();
    for (const { marker, id } of entries) {
      if (!pointIsValid(marker) || editor?.id && id === "manual/" + editor.id) continue;
      const point = project(marker);
      if (!visible(point, view)) continue;
      const selected = !id || this.state.marker === id || this.hovered?.id === id;
      const cell = Math.floor(point.x / 126) + "/" + Math.floor(point.y / 23);
      const color = categoryColor(marker.category);
      context.beginPath();
      context.moveTo(point.x, point.y + 3);
      context.bezierCurveTo(point.x - 1, point.y, point.x - 7, point.y - 1, point.x - 7, point.y - 7);
      context.arc(point.x, point.y - 7, 7, Math.PI, 2 * Math.PI);
      context.bezierCurveTo(point.x + 7, point.y - 1, point.x + 1, point.y, point.x, point.y + 3);
      context.closePath();
      context.strokeStyle = "#10191f";
      context.lineWidth = selected ? 3 : 1.5;
      context.fillStyle = color;
      context.stroke();
      context.fill();
      context.beginPath();
      context.arc(point.x, point.y - 7, 2.15, 0, 2 * Math.PI);
      context.fillStyle = "#17252b";
      context.fill();
      if (selected || !labels.has(cell)) {
        labels.add(cell);
        mapLabel(context, view.width, point.x + 7, point.y - 7, marker.label, color);
      }
      if (id) this.hitPoints.push({ type: "waypoint", id, x: point.x, y: point.y - 5 });
    }
  }

  drawApproach(context, project, view) {
    const editor = this.state.approachEditor;
    const approach = editor ?? this.selectedApproach();
    if (!approach) return;
    const active = editor?.gateIndex ?? this.state.activeGate;
    const points = approach.gates.map(gate => pointIsValid(gate) ? project(gate) : null);
    context.lineCap = context.lineJoin = "round";
    context.beginPath();
    for (const [index, point] of points.entries()) {
      if (!point) continue;
      if (points[index - 1]) context.lineTo(point.x, point.y);
      else context.moveTo(point.x, point.y);
    }
    strokePath(context, "#80e6cc", 1.8);
    const guidance = this.state.guidance;
    if (!editor && guidance?.status === "ready" && pointIsValid(guidance.position) && points[active]) {
      const ship = project(guidance.position);
      context.beginPath();
      context.moveTo(ship.x, ship.y);
      context.lineTo(points[active].x, points[active].y);
      context.setLineDash([4, 5]);
      strokePath(context, "#f2bd75", 1.25);
      context.setLineDash([]);
    }
    for (const [index, point] of points.entries()) {
      if (!point || !visible(point, view)) continue;
      const gate = approach.gates[index];
      const focused = index === active;
      const id = String(index);
      this.hitPoints.push({ type: editor ? "draft-gate" : "gate", id, x: point.x, y: point.y });
      const color = focused ? "#f2bd75" : "#80e6cc";
      if (Number.isFinite(gate.headingDegrees)) {
        const heading = gate.headingDegrees * angle;
        const nose = project({ x: gate.x + Math.sin(heading), y: gate.y, z: gate.z - Math.cos(heading) });
        const dx = nose.x - point.x, dy = nose.y - point.y, length = Math.hypot(dx, dy);
        if (length > 0) {
          context.beginPath();
          context.moveTo(point.x, point.y);
          context.lineTo(point.x + dx / length * 16, point.y + dy / length * 16);
          strokePath(context, color, 1.5);
        }
      }
      context.beginPath();
      context.arc(point.x, point.y, focused ? 5.5 : 4, 0, 2 * Math.PI);
      context.fillStyle = focused ? color : "#14252a";
      strokePath(context, color, 1.5);
      context.fill();
      if (focused || points.length <= 12 || this.hovered?.id === id && this.hovered.type.endsWith("gate")) {
        mapLabel(context, view.width, point.x, point.y, `${index + 1} · ${gate.name || "New gate"}`, color);
      }
    }
  }

  hit(point) {
    let closest = null, radius = 11 ** 2;
    for (const candidate of this.hitPoints) {
      const distance = (candidate.x - point.x) ** 2 + (candidate.y - point.y) ** 2;
      if (distance <= radius) {
        closest = candidate;
        radius = distance;
      }
    }
    return closest;
  }

  hover(hit) {
    const previous = this.hovered;
    if (previous?.id === hit?.id && previous?.type === hit?.type) return;
    this.hovered = hit;
    this.invalidated();
  }

  select(hit) {
    if (!hit) return false;
    if (hit.type === "waypoint") return this.trackWaypoint(hit.id);
    if (hit.type === "gate") return this.chooseGate(Number(hit.id), true);
    if (hit.type === "draft-gate") return this.editGate(Number(hit.id));
    return false;
  }
}

function visible(point, { width, height }) {
  return point.x >= -18 && point.x <= width + 18 && point.y >= -18 && point.y <= height + 18;
}

function strokePath(context, color, width) {
  context.strokeStyle = "#10191f";
  context.lineWidth = width + 2.5;
  context.stroke();
  context.strokeStyle = color;
  context.lineWidth = width;
  context.stroke();
}

function mapLabel(context, screenWidth, x, y, label, color) {
  context.font = "600 11px system-ui";
  const width = Math.min(160, context.measureText(label).width + 13);
  const left = x + width + 12 <= screenWidth ? x + 11 : x - width - 11;
  context.beginPath();
  context.roundRect(left, y - 9, width, 18, 4);
  context.fillStyle = "rgba(14, 24, 29, .94)";
  context.fill();
  context.fillStyle = color;
  context.textBaseline = "middle";
  context.fillText(label, left + 6, y, width - 12);
}
