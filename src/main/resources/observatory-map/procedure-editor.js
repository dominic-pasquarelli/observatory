/**
 * The SID and STAR editor in Navigation → Airfields (docs/NAVIGATION.md#edit-sids-and-stars): the
 * procedure's name, kind, airfield and a SID's departure zone, and its ordered points. Each point
 * picks a fix (a saved waypoint, or a new one placed on the map), its incoming leg and optional
 * altitude and speed constraints.
 *
 * The rules are procedures.js, the same ones the server applies, so problems show while editing.
 * Arcs use the approach editor's leg controls (approach-legs.js), measured between the fixes and,
 * for a SID's first point, from the zone's centre. The editor works through its host, the
 * Navigation drawer, for the lists, writes with the management key, map placement, the delete
 * confirmation and the feedback line, and through its panel (airfields-panel.js) for selection.
 */
import { LegFields, legDraft, resolveLeg, straightDraft } from "./approach-legs.js";
import { readNumber, setOptions, setText, writeNumber, writeRow, rowButton } from "./navigation-controls.js";
import {
  constraintLabels, describeProblem, fixIndex, kindNames, nominalAltitude, pointLimits, pointTerms, procedureBody,
  procedureProblems, readFixes, readProcedures
} from "./procedures.js";

const worldLimit = 30_000_000;
const constraintFields = ["minAltitude", "maxAltitude", "maxSpeed"];
const number = new Intl.NumberFormat(undefined, { maximumFractionDigits: 1 });

function emptyPoint(previous = null) {
  return { fixId: "", minAltitude: null, maxAltitude: null, maxSpeed: null, legDraft: straightDraft(previous, null) };
}

function rounded(value) {
  return Math.round(value * 1000) / 1000;
}

function inWorld(value) {
  return Number.isFinite(value) && Math.abs(value) <= worldLimit;
}

export class ProcedureEditor {
  /**
   * @param {object} host the Navigation drawer (navigation.js)
   * @param {object} panel the Airfields tab (airfields-panel.js)
   */
  constructor(host, panel) {
    this.host = host;
    this.panel = panel;
    const ids = ["procedure-form", "procedure-airfield", "procedure-zone", "procedure-zone-field", "procedure-point-list",
      "procedure-point-fields", "procedure-fix", "procedure-fix-new", "procedure-new-fix", "procedure-fix-coordinates",
      "procedure-fix-pick", "procedure-fix-save", "procedure-fix-cancel", "procedure-point-summary", "procedure-leg-first",
      "procedure-leg", "procedure-leg-summary", "point-earlier", "point-later", "point-remove", "point-add",
      "procedure-problems", "procedure-save", "procedure-cancel", "procedure-delete"];
    this.ui = Object.fromEntries(ids.map(id => [id, document.getElementById(id)]));
    this.form = this.ui["procedure-form"];
    this.editor = null;
    this.issues = [];
    // A procedure's fixes are shared waypoints, so the editor never moves one to fit an arc.
    this.legFields = new LegFields(this.form, { fieldset: this.ui["procedure-leg"], summary: this.ui["procedure-leg-summary"],
      snap: document.createElement("button"), first: this.ui["procedure-leg-first"] });
    for (const axis of ["x", "y", "z"]) {
      const label = document.createElement("label");
      label.textContent = axis.toUpperCase() + " ";
      const input = document.createElement("input");
      Object.assign(input, { type: "number", step: "any", min: -worldLimit, max: worldLimit, name: "fix" + axis.toUpperCase() });
      label.append(input);
      this.ui["procedure-fix-coordinates"].append(label);
    }
    this.bind();
  }

  bind() {
    const { ui, form } = this;
    const click = (id, action) => ui[id].addEventListener("click", action);
    form.addEventListener("input", event => this.changed(event.target));
    form.addEventListener("submit", event => {
      event.preventDefault();
      this.save();
    });
    click("point-add", () => this.addPoint());
    click("point-remove", () => this.removePoint());
    click("point-earlier", () => this.movePoint(-1));
    click("point-later", () => this.movePoint(1));
    click("procedure-fix-new", () => this.editor?.newFix ? this.cancelNewFix() : this.startNewFix());
    click("procedure-fix-pick", () => {
      if (this.host.state.placement === "procedure-fix") this.host.stopPlacement();
      else this.placeNewFix();
    });
    click("procedure-fix-save", () => this.saveNewFix());
    click("procedure-fix-cancel", () => this.cancelNewFix(true));
    click("procedure-cancel", () => this.close(true));
    click("procedure-delete", () => {
      const saved = this.saved();
      if (saved) this.host.confirmDelete(saved.kind, saved);
    });
  }

