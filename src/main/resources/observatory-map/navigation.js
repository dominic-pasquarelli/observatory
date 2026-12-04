/**
 * Shared waypoints, airship approaches, landing zones and obstructions (docs/NAVIGATION.md): the
 * Navigation drawer, editing with a management link, live approach guidance and predicted
 * conflicts, and their drawing and hit testing on the map.
 *
 * The lists, the guidance readout and the hazard check are feeds on the map's session (feed.js):
 * they share its key and listener run, pause while the page is hidden, and stop when access is
 * lost. Edits are single requests with the management key. Leg geometry is navigation-geometry.js,
 * leg editing approach-legs.js, the Zones and Obstructions tabs navigation-areas.js, the Airfields
 * tab with its SIDs and STARs airfields-panel.js, and the drawing navigation-draw.js and
 * procedure-draw.js.
 */
import { createFeed } from "./feed.js";
import { LegFields, legDraft, resolveLeg, snapGateToZone, straightDraft } from "./approach-legs.js";
import { AirfieldsPanel, openChart } from "./airfields-panel.js";
import { AreaPanel, obstructionSpec, readObstructions, readZones, zoneSpec } from "./navigation-areas.js";
import { describeUsers, feedingStars, fixIndex, fixUsers, readAirfields, readFixes, readProcedures } from "./procedures.js";
import {
  drawConflicts, drawObstructions, drawRouteLegs, drawTunnel, drawZones, mapLabel, strokePath, visible
} from "./navigation-draw.js";
import { distanceAlongRoute, legStarts, projectOntoLeg, tolerantLegs, tunnelFrames } from "./navigation-geometry.js";
import { conflictReading, formatSeconds } from "./flight-instruments.js";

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
const tabs = ["waypoints", "airfields", "approaches", "zones", "obstructions"];
const gateFields = ["name", "x", "y", "z", "headingDegrees", "horizontalTolerance", "verticalTolerance", "headingToleranceDegrees"];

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
    // Successful writes return JSON; rejections carry a plain-text reason (docs/NAVIGATION.md#http-api).
    const text = await response.text().catch(() => "");
    try { result.data = JSON.parse(text); } catch { result.text = text.length <= 240 ? text.trim() : ""; }
  }
  return result;
}

/**
 * The API form of a gate: its documented fields, its fix when it follows one, the speed cap when
 * set, and an arc leg after gate 1. A fix gate sends its resolved X and Z; the server uses the fix's.
 */