  /** The saved version of the procedure being edited. */
  saved() {
    return this.editor?.id ? this.host.state.procedures.find(procedure => procedure.id === this.editor.id) ?? null : null;
  }

  /** Fixes to choose from: the fix list, or the dimension's saved waypoints while it is unavailable. */
  fixes() {
    const { host } = this;
    if (host.lists.fixes.status === 200) return host.state.fixes;
    return readFixes(host.state.markers.filter(marker => marker.source === "manual" && marker.expiresAt == null)
      .map(marker => ({ id: marker.id, name: marker.label, category: marker.category, x: marker.x, y: marker.y, z: marker.z })));
  }

  zone() {
    const editor = this.editor;
    return editor?.kind === "sid" ? this.host.state.zones.find(zone => zone.id === editor.zoneId) ?? null : null;
  }

  airfield() {
    return this.host.state.airfields.find(airfield => airfield.id === this.editor?.airfieldId) ?? null;
  }

  /** The route index of point `index`: a SID's route starts at its zone. */
  routeIndex(index) {
    return this.editor.kind === "sid" ? index + 1 : index;
  }

  /** Each route position at its nominal altitude, or null where it isn't known. */
  routePositions() {
    const editor = this.editor;
    const fixes = fixIndex(this.fixes());
    const positions = [];
    if (editor.kind === "sid") {
      const zone = this.zone();
      positions.push(zone ? { x: zone.x, y: zone.y, z: zone.z } : null);
    }
    for (const point of editor.points) {
      const source = fixes.get(point.fixId) ?? (point.fixId && point.fixId === point.saved?.fixId ? point.saved : null);
      positions.push(source ? { x: source.x, y: nominalAltitude(source.y, point), z: source.z } : null);
    }
    return positions;
  }

  /**
   * Opens the editor for a saved procedure, or a new one of `kind` at `airfieldId`. A new SID
   * departs from the airfield's first landing zone until another is chosen.
   */
  open(saved, { kind = "sid", airfieldId = "" } = {}) {
    if (!this.host.isWritable()) return;
    this.panel.closeAirfield();
    this.host.stopPlacement();
    const field = saved?.airfieldId ?? airfieldId;
    const procedureKind = saved?.kind ?? kind;
    const airfield = this.host.state.airfields.find(candidate => candidate.id === field);
    const firstZone = this.host.state.zones.find(zone => airfield?.landingZoneIds.includes(zone.id));
    this.editor = { id: saved?.id, revision: saved?.revision ?? 0, name: saved?.name ?? "", kind: procedureKind, airfieldId: field,
      zoneId: saved?.zoneId ?? (procedureKind === "sid" ? firstZone?.id ?? "" : ""), pointIndex: 0, newFix: null,
      points: saved ? saved.points.map(point => ({ fixId: point.fixId, minAltitude: point.minAltitude ?? null,
        maxAltitude: point.maxAltitude ?? null, maxSpeed: point.maxSpeed ?? null, leg: point.leg,
        saved: { fixId: point.fixId, x: point.x, y: point.y, z: point.z } })) : [emptyPoint()] };
    // A saved arc around the departure zone edits as concentric with it; any other keeps its centre.
    const positions = this.routePositions();
    const zone = this.zone();
    for (const [index, point] of this.editor.points.entries()) {
      const route = this.routeIndex(index);
      if (point.legDraft) continue;
      point.legDraft = route > 0 && positions[route] ? legDraft({ ...positions[route], leg: point.leg }, positions[route - 1], zone)
        : straightDraft();
    }
    const { elements } = this.form;
    elements.name.value = this.editor.name;
    elements.kind.value = this.editor.kind;
    this.host.setFeedback("");
    this.update();
    this.writePoint();
    this.host.refresh();
    elements.name.focus();
  }

  close(returnFocus = false) {
    const editor = this.editor;
    if (!editor) return;
    this.host.stopPlacement();
    this.editor = null;
    this.issues = [];
    this.host.setFeedback("");
    this.host.refresh();
    this.host.invalidated();
    if (returnFocus) this.panel.focusAfterProcedure(editor);
  }

  /** Reads the form into the draft after `target` changed, then revalidates and redraws. */
  changed(target) {
    const editor = this.editor;
    if (!editor) return;
    const { elements } = this.form;
    editor.name = elements.name.value.trim();
    if (elements.kind.value !== editor.kind) this.changeKind(elements.kind.value);
    editor.airfieldId = elements.airfieldId.value;
    editor.zoneId = elements.zoneId.value;
    const point = editor.points[editor.pointIndex];
    if (point) {
      const fixChanged = point.fixId !== elements.fixId.value;
      point.fixId = elements.fixId.value;
      for (const field of constraintFields) point[field] = readNumber(elements[field]);
      if (this.routeIndex(editor.pointIndex) > 0) {
        point.legDraft = this.legFields.read(point.legDraft);
        // A straight leg's radius suggestion follows the fixes it joins, ready for turning it into an arc.
        if (fixChanged && point.legDraft.shape === "straight") {
          const positions = this.routePositions();
          const route = this.routeIndex(editor.pointIndex);
          point.legDraft = straightDraft(positions[route - 1], positions[route]);
          this.legFields.write(point.legDraft, route);
        }
      }
    }
    if (editor.newFix && target?.name?.startsWith("fix")) {
      editor.newFix.name = elements.fixName.value.trim();
      for (const axis of ["X", "Y", "Z"]) editor.newFix[axis.toLowerCase()] = readNumber(elements["fix" + axis]);
    }
    this.update();
  }

  /** A STAR has no zone, so arcs centred on the departure zone keep that centre as a fixed point. */
  changeKind(kind) {
    const editor = this.editor;
    const zone = this.zone();
    editor.kind = kind;
    for (const point of editor.points) {
      if (point.legDraft?.centre !== "zone") continue;
      point.legDraft = zone ? { ...point.legDraft, centre: "custom", centerX: zone.x, centerZ: zone.z }
        : { ...point.legDraft, centre: "radius" };
    }
    if (kind === "sid" && !editor.zoneId) {
      const airfield = this.airfield();
      editor.zoneId = this.host.state.zones.find(candidate => airfield?.landingZoneIds.includes(candidate.id))?.id ?? "";
    }
    this.writePoint();
  }

  /** Rebuilds each point's incoming leg from its draft, keeping why an arc can't be built in `legError`. */
  resolveLegs() {
    const editor = this.editor;
    const positions = this.routePositions();
    const zone = this.zone();
    for (const [index, point] of editor.points.entries()) {
      const route = this.routeIndex(index);
      const previous = positions[route - 1], current = positions[route];
      if (route === 0 || !previous || !current) {
        point.leg = undefined;
        point.legError = null;
        point.legGeometry = null;
        continue;
      }
      const result = resolveLeg(point.legDraft, previous, current, zone, route, pointTerms);
      point.leg = result.leg ?? undefined;
      point.legError = result.error;
      point.legGeometry = result.geometry;
    }
  }

  update() {
    if (!this.editor) return;
    this.resolveLegs();
    const { airfields, zones } = this.host.state;
    this.issues = procedureProblems(this.editor, { airfields, zones, fixes: this.fixes() });
    this.render();
    this.host.invalidated();
  }

  /** Writes the current point's values into the form, as when it is chosen. */
  writePoint() {
    const editor = this.editor;
    const point = editor?.points[editor.pointIndex];
    if (!point) return;
    const { elements } = this.form;
    this.renderFixOptions(point);
    for (const field of constraintFields) writeNumber(elements[field], point[field]);
    this.legFields.write(point.legDraft ?? straightDraft(), this.routeIndex(editor.pointIndex));
    this.writeNewFix();
  }

  writeNewFix() {
    const fix = this.editor?.newFix;
    const { elements } = this.form;
    this.ui["procedure-new-fix"].hidden = !fix;
    this.ui["procedure-fix-new"].setAttribute("aria-expanded", String(!!fix));
    if (!fix) return;
    elements.fixName.value = fix.name;
    for (const axis of ["X", "Y", "Z"]) writeNumber(elements["fix" + axis], fix[axis.toLowerCase()]);
  }