export function gateBody(gate, index) {
  const body = Object.fromEntries(gateFields.map(field => [field, gate[field]]));
  if (gate.fixId) body.fixId = gate.fixId;
  if (gate.maxSpeed != null) body.maxSpeed = gate.maxSpeed;
  if (index > 0 && gate.leg?.type === "arc") {
    const { turn, centerX, centerZ } = gate.leg;
    body.leg = { type: "arc", turn, centerX, centerZ };
  }
  return body;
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
    const ids = ["map", "map-navigation", "map-waypoints", "map-approaches", "map-procedures", "map-zones", "map-obstructions",
      "waypoints-tab", "airfields-tab", "approaches-tab", "zones-tab", "obstructions-tab", "waypoints-panel", "airfields-panel",
      "approaches-panel", "zones-panel", "obstructions-panel", "approach-zone", "approach-airfield",
      "approach-description", "gate-fix", "gate-fix-note", "waypoint-usage", "waypoint-form-usage",
      "gate-leg", "gate-leg-summary", "gate-leg-snap", "gate-leg-first",
      "conflict-warning", "conflict-alert", "waypoint-new", "waypoint-edit", "waypoint-remove-external", "waypoint-form", "waypoint-cancel",
      "waypoint-delete", "waypoint-pick", "waypoint-detail", "waypoint-title", "waypoint-description", "waypoints-list",
      "waypoints-empty", "waypoint-category-filter", "waypoint-coordinates", "approach-select", "approach-new", "approaches-empty",
      "approach-ship", "bow-offset", "approach-draft", "approach-tools", "approach-detail", "approach-title", "approach-edit",
      "approach-focus", "approach-chart", "approach-form", "approach-cancel", "approach-delete", "gate-add", "gate-remove", "gate-earlier",
      "gate-later", "gate-pick", "gate-fields", "gate-coordinates", "gate-editor-list", "approach-guidance", "active-gate",
      "next-gate", "guidance-status", "guidance-metrics", "altitude-profile", "approach-length", "profile-chart",
      "navigation-placement", "navigation-placement-label", "navigation-placement-cancel", "navigation-feedback",
      "navigation-delete-dialog", "navigation-delete-title"];
    this.ui = Object.fromEntries(ids.map(id => [id, document.getElementById(id)]));
    this.scope = {};
    this.state = { tab: "waypoints", markers: [], approaches: [], zones: [], obstructions: [], airfields: [], procedures: [],
      fixes: [], marker: null, approach: "", ship: "", activeGate: 0, filter: "", placement: null, waypointEditor: null,
      approachEditor: null, guidance: null, hazards: null };
    // Airfields, procedures and fixes are newer routes: a server without them is asked once per listener run.
    this.lists = { markers: { path: "/api/v1/markers" }, approaches: { path: "/api/v1/approaches" },
      zones: { path: "/api/v1/zones" }, obstructions: { path: "/api/v1/obstructions" },
      airfields: { path: "/api/v1/airfields", optional: true }, procedures: { path: "/api/v1/procedures", optional: true },
      fixes: { path: "/api/v1/fixes", optional: true } };
    this.placement = null;
    this.placedAt = -Infinity;
    // The item selected for editing on the map (map-editor.js): `{kind: "waypoint", id}` with a
    // marker key, `{kind: "gate", approachId, index}`, or `{kind: "zone"|"obstruction", id}`.
    this.selection = null;
    // While the map editor shows an edit that isn't saved yet, the lists don't refresh under it.
    this.editHold = false;
    this.announcing = true;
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
    this.hazardFeed = createFeed(session, {
      name: "hazards", cycle: request => this.pollHazards(request), timeout: 3500, priority: "high", checkRun: true,
      backoff: 4, interval: () => this.scope.reduced ? 1000 : 500, wanted: () => this.hazardsWanted()
    });
    this.legFields = new LegFields(this.ui["approach-form"], { fieldset: this.ui["gate-leg"], summary: this.ui["gate-leg-summary"],
      snap: this.ui["gate-leg-snap"], first: this.ui["gate-leg-first"] });
    this.areas = { zone: new AreaPanel(zoneSpec, this, "zone"), obstruction: new AreaPanel(obstructionSpec, this, "obstruction") };
    this.airfields = new AirfieldsPanel(this);
    this.bind();
    this.refresh();
  }

  bind() {
    const { ui, state } = this;
    const click = (id, action) => ui[id].addEventListener("click", action);
    coordinateInputs(ui["waypoint-coordinates"], "");
    coordinateInputs(ui["gate-coordinates"], "gate-");
    for (const name of tabs) {
      click(name + "-tab", () => this.setTab(name));
      ui[name + "-tab"].addEventListener("keydown", event => {
        if (!["ArrowLeft", "ArrowRight", "Home", "End"].includes(event.key)) return;
        event.preventDefault();
        const index = tabs.indexOf(state.tab);
        const next = event.key === "Home" ? tabs[0] : event.key === "End" ? tabs.at(-1)
          : tabs[(index + (event.key === "ArrowRight" ? 1 : tabs.length - 1)) % tabs.length];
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
    for (const id of ["map-waypoints", "map-approaches", "map-procedures", "map-zones", "map-obstructions"]) {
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
    // The chart viewer (chart-viewer.js) listens for this on the document.
    click("approach-chart", () => {
      const selected = this.selectedApproach();
      if (selected) openChart("approach", selected.id, ui["approach-chart"]);
    });
    click("approach-delete", () => this.confirmDelete("approach"));
    click("approach-cancel", () => this.closeEditor("approach", true));
    for (const [id, action] of [["gate-add", () => this.addGate()], ["gate-remove", () => this.removeGate()],
      ["gate-earlier", () => this.moveGate(-1)], ["gate-later", () => this.moveGate(1)],
      ["gate-pick", () => this.togglePlacement("gate")], ["gate-leg-snap", () => this.snapGate()]]) click(id, action);
    ui["approach-form"].addEventListener("input", event => {
      this.readGateFields();
      // Choosing a concentric arc moves the gate onto the zone's circle through the previous gate.
      if (event.target.name === "legCentre" && event.target.value === "zone") this.snapGate(false);
      this.renderGateList();
      this.renderLegSummary();
      this.renderProfile();
      this.invalidated();
    });
    ui["approach-zone"].addEventListener("change", event => {
      if (state.approachEditor) state.approachEditor.landingZoneId = event.target.value || null;
      this.readGateFields();
      this.renderLegSummary();
      this.renderGateList();
      this.invalidated();
    });
    ui["approach-airfield"].addEventListener("change", event => {
      if (state.approachEditor) state.approachEditor.airfieldId = event.target.value || null;
      this.renderApproaches();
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
    // A tap that places a point must not also click the drawer that reappears under the finger.
    ui.map.addEventListener("touchend", event => {
      if (performance.now() - this.placedAt < 400) event.preventDefault();
    }, { passive: false });
    ui["navigation-delete-dialog"].addEventListener("close", event => {
      const action = this.deleteAction;
      this.deleteAction = null;
      if (action && event.target.returnValue === "delete") {
        if (this.areas[action.kind]) this.areas[action.kind].remove(action.record);
        else if (["airfield", "sid", "star"].includes(action.kind)) this.airfields.remove(action);
        else this.deleteSaved(action.kind, action.record);
      }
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
      this.resetHazards();
    }
    if (newScope) {
      const { state } = this;
      const previousApproach = this.selectedApproach();
      this.resume = differentRun && !newDimension && former.key === next.key && former.worldId
        ? { worldId: former.worldId, marker: state.marker, approach: previousApproach?.id,
          revision: previousApproach?.revision, ship: state.ship, gate: state.activeGate } : null;
      Object.assign(state, { markers: [], approaches: [], zones: [], obstructions: [], airfields: [], procedures: [], fixes: [],
        marker: null, approach: "", ship: "", activeGate: 0, filter: "", waypointEditor: null, approachEditor: null, guidance: null,
        hazards: null });
      for (const panel of Object.values(this.areas)) panel.reset();
      this.airfields.reset();
      for (const list of Object.values(this.lists)) Object.assign(list, { etag: null, status: null });
      this.hitPoints = [];
      this.selection = null;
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
        this.resetHazards();
      }
    }
    if (newScope || newDimension || former.active !== next.active || former.manage !== next.manage
        || former.selectedShip !== next.selectedShip || former.ships?.map(ship => ship.id + "\0" + ship.label).join("\n")
          !== next.ships.map(ship => ship.id + "\0" + ship.label).join("\n")) this.refresh();
    this.scheduleLists(newScope || !former.active ? 0 : undefined);
    this.scheduleGuidance(0);
    this.scheduleHazards(0);
  }

  setTab(tab) {
    if (this.state.tab === tab) return;
    this.state.tab = tab;
    this.stopPlacement();
    this.setFeedback("");
    for (const id of tabs) {
      const selected = id === tab;
      this.ui[id + "-tab"].setAttribute("aria-selected", String(selected));
      this.ui[id + "-tab"].tabIndex = selected ? 0 : -1;
      this.ui[id + "-panel"].hidden = !selected;
    }
    this.refresh();
  }

  /** Opens the drawer on `tab`. */
  showTab(tab) {
    this.ui["map-navigation"].open = true;
    this.setTab(tab);
  }

  /** Opens the Approaches tab with approach `id` selected. */
  showApproach(id) {
    if (!this.state.approaches.some(approach => approach.id === id) || this.state.approachEditor) return false;
    this.showTab("approaches");
    this.chooseApproach(id);
    return true;
  }

  isWritable() { return !!(this.scope.active && this.scope.manage && !this.operation); }
  hasOpenEdit() {
    return Boolean(this.state.waypointEditor || this.state.approachEditor || this.operation || this.deleteAction
      || Object.values(this.areas).some(panel => panel.editor) || this.airfields.editing());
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
    this.selection = { kind: "waypoint", id };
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
    if (this.selection?.kind === "gate") this.selection = null;
    this.resetGuidance();
    this.refresh();
    this.invalidated();
  }

  chooseGate(index, open = false) {
    const approach = this.selectedApproach();
    if (!approach?.gates[index]) return false;
    this.state.activeGate = index;
    this.selection = { kind: "gate", approachId: approach.id, index };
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
    this.renderConflicts();
    this.renderProfile();
    for (const panel of Object.values(this.areas)) panel.render();
    this.airfields.render();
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
    // A waypoint that SIDs, STARs or approaches use as a fix says so, and why it can't be deleted.
    const users = selected?.source === "manual" ? this.fixUsersOf(selected.id) : [];
    const usage = users.length ? "Fix for " + describeUsers(users) : "";
    if (ui["waypoint-usage"].textContent !== usage) ui["waypoint-usage"].textContent = usage;
    ui["waypoint-usage"].hidden = !usage;
    const editing = editor?.id ? this.fixUsersOf(editor.id) : [];
    const note = editing.length ? `Fix for ${describeUsers(editing)}. Moving it moves these routes. `
      + "It can't be deleted while they use it." : "";
    if (ui["waypoint-form-usage"].textContent !== note) ui["waypoint-form-usage"].textContent = note;
    ui["waypoint-form-usage"].hidden = !note;
  }

  /** The SIDs, STARs and approaches that use saved waypoint `id` as a fix. */
  fixUsersOf(id) {
    const { state } = this;
    return fixUsers(id, { fixes: this.lists.fixes.status === 200 ? state.fixes : null, procedures: state.procedures,
      approaches: state.approaches });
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
    const description = selected ? this.describeApproach(selected) : "";
    if (ui["approach-description"].textContent !== description) ui["approach-description"].textContent = description;
    ui["approach-description"].hidden = !description;
    ui["approach-form"].hidden = !editor;
    ui["approach-delete"].hidden = !deployedDraft(editor);
    ui["approach-form"].querySelector('button[type="submit"]').disabled = !writable || (editor?.gates.length ?? 0) < 2;
    ui["gate-add"].disabled = !writable || (editor?.gates.length ?? 0) >= gatesLimit;
    if (editor) {
      const airfields = state.airfields.map(airfield => [airfield.id, airfield.ident ? `${airfield.ident} · ${airfield.name}` : airfield.name]);
      const field = editor.airfieldId ?? "";
      if (field && !airfields.some(([id]) => id === field)) airfields.push([field, "Unavailable airfield"]);
      setOptions(ui["approach-airfield"], airfields, "No airfield", field);
      ui["approach-airfield"].disabled = !airfields.length;
      // With an airfield, the landing zone is one of its zones.
      const airfield = this.approachAirfield(editor);
      const zones = state.zones.filter(zone => !airfield || airfield.landingZoneIds.includes(zone.id)).map(zone => [zone.id, zone.name]);
      const chosen = editor.landingZoneId ?? "";
      if (chosen && !zones.some(([id]) => id === chosen)) {
        const zone = state.zones.find(candidate => candidate.id === chosen);
        zones.push([chosen, zone ? zone.name + " (not at this airfield)" : "Unavailable zone"]);
      }
      setOptions(ui["approach-zone"], zones, "No landing zone", chosen);
    }
  }

  /** The airfield an approach or the approach editor names, if it is in the list. */
  approachAirfield(approach) {
    const id = approach?.airfieldId;
    return id ? this.state.airfields.find(airfield => airfield.id === id) ?? null : null;
  }

  /** The selected approach's airfield and the STARs that feed it. */
  describeApproach(approach) {
    const airfield = this.approachAirfield(approach);
    const parts = [];
    if (airfield) parts.push(airfield.ident ? `${airfield.ident} · ${airfield.name}` : airfield.name);
    else if (approach.airfieldId) parts.push("Unavailable airfield");
    const stars = feedingStars(approach, this.state.procedures).map(star => star.name);
    if (stars.length) parts.push("Fed by " + stars.join(", "));
    return parts.join(" · ");
  }

  /** The landing zone the approach editor or the selected approach names, if it is in the list. */
  approachZone(approach = this.state.approachEditor ?? this.selectedApproach()) {
    const id = approach?.landingZoneId;
    return id ? this.state.zones.find(zone => zone.id === id) ?? null : null;
  }

  /** Names of saved approaches that end at landing zone `id`. */
  approachesUsing(id) {
    return this.state.approaches.filter(approach => approach.landingZoneId === id).map(approach => approach.name);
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
    return !this.operation && !this.editHold && !!this.scope.active && !!this.scope.dimension
      && (this.ui["map-navigation"].open || this.ui["map-waypoints"].checked || !!this.state.approach
        || this.ui["map-procedures"].checked || this.ui["map-zones"].checked || this.ui["map-obstructions"].checked
        || !!this.state.ship);
  }

  scheduleLists(delay = this.listInterval()) {
    this.listFeed.sync(delay);
    if (delay === 0 && this.listFeed.scheduled) this.listFeed.expedite(0);
  }

  async pollLists(request) {
    const { dimension } = this.scope;
    const query = "?" + new URLSearchParams({ dimension });
    // A list from another listener run or a failed request leaves that list as it was.
    const wanted = Object.entries(this.lists).filter(([, feed]) => !(feed.optional && feed.status === 404));
    const results = await Promise.allSettled(wanted.map(async ([name, feed]) => {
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
    if (changed) {
      // Open editors follow fixes, zones and airfields that changed underneath them.
      this.followFixes();
      this.airfields.listsChanged();
    }
    this.refresh();
    // The hazard check starts or stops as the dimension gains or loses obstructions.
    this.scheduleHazards(0);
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

  /** Validated saved zones or obstructions, for the area panels. */
  readArea(name, values, dimension) {
    return name === "zones" ? readZones(values, dimension) : readObstructions(values, dimension);
  }

  readList(name, values, dimension) {
    if (name === "zones" || name === "obstructions") return this.readArea(name, values, dimension);
    if (name === "airfields") return readAirfields(values, dimension);
    if (name === "procedures") return readProcedures(values, dimension);
    if (name === "fixes") return readFixes(values);
    const rows = values.filter(item => item?.dimension === dimension && typeof item.id === "string" && idPattern.test(item.id));
    if (name === "markers") return rows.filter(item => pointIsValid(item) && typeof item.source === "string"
      && typeof item.label === "string" && typeof item.category === "string")
      .sort((a, b) => a.label.localeCompare(b.label));
    return rows.filter(item => typeof item.name === "string" && Number.isSafeInteger(item.revision) && item.revision > 0
      && this.validGates(item.gates) && (item.landingZoneId == null || typeof item.landingZoneId === "string")
      && (item.airfieldId == null || typeof item.airfieldId === "string"))
      .sort((a, b) => a.name.localeCompare(b.name));
  }

  validGates(gates) {
    return Array.isArray(gates) && gates.length >= 2 && gates.length <= gatesLimit
      && gates.every(gate => typeof gate?.name === "string" && pointIsValid(gate) && Number.isFinite(gate.headingDegrees)
        && (gate.fixId == null || typeof gate.fixId === "string"));
  }

  /** The fix a gate follows, from the fix list or the dimension's saved waypoints. */
  gateFix(gate) {
    if (!gate?.fixId) return null;
    const fix = fixIndex(this.state.fixes).get(gate.fixId);
    if (fix) return fix;
    const marker = this.state.markers.find(candidate => candidate.source === "manual" && candidate.id === gate.fixId);
    return marker ? { id: marker.id, name: marker.label, x: marker.x, y: marker.y, z: marker.z } : null;
  }

  /** Fixes a gate can follow: the fix list, or saved waypoints while it is unavailable. */
  fixChoices() {
    if (this.lists.fixes.status === 200) return this.state.fixes;
    return this.state.markers.filter(marker => marker.source === "manual" && marker.expiresAt == null)
      .map(marker => ({ id: marker.id, name: marker.label, x: marker.x, y: marker.y, z: marker.z }));
  }

  /** Moves the edited approach's fix gates to their fixes' X and Z, as the server resolves them. */
  followFixes() {
    const editor = this.state.approachEditor;
    if (!editor) return;
    for (const [index, gate] of editor.gates.entries()) {
      const fix = this.gateFix(gate);
      if (!fix || gate.x === fix.x && gate.z === fix.z) continue;
      Object.assign(gate, { x: fix.x, z: fix.z });
      // Only X and Z follow the fix, so a Y being typed is left alone.
      if (index === editor.gateIndex) {
        for (const axis of ["x", "z"]) this.ui["approach-form"].elements.namedItem("gate-" + axis).value = fix[axis];
      }
    }
    this.resolveLegs();
    this.renderLegSummary();
    this.renderGateList();
  }

  resetGuidance() {
    this.guidanceFeed.stop();
    this.state.guidance = null;
    this.scheduleGuidance(0);
  }

  guidanceWanted() {
    return !!this.scope.active && !!this.selectedApproach() && !this.state.approachEditor && this.canUseShip();
  }

  resetHazards() {
    this.hazardFeed.stop();
    this.state.hazards = null;
    this.scheduleHazards(0);
  }

  /**
   * Without live guidance, conflicts come from the hazards route: while an airship is chosen and
   * the dimension has obstructions to check against.
   */
  hazardsWanted() {
    return !!this.scope.active && !this.guidanceWanted() && this.canUseShip() && this.lists.obstructions.status === 200
      && this.state.obstructions.length > 0;
  }

  scheduleHazards(delay = this.scope.reduced ? 1000 : 500) {
    this.hazardFeed.sync(delay);
    if (!this.hazardsWanted() && this.state.hazards) {
      this.state.hazards = null;
      this.renderConflicts();
      this.invalidated();
    }
  }

  async pollHazards(request) {
    const { run, dimension } = this.scope;
    const { ship } = this.state;
    let hazards = null;
    // As with guidance, a failed reading clears the warning rather than leaving a stale one.
    request.settle(delay => {
      const changed = readingSignature(this.state.hazards) !== readingSignature(hazards);
      this.state.hazards = hazards;
      // An unchanged reading of a parked craft leaves the map idle.
      if (changed) {
        this.renderConflicts();
        this.invalidated();
      }
      if (delay !== null) this.scheduleHazards(delay);
    });
    const response = await request.fetch(`/api/v1/airships/${ship}/hazards`);
    if (response.status !== 200) return;
    const data = await request.json(response);
    const responseRun = response.headers.get("X-Observatory-Run");
    hazards = (!responseRun || !run || responseRun === run) && data?.airshipId === ship && data.dimension === dimension
      ? data : null;
  }

  /**
   * The predicted conflicts for the chosen airship: from ready guidance when an approach is
   * selected, otherwise from the hazards check. Null when there is no current prediction.
   */
  conflicts() {
    const source = this.guidanceWanted() ? this.state.guidance : this.hazardsWanted() ? this.state.hazards : null;
    if (source?.status !== "ready" || !Array.isArray(source.conflicts)) return null;
    const list = source.conflicts.filter(conflict => typeof conflict?.name === "string" && Number.isFinite(conflict.secondsToEntry));
    return { list, truncated: source.conflictsTruncated === true, lookaheadSeconds: source.lookaheadSeconds,
      airshipId: this.state.ship };
  }

  /**
   * Whether the drawer announces conflicts to screen readers. The flight instruments take over
   * while they are shown, so a conflict is announced once.
   */
  announceConflicts(enabled) {
    if (this.announcing === enabled) return;
    this.announcing = enabled;
    this.renderConflicts();
  }

  renderConflicts() {
    const warning = this.ui["conflict-warning"];
    const conflicts = this.conflicts();
    const reading = conflictReading(conflicts);
    const show = !!conflicts?.list.length;
    warning.hidden = !show;
    if (show) {
      const lines = conflicts.list.slice(0, 4).map(conflict => conflict.inside ? `Inside ${conflict.name}`
        : `${conflict.name} in ${formatSeconds(conflict.secondsToEntry)}`);
      if (conflicts.list.length > 4 || conflicts.truncated) lines.push("More conflicts predicted");
      const text = lines.join("\n");
      if (warning.dataset.text !== text) {
        warning.dataset.text = text;
        const title = document.createElement("strong");
        title.textContent = conflicts.list[0].inside ? "Inside an obstruction buffer" : "Obstruction ahead";
        const list = document.createElement("ul");
        for (const line of lines) {
          const item = document.createElement("li");
          item.textContent = line;
          list.append(item);
        }
        warning.replaceChildren(title, list);
      }
      warning.dataset.state = reading.state;
    }
    // Announce only a change in which obstructions conflict, not every countdown step.
    const alert = show && this.announcing ? (conflicts.list[0].inside ? "Inside the buffer of " : "Predicted conflict with ")
      + [...new Set(conflicts.list.map(conflict => conflict.name))].join(", ") : "";
    if (this.ui["conflict-alert"].textContent !== alert) this.ui["conflict-alert"].textContent = alert;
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
      const changed = readingSignature(this.state.guidance) !== readingSignature(guidance);
      this.state.guidance = guidance;
      if (changed) {
        this.renderGuidance();
        this.renderConflicts();
        this.renderProfile();
        this.invalidated();
      }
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
    const metricsRows = guidanceRows(guidance, this.approachZone(approach));
    const signature = JSON.stringify(metricsRows);
    if (metrics.dataset.values === signature) return;
    while (metrics.children.length > metricsRows.length) metrics.lastElementChild.remove();
    for (const [index, [name, value, state]] of metricsRows.entries()) {
      let row = metrics.children[index];
      if (!row) {
        row = document.createElement("div");
        row.append(document.createElement("dt"), document.createElement("dd"));
        metrics.append(row);
      }
      if (row.firstElementChild.textContent !== name) row.firstElementChild.textContent = name;
      if (row.lastElementChild.textContent !== value) row.lastElementChild.textContent = value;
      if (state) row.dataset.state = state;
      else delete row.dataset.state;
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
    // A gate that follows a fix starts at the fix's latest X and Z.
    const gates = approach?.gates.map(gate => {
      const fix = this.gateFix(gate);
      return fix ? { ...gate, x: fix.x, z: fix.z } : { ...gate };
    }) ?? [defaultGate(0, center)];
    state.approachEditor = { id: approach?.id, revision: approach?.revision ?? 0, name: approach?.name ?? "",
      landingZoneId: approach?.landingZoneId ?? null, airfieldId: approach?.airfieldId ?? null, gates, gateIndex: 0 };
    const zone = this.approachZone(state.approachEditor);
    for (const [index, gate] of gates.entries()) gate.legDraft = legDraft(gate, gates[index - 1], zone);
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
    // A gate that follows a fix takes the fix's X and Z and keeps its own Y.
    gate.fixId = elements.gateFix.value || undefined;
    const fix = this.gateFix(gate);
    if (fix) Object.assign(gate, { x: fix.x, z: fix.z });
    this.renderGateFix(gate);
    if (editor.gateIndex > 0) gate.legDraft = this.legFields.read(gate.legDraft);
    this.resolveLegs();
  }

  /** The edited gate's fix choice, with its X and Z locked to the fix while it follows one. */
  renderGateFix(gate) {
    const { ui } = this;
    const form = ui["approach-form"];
    const entries = this.fixChoices().map(fix => [fix.id, fix.name]);
    if (gate.fixId && !entries.some(([id]) => id === gate.fixId)) entries.push([gate.fixId, "Unavailable fix"]);
    setOptions(ui["gate-fix"], entries, "No fix", gate.fixId ?? "");
    ui["gate-fix"].disabled = !entries.length;
    const linked = !!gate.fixId;
    for (const axis of ["x", "z"]) {
      const input = form.elements.namedItem("gate-" + axis);
      input.disabled = linked;
      if (linked && Number.isFinite(gate[axis]) && input.valueAsNumber !== gate[axis]) input.value = gate[axis];
    }
    ui["gate-fix-note"].hidden = !linked;
    ui["gate-pick"].disabled = linked;
    ui["gate-pick"].title = linked ? "This gate follows its fix. Change the fix or its waypoint to move it" : "";
  }

  /**
   * Rebuilds every gate's incoming leg from its draft, so moving a gate or changing the landing
   * zone keeps radius and concentric arcs attached. Each gate keeps the reason its arc can't be
   * built in `legError`.
   */
  resolveLegs() {
    const editor = this.state.approachEditor;
    if (!editor) return;
    const zone = this.approachZone(editor);
    for (const [index, gate] of editor.gates.entries()) {
      if (index === 0) {
        gate.leg = undefined;
        gate.legError = null;
        gate.legGeometry = null;
        continue;
      }
      const result = pointIsValid(gate) && pointIsValid(editor.gates[index - 1])
        ? resolveLeg(gate.legDraft, editor.gates[index - 1], gate, zone, index)
        : { leg: null, geometry: null, error: null };
      gate.leg = result.leg ?? (gate.legDraft?.shape && gate.legDraft.shape !== "straight"
        ? { type: "arc", turn: gate.legDraft.shape, centerX: NaN, centerZ: NaN } : undefined);
      gate.legError = result.error;
      gate.legGeometry = result.geometry;
    }
  }

  renderLegSummary() {
    const editor = this.state.approachEditor;
    const gate = editor?.gates[editor.gateIndex];
    if (gate && editor.gateIndex > 0) this.legFields.showResult({ geometry: gate.legGeometry, error: gate.legError });
  }

  /** Moves the edited gate onto the landing zone's circle through the previous gate. */
  snapGate(announce = true) {
    const editor = this.state.approachEditor;
    const gate = editor?.gates[editor.gateIndex];
    if (!gate || editor.gateIndex < 1) return;
    // A fix is shared, so a gate that follows one is never moved to fit an arc.
    if (gate.fixId) {
      if (announce) this.setFeedback("This gate follows its fix. Move the fix's waypoint instead", "error");
      return;
    }
    const snapped = snapGateToZone(this.approachZone(editor), editor.gates[editor.gateIndex - 1], gate);
    if (!snapped) {
      if (announce) this.setFeedback("Choose a landing zone and place both gates away from its centre", "error");
      return;
    }
    gate.x = Math.round(snapped.x * 1000) / 1000;
    gate.z = Math.round(snapped.z * 1000) / 1000;
    writeCoordinates(this.ui["approach-form"], "gate-", gate);
    this.resolveLegs();
    this.renderLegSummary();
    this.renderGateList();
    this.renderProfile();
    this.invalidated();
    if (announce) this.setFeedback("Gate moved onto the landing zone's circle");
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
      this.renderGateFix(gate);
      this.resolveLegs();
      this.legFields.write(gate.legDraft, editor.gateIndex);
      this.renderLegSummary();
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
      const shape = index > 0 && gate.leg?.type === "arc" ? (gate.leg.turn === "left" ? " · ↶ arc" : " · ↷ arc") : "";
      const fix = gate.fixId ? " · ◇ " + (this.gateFix(gate)?.name ?? "fix") : "";
      position.textContent = (gate.legError ? "⚠ " : "") + (Number.isFinite(gate.y) ? "Y " + metric.format(gate.y) : "") + shape + fix;
      position.title = gate.legError ?? "";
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
    // A new gate starts with a straight incoming leg, whatever the gate before it uses.
    editor.gates.push({ ...defaultGate(editor.gateIndex, position, last?.headingDegrees ?? 0), legDraft: straightDraft(last, position) });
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

  /**
   * Starts picking a point on the map: for "waypoint" and "gate", or a `{type, button, label,
   * place}` request from a Zones or Obstructions editor, whose `place(position)` applies the pick.
   */
  startPlacement(request) {
    const { ui, state } = this;
    if (!this.isWritable()) return;
    this.stopPlacement();
    const placement = typeof request === "string" ? { type: request, button: ui[request + "-pick"],
      label: request === "gate" ? "Click the map to place this gate" : "Click the map to place this waypoint" } : request;
    this.placement = placement;
    state.placement = placement.type;
    placement.button.setAttribute("aria-pressed", "true");
    ui["navigation-placement"].hidden = false;
    ui["navigation-placement-label"].textContent = placement.label;
    ui.map.classList.add("placing-navigation");
    ui["map-navigation"].classList.add("placing-navigation");
    ui.map.focus({ preventScroll: true });
  }

  stopPlacement(returnFocus = false) {
    const { ui, state } = this;
    const placement = this.placement;
    if (!placement) return false;
    this.placement = null;
    state.placement = null;
    placement.button.setAttribute("aria-pressed", "false");
    ui["navigation-placement"].hidden = true;
    ui.map.classList.remove("placing-navigation");
    ui["map-navigation"].classList.remove("placing-navigation");
    if (returnFocus && ui["map-navigation"].open) placement.button.focus();
    return true;
  }

  togglePlacement(type) {
    if (this.state.placement === type) this.stopPlacement();
    else this.startPlacement(type);
  }

  placeAt(click) {
    const placement = this.placement;
    const type = placement?.type;
    if (!type) return false;
    const position = this.placementPoint(click);
    if (!pointIsValid(position)) return true;
    this.placedAt = performance.now();
    if (placement.place) {
      this.stopPlacement();
      placement.place(position);
      this.invalidated();
      return true;
    }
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
      const gate = editor.gates[editor.gateIndex];
      // A gate that follows a fix takes only the picked height.
      const fix = this.gateFix(gate);
      Object.assign(gate, position, fix ? { x: fix.x, z: fix.z } : {});
      // A gate on an arc around the landing zone stays on the zone's circle.
      if (!fix && editor.gateIndex > 0 && gate.legDraft?.shape !== "straight" && gate.legDraft?.centre === "zone") {
        const snapped = snapGateToZone(this.approachZone(editor), editor.gates[editor.gateIndex - 1], gate);
        if (snapped) Object.assign(gate, { x: Math.round(snapped.x * 1000) / 1000, z: Math.round(snapped.z * 1000) / 1000 });
      }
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
    const noun = { zone: "landing zone", sid: "SID", star: "STAR" }[kind] ?? kind;
    this.ui["navigation-delete-title"].textContent = `Delete ${noun} “${record.name ?? record.label}”?`;
    this.ui["navigation-delete-dialog"].returnValue = "cancel";
    this.ui["navigation-delete-dialog"].showModal();
  }

  async deleteSaved(kind, record) {
    const source = record.source || "manual";
    const query = kind === "approach" ? `?expectedRevision=${record.revision}` : source === "manual" ? "" : "?source=" + encodeURIComponent(source);
    const response = await this.submit(`/api/v1/${kind === "approach" ? "approaches" : "markers"}/${record.id}${query}`, "DELETE");
    // A waypoint in use as a fix stays; the server's reason is followed by what uses it.
    if (response?.status === 409 && kind === "waypoint" && source === "manual") {
      const users = this.fixUsersOf(record.id);
      if (users.length) this.setFeedback(`${response.text} Used by ${describeUsers(users)}.`, "error");
      return;
    }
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
    this.resolveLegs();
    const badLeg = editor.gates.findIndex((gate, index) => index > 0 && gate.legError);
    if (badLeg !== -1) {
      this.editGate(badLeg);
      this.setFeedback(`Gate ${badLeg + 1}: ${editor.gates[badLeg].legError}`, "error");
      return;
    }
    const repeated = editor.gates.findIndex((gate, index) => index > 0
      && ["x", "y", "z"].every(axis => gate[axis] === editor.gates[index - 1][axis]));
    if (repeated !== -1) {
      this.editGate(repeated);
      this.setFeedback(`Gate ${repeated + 1} is at the same position as the gate before it`, "error");
      return;
    }
    const airfield = this.approachAirfield(editor);
    if (airfield && editor.landingZoneId && !airfield.landingZoneIds.includes(editor.landingZoneId)) {
      this.setFeedback(`Choose a landing zone at ${airfield.name}, or no landing zone`, "error");
      this.ui["approach-zone"].focus();
      return;
    }
    const id = editor.id ?? crypto.randomUUID();
    const body = { name: editor.name, dimension: this.scope.dimension, expectedRevision: editor.revision,
      gates: editor.gates.map(gateBody) };
    if (editor.landingZoneId) body.landingZoneId = editor.landingZoneId;
    if (editor.airfieldId) body.airfieldId = editor.airfieldId;
    const response = await this.submit("/api/v1/approaches/" + id, "PUT", body);
    if (!response || response.status < 200 || response.status >= 300) return;
    // The STARs that feed this approach, and the fixes' users, change with its airfield and first gate.
    this.lists.procedures.etag = null;
    this.lists.fixes.etag = null;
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
    this.setFeedback(failureMessage(result), "error");
    return result;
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
    // Distances follow each leg's shape, so an arc counts its length around the curve.
    const legs = tolerantLegs(gates);
    const ranges = legStarts(legs);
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
      const x = transformX(distanceAlongRoute(legs, active, ship.x, ship.z)), y = transformY(ship.y);
      context.strokeStyle = "#eef3f4";
      context.strokeRect(x - 4.5, y - 4.5, 9, 9);
    }
    const summary = gates.map(gate => `${gate.name}, Y ${metric.format(gate.y)}`).join(". ");
    canvas.setAttribute("aria-label", "Approach altitude profile. " + summary + (ship ? `. Airship Y ${metric.format(ship.y)}` : ""));
  }

  /**
   * Draws the navigation layers. `options.threeD` marks a projection that uses height. `options.craft`
   * is the live pose of the chosen airship, which starts the approach tunnel; `options.tunnel`
   * shows it.
   */
  draw(context, project, view, { threeD = false, craft = null, tunnel = false } = {}) {
    this.hitPoints.length = 0;
    context.save();
    const conflicts = this.conflicts();
    if (this.ui["map-obstructions"].checked) {
      const panel = this.areas.obstruction;
      const hits = [];
      drawObstructions(context, project, view, panel.drawable(), { selectedId: panel.highlighted(), threeD, hits,
        hoveredId: this.hovered?.type === "obstruction" ? this.hovered.id : null,
        conflictIds: new Set(conflicts?.list.map(conflict => conflict.obstructionId)) });
      this.hitPoints.push(...hits.filter(hit => hit.id));
    }
    if (this.ui["map-zones"].checked) {
      const panel = this.areas.zone;
      const hits = [];
      const approach = this.state.approachEditor ?? this.selectedApproach();
      drawZones(context, project, view, panel.drawable(), { selectedId: panel.highlighted(), hits,
        highlightIds: this.airfields.highlightedZones(),
        hoveredId: this.hovered?.type === "zone" ? this.hovered.id : null, routeZoneId: approach?.landingZoneId ?? null });
      this.hitPoints.push(...hits.filter(hit => hit.id));
    }
    let fixIds = new Set();
    if (this.ui["map-procedures"].checked) {
      const hits = [];
      const selectedFixId = this.state.marker?.startsWith("manual/") ? this.state.marker.slice(7) : null;
      fixIds = this.airfields.draw(context, project, view, { threeD, hits, selectedFixId });
      this.hitPoints.push(...hits);
    }
    if (this.ui["map-waypoints"].checked) this.drawWaypoints(context, project, view, fixIds);
    if (this.ui["map-approaches"].checked) {
      if (tunnel) this.drawTunnel(context, project, view, threeD, craft);
      this.drawApproach(context, project, view);
    }
    if (conflicts?.list.length && this.ui["map-obstructions"].checked) {
      drawConflicts(context, project, view, conflicts.list, formatSeconds);
    }
    context.restore();
  }

  /** The approach tunnel ahead of the chosen airship, from its point on the active leg to the end of the route. */
  drawTunnel(context, project, view, threeD, craft) {
    const approach = this.selectedApproach();
    const guidance = this.state.guidance;
    if (this.state.approachEditor || !approach || guidance?.status !== "ready") return;
    const position = pointIsValid(craft) ? craft : guidance.position;
    if (!pointIsValid(position)) return;
    const legs = tolerantLegs(approach.gates);
    const start = distanceAlongRoute(legs, this.state.activeGate, position.x, position.z);
    drawTunnel(context, project, view, tunnelFrames(approach.gates, legs, start), { threeD });
  }

  /**
   * What the flight aids need for the chosen airship: ready guidance for it, the selected
   * approach's gates and legs, and predicted conflicts. Null fields are unknown.
   */
  flightContext(shipId) {
    const { state } = this;
    if (!shipId || state.ship !== shipId) return { guidance: null, conflicts: null, bowOffset: 0 };
    const guidance = state.guidance?.status === "ready" && state.guidance.airshipId === shipId && !state.approachEditor
      ? state.guidance : null;
    return { guidance, conflicts: this.conflicts(), bowOffset: this.bowOffset() };
  }

  /** Waypoint pins, except the fixes in `fixIds` that the SID and STAR layer already drew as fix symbols. */
  drawWaypoints(context, project, view, fixIds = new Set()) {
    const editor = this.state.waypointEditor;
    const entries = this.shownMarkers()
      .filter(marker => !(marker.source === "manual" && fixIds.has(marker.id) && editor?.id !== marker.id))
      .map(marker => ({ marker, id: markerKey(marker) }));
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
    if (points.every(Boolean)) drawRouteLegs(context, project, tolerantLegs(approach.gates), { activeGate: active });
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

  /** The item drawn nearest viewport `point`, within `reach` pixels. */
  hit(point, reach = 11) {
    let closest = null, radius = reach ** 2;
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

  /**
   * The selected item, while the drawer still shows it: a waypoint that is still tracked, the
   * approach's active gate, or the zone or obstruction its tab has selected.
   */
  selected() {
    const selection = this.selection;
    if (!selection) return null;
    const { state } = this;
    if (selection.kind === "waypoint") return state.marker === selection.id ? selection : null;
    if (selection.kind === "gate") {
      return state.approach === selection.approachId && state.activeGate === selection.index && !state.approachEditor
        ? selection : null;
    }
    const panel = this.areas[selection.kind];
    return panel?.selected === selection.id && !panel.editor ? selection : null;
  }

  /** Clears the selection, and the drawer's waypoint, zone or obstruction with it; an approach stays chosen. */
  deselect() {
    const selection = this.selected();
    this.selection = null;
    if (!selection) return false;
    if (selection.kind === "waypoint") this.state.marker = null;
    else if (selection.kind !== "gate") this.areas[selection.kind].selected = null;
    this.refresh();
    this.invalidated();
    return true;
  }

  select(hit) {
    if (!hit) return false;
    if (hit.type === "waypoint") return this.trackWaypoint(hit.id);
    if (hit.type === "gate") return this.chooseGate(Number(hit.id), true);
    if (hit.type === "draft-gate") return this.editGate(Number(hit.id));
    if (hit.type === "procedure") return this.airfields.showProcedure(hit.id);
    if (hit.type === "zone" || hit.type === "obstruction") {
      const tab = hit.type === "zone" ? "zones" : "obstructions";
      if (this.areas[hit.type].editor) return false;
      this.ui["map-navigation"].open = true;
      this.setTab(tab);
      return this.areas[hit.type].select(hit.id);
    }
    return false;
  }
}

/** A reading's content without its sample time and sequence, to tell whether anything shown changed. */
function readingSignature(reading) {
  if (!reading) return "";
  const { sampledAt, sequence, ...shown } = reading;
  return JSON.stringify(shown);
}

/** The reason a write failed, using the server's own wording when it gave one. */
function failureMessage({ status, text }) {
  if (status === 401 || status === 403) return "Open a new map management link";
  if (status === 404) return "This item is no longer available";
  if (status === 503) return "Waiting for world";
  if (status === 409) return text || "This item changed. Cancel and reopen it to load the latest version";
  if (status === 400 && text) return `The server rejected these values: ${text}. Check the fields and try again`;
  return "Couldn’t save these changes. Check the fields and try again";
}

/** The live guidance rows: `[name, value, state]`, with arc and landing zone rows when they apply. */
export function guidanceRows(guidance, zone) {
  const rows = [["Centerline", signed(guidance.crossTrack, " b", "right", "left")],
    ["Gate altitude", signed(guidance.altitudeError, " b", "high", "low")],
    ["Nose correction", signed(guidance.headingErrorDegrees, "°", "right", "left")],
    ["Glide path", signed(guidance.verticalPathError, " b", "high", "low")],
    ["Distance to gate", measured(guidance.distanceToGate, " b")]];
  const arc = guidance.legType === "arc" ? guidance.arc : null;
  if (arc) {
    const left = Number.isFinite(arc.progressDegrees) ? arc.sweepDegrees - arc.progressDegrees : null;
    rows.push(["Turn", `Arc ${arc.turn} · r ${metric.format(arc.radius)} b`],
      ["Track to hold", measured(guidance.desiredTrackDegrees, "°")],
      ["Arc remaining", measured(guidance.alongTrackRemaining, " b") + (left === null ? "" : ` · ${metric.format(left)}°`)]);
  } else {
    rows.push(["Course", measured(guidance.courseDegrees, "°")]);
    if (Number.isFinite(guidance.alongTrackRemaining)) rows.push(["Leg remaining", measured(guidance.alongTrackRemaining, " b")]);
  }
  rows.push(["Nose", measured(guidance.noseHeadingDegrees, "°")], ["Ground track", measured(guidance.groundTrackDegrees, "°")],
    ["Speed", measured(guidance.currentSpeed, " b/s")]);
  const landing = guidance.landingZone;
  if (landing) {
    const name = zone?.id === landing.id ? zone.name : "Landing zone";
    rows.push([name, landing.inside ? "Inside" : measured(landing.horizontalDistance, " b") + " from centre",
      landing.inside ? "live" : ""],
      ["Above surface", signed(landing.heightAboveSurface, " b", "above", "below")]);
    if (landing.withinTouchdownSpeed != null) {
      rows.push(["Touchdown speed", landing.withinTouchdownSpeed ? "Within limit" : "Too fast",
        landing.withinTouchdownSpeed ? "live" : "error"]);
    } else if (zone && Number.isFinite(zone.maxTouchdownSpeed)) {
      rows.push(["Touchdown speed", "Limit " + measured(zone.maxTouchdownSpeed, " b/s")]);
    }
  }
  return rows;
}