  renderFixOptions(point) {
    const fixes = this.fixes();
    const entries = fixes.map(fix => [fix.id, fix.name]);
    if (point.fixId && !fixes.some(fix => fix.id === point.fixId)) entries.push([point.fixId, "Unavailable fix"]);
    setOptions(this.ui["procedure-fix"], entries, "Choose a fix", point.fixId);
  }

  /** Refreshes everything but the typed values, so a list refresh never overwrites what is being typed. */
  render() {
    const { ui, host, editor } = this;
    this.form.hidden = !editor;
    if (!editor) return;
    const writable = host.isWritable();
    const { airfields, zones } = host.state;
    const airfieldEntries = airfields.map(airfield => [airfield.id, airfield.ident ? `${airfield.ident} · ${airfield.name}` : airfield.name]);
    if (editor.airfieldId && !airfields.some(airfield => airfield.id === editor.airfieldId)) {
      airfieldEntries.push([editor.airfieldId, "Unavailable airfield"]);
    }
    setOptions(ui["procedure-airfield"], airfieldEntries, "Choose an airfield", editor.airfieldId);
    const sid = editor.kind === "sid";
    ui["procedure-zone-field"].hidden = !sid;
    ui["procedure-zone"].disabled = !sid;
    const airfield = this.airfield();
    const zoneEntries = zones.filter(zone => airfield?.landingZoneIds.includes(zone.id)).map(zone => [zone.id, zone.name]);
    if (editor.zoneId && !zoneEntries.some(([id]) => id === editor.zoneId)) {
      zoneEntries.push([editor.zoneId, zones.find(zone => zone.id === editor.zoneId)?.name ?? "Unavailable zone"]);
    }
    setOptions(ui["procedure-zone"], zoneEntries, airfield ? "Choose a zone" : "Choose an airfield first", sid ? editor.zoneId : "");
    const centre = this.form.elements.legCentre.querySelector('option[value="zone"]');
    centre.hidden = centre.disabled = !sid;
    setText(ui["procedure-save"], "Save " + kindNames[editor.kind]);
    ui["procedure-save"].disabled = !writable;
    ui["procedure-delete"].hidden = !editor.id;
    ui["procedure-delete"].disabled = !writable;
    ui["point-add"].disabled = !writable || editor.points.length >= pointLimits[editor.kind][1];
    ui["procedure-fix-save"].disabled = !writable;
    ui["procedure-fix-new"].disabled = !writable;
    ui["procedure-fix-pick"].disabled = !writable;
    this.renderPointList();
    this.renderPoint();
    this.renderProblems();
  }

  renderPointList() {
    const editor = this.editor;
    const list = this.ui["procedure-point-list"];
    const fixes = fixIndex(this.fixes());
    while (list.children.length > editor.points.length) list.lastElementChild.remove();
    for (const [index, point] of editor.points.entries()) {
      let row = list.children[index];
      if (!row) {
        row = document.createElement("li");
        row.append(rowButton("", () => this.editPoint([...list.children].indexOf(row))));
        list.append(row);
      }
      const problems = this.issues.filter(issue => issue.point === index).map(issue => issue.message);
      const parts = constraintLabels(point);
      if (point.leg?.type === "arc" || point.legDraft?.shape && point.legDraft.shape !== "straight" && this.routeIndex(index) > 0) {
        parts.push(point.legDraft?.shape === "left" ? "↶ arc" : "↷ arc");
      }
      writeRow(row.firstElementChild, { name: fixes.get(point.fixId)?.name ?? (point.fixId ? "Unavailable fix" : "Choose a fix"),
        description: (problems.length ? "⚠ " : "") + parts.join(" · "), pressed: index === editor.pointIndex,
        leading: String(index + 1), title: problems.join(". ") });
    }
  }

  renderPoint() {
    const { ui, editor } = this;
    const point = editor.points[editor.pointIndex];
    ui["procedure-point-fields"].hidden = !point;
    if (!point) return;
    this.renderFixOptions(point);
    const writable = this.host.isWritable();
    ui["point-earlier"].disabled = !writable || editor.pointIndex < 1;
    ui["point-later"].disabled = !writable || editor.pointIndex >= editor.points.length - 1;
    ui["point-remove"].disabled = !writable || editor.points.length < 2;
    const route = this.routeIndex(editor.pointIndex);
    const problems = this.issues.filter(issue => issue.point === editor.pointIndex && issue.field !== "leg");
    const summary = ui["procedure-point-summary"];
    const fix = fixIndex(this.fixes()).get(point.fixId);
    let text = problems.map(issue => issue.message).join(". ");
    if (!text && fix) {
      const labels = constraintLabels(point);
      text = `Nominal Y ${number.format(nominalAltitude(fix.y, point))}` + (labels.length ? " · " + labels.join(" · ") : " · No constraints");
    }
    setText(summary, text);
    summary.dataset.state = problems.length ? "error" : "pending";
    summary.hidden = !text;
    if (route > 0) this.legFields.showResult({ geometry: point.legGeometry, error: point.legError });
  }

  renderProblems() {
    const list = this.ui["procedure-problems"];
    const lines = this.issues.map(describeProblem);
    const signature = lines.join("\n");
    list.hidden = !lines.length;
    if (list.dataset.lines === signature) return;
    list.dataset.lines = signature;
    list.replaceChildren(...lines.map(line => {
      const item = document.createElement("li");
      item.textContent = line;
      return item;
    }));
  }

  editPoint(index) {
    const editor = this.editor;
    if (!editor?.points[index]) return false;
    this.changed();
    this.host.stopPlacement();
    editor.pointIndex = index;
    editor.newFix = null;
    this.writePoint();
    this.update();
    return true;
  }

  addPoint() {
    const editor = this.editor;
    if (!editor || editor.points.length >= pointLimits[editor.kind][1]) return;
    this.changed();
    this.host.stopPlacement();
    const positions = this.routePositions();
    editor.points.push(emptyPoint(positions.at(-1)));
    editor.pointIndex = editor.points.length - 1;
    editor.newFix = null;
    this.writePoint();
    this.update();
    this.ui["procedure-fix"].focus();
  }

  removePoint() {
    const editor = this.editor;
    if (!editor || editor.points.length < 2) return;
    this.changed();
    this.host.stopPlacement();
    editor.points.splice(editor.pointIndex, 1);
    editor.pointIndex = Math.min(editor.pointIndex, editor.points.length - 1);
    editor.newFix = null;
    this.writePoint();
    this.update();
    this.ui["point-add"].focus();
  }

  movePoint(delta) {
    const editor = this.editor;
    const index = editor ? editor.pointIndex + delta : -1;
    if (!editor?.points[index]) return;
    this.changed();
    this.host.stopPlacement();
    [editor.points[editor.pointIndex], editor.points[index]] = [editor.points[index], editor.points[editor.pointIndex]];
    editor.pointIndex = index;
    this.writePoint();
    this.update();
    this.ui[delta < 0 ? "point-earlier" : "point-later"].focus();
  }

  startNewFix() {
    const editor = this.editor;
    if (!editor || !this.host.isWritable()) return;
    this.changed();
    const position = this.host.placementPoint(null) ?? { x: 0, y: 64, z: 0 };
    editor.newFix = { name: "", x: rounded(position.x), y: rounded(position.y), z: rounded(position.z) };
    this.writeNewFix();
    this.placeNewFix();
  }

  placeNewFix() {
    const editor = this.editor;
    if (!editor?.newFix) return;
    this.host.startPlacement({ type: "procedure-fix", button: this.ui["procedure-fix-pick"], label: "Click the map to place the new fix",
      place: position => {
        if (this.editor !== editor || !editor.newFix) return;
        Object.assign(editor.newFix, { x: rounded(position.x), y: rounded(position.y), z: rounded(position.z) });
        this.writeNewFix();
        this.form.elements.fixName.focus();
      } });
  }

  cancelNewFix(returnFocus = false) {
    if (!this.editor?.newFix) return;
    if (this.host.state.placement === "procedure-fix") this.host.stopPlacement();
    this.editor.newFix = null;
    this.writeNewFix();
    if (returnFocus) this.ui["procedure-fix-new"].focus();
  }

  /** Saves the new fix as a waypoint and uses it for the current point. */
  async saveNewFix() {
    const editor = this.editor;
    const fix = editor?.newFix;
    if (!fix) return;
    this.changed(this.form.elements.fixName);
    if (!fix.name || [...fix.name].length > 64 || ![fix.x, fix.y, fix.z].every(inWorld)) {
      this.host.setFeedback("Enter the fix's name and pick its position", "error");
      return;
    }
    if (this.host.state.placement === "procedure-fix") this.host.stopPlacement();
    const { dimension } = this.host.scope;
    const id = crypto.randomUUID();
    const body = { label: fix.name, category: "waypoint", dimension, x: fix.x, y: fix.y, z: fix.z };
    const response = await this.host.submit("/api/v1/markers/" + id, "PUT", body);
    if (!response || response.status < 200 || response.status >= 300 || this.editor !== editor) return;
    const { host } = this;
    host.state.markers = host.readList("markers", [...host.state.markers, { ...body, source: "manual", id }], dimension);
    host.state.fixes = readFixes([...host.state.fixes, { id, name: fix.name, category: "waypoint", x: fix.x, y: fix.y, z: fix.z,
      usedBy: [] }]);
    host.lists.markers.etag = null;
    host.lists.fixes.etag = null;
    const point = editor.points[editor.pointIndex];
    if (point) point.fixId = id;
    editor.newFix = null;
    this.writePoint();
    if (point && point.legDraft?.shape === "straight" && this.routeIndex(editor.pointIndex) > 0) {
      const positions = this.routePositions();
      const route = this.routeIndex(editor.pointIndex);
      point.legDraft = straightDraft(positions[route - 1], positions[route]);
    }
    this.update();
    host.setFeedback(`Fix ${fix.name} saved`, "live");
    host.scheduleLists(0);
    this.ui["procedure-fix"].focus();
  }

  async save() {
    const editor = this.editor;
    if (!editor) return;
    this.changed();
    const problem = this.issues[0];
    if (problem) {
      if (problem.point !== null && problem.point !== editor.pointIndex) this.editPoint(problem.point);
      this.host.setFeedback(describeProblem(problem), "error");
      return;
    }
    const { dimension } = this.host.scope;
    const id = editor.id ?? crypto.randomUUID();
    const body = procedureBody(editor, dimension, editor.revision);
    const response = await this.host.submit("/api/v1/procedures/" + id, "PUT", body);
    if (!response || response.status < 200 || response.status >= 300 || this.editor !== editor) return;
    const { host } = this;
    const saved = response.data;
    if (saved?.id === id && Number.isSafeInteger(saved.revision)) {
      host.state.procedures = readProcedures([...host.state.procedures.filter(procedure => procedure.id !== id), saved], dimension);
    }
    host.lists.procedures.etag = null;
    host.lists.fixes.etag = null;
    this.editor = null;
    this.issues = [];
    this.panel.selectProcedure(id);
    host.setFeedback(kindNames[body.kind] + " saved", "live");
    host.scheduleLists(0);
    this.panel.focusAfterProcedure({ id });
  }

  /** Deletes a confirmed procedure. A request the server refuses keeps it, with the server's reason. */
  async remove(record) {
    const response = await this.host.submit(`/api/v1/procedures/${record.id}?expectedRevision=${record.revision}`, "DELETE");
    if (response?.status !== 204) return;
    const { host } = this;
    host.state.procedures = host.state.procedures.filter(procedure => procedure.id !== record.id);
    host.lists.procedures.etag = null;
    host.lists.fixes.etag = null;
    this.editor = null;
    this.issues = [];
    this.panel.procedureRemoved(record);
    host.setFeedback(kindNames[record.kind] + " deleted");
    host.scheduleLists(0);
  }

  /** The draft as a procedure for drawing, or null while closed. */
  draft() {
    const editor = this.editor;
    if (!editor) return null;
    // A point keeps its saved position while its fix is missing from the list; an arc that can't be
    // built is drawn as a dashed stand-in.
    return { id: editor.id ?? "", name: editor.name || "New " + kindNames[editor.kind], kind: editor.kind, airfieldId: editor.airfieldId,
      zoneId: editor.zoneId, points: editor.points.filter(point => point.fixId).map(point => ({
        ...(point.saved?.fixId === point.fixId ? point.saved : {}), fixId: point.fixId, minAltitude: point.minAltitude,
        maxAltitude: point.maxAltitude, maxSpeed: point.maxSpeed,
        leg: point.leg ?? (point.legError ? { type: "arc", turn: point.legDraft.shape, centerX: NaN, centerZ: NaN } : undefined) })) };
  }
}
