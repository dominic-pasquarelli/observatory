/**
 * Navigation → Airfields (docs/NAVIGATION.md#airfields-sids-and-stars): the dimension's airfields,
 * each airfield's landing zones, SIDs, STARs and approaches, a SID's or STAR's route with its
 * constraints, and the airfield editor. The SID and STAR editor is procedure-editor.js, the rules
 * procedures.js and the map drawing procedure-draw.js.
 *
 * Like the Zones and Obstructions tabs (navigation-areas.js), the panel works through its host,
 * the Navigation drawer (navigation.js), which owns the polled lists, the management key, map
 * placement, the delete confirmation and the feedback line. Host methods used: isWritable(),
 * submit(), setFeedback(), startPlacement(), stopPlacement(), confirmDelete(), invalidated(),
 * center(), refresh(), scheduleLists(), listMessage(), placementPoint(), readList(), showTab(),
 * showApproach(), and the `scope`, `state` and `lists` fields.
 */
import { rowButton, setText, syncRows, writeRow } from "./navigation-controls.js";
import { drawProcedures } from "./procedure-draw.js";
import { ProcedureEditor } from "./procedure-editor.js";
import {
  airfieldBody, airfieldCentre, airfieldContents, airfieldProblems, describeAirfield, describeRoutePoint, describeUsers,
  feedingStars, fixIndex, kindNames, procedureRoute, readAirfields, starFeeds, zoneOwner
} from "./procedures.js";

/**
 * Asks the chart viewer (chart-viewer.js) to open the chart of a SID, STAR or approach. The event
 * bubbles from `source`, the button that asked, to the document where the viewer listens.
 */
export function openChart(kind, id, source = document) {
  source.dispatchEvent(new CustomEvent("observatory:open-chart", { bubbles: true, detail: { kind, id } }));
}

function airfieldLabel(airfield) {
  return airfield.ident ? `${airfield.ident} · ${airfield.name}` : airfield.name;
}

export class AirfieldsPanel {
  /** @param {object} host the Navigation drawer */
  constructor(host) {
    this.host = host;
    const ids = ["airfield-new", "airfield-empty", "airfield-list", "airfield-detail", "airfield-title", "airfield-description",
      "airfield-focus", "airfield-edit", "sid-new", "star-new", "airfield-sids", "airfield-stars", "airfield-approaches",
      "airfield-sids-empty", "airfield-stars-empty", "airfield-approaches-empty", "airfield-form", "airfield-zone-options",
      "airfield-zones-empty", "airfield-problems", "airfield-cancel", "airfield-delete", "procedure-detail", "procedure-title",
      "procedure-description", "procedure-chart", "procedure-focus", "procedure-edit", "procedure-points", "procedure-feeds"];
    this.ui = Object.fromEntries(ids.map(id => [id, document.getElementById(id)]));
    this.selected = null;
    this.procedure = null;
    this.editor = null;
    this.problems = [];
    this.rows = { airfields: new Map(), sid: new Map(), star: new Map(), approaches: new Map(), zones: new Map() };
    this.routes = new WeakMap();
    this.procedures = new ProcedureEditor(host, this);
    this.bind();
  }

  bind() {
    const { ui, host } = this;
    const click = (id, action) => ui[id].addEventListener("click", action);
    click("airfield-new", () => this.editAirfield());
    click("airfield-edit", () => this.editAirfield(this.selectedAirfield()));
    click("airfield-focus", () => {
      const centre = airfieldCentre(this.selectedAirfield(), host.state.zones);
      if (centre) host.center(centre);
    });
    click("airfield-cancel", () => this.closeAirfield(true));
    click("airfield-delete", () => {
      const saved = this.savedAirfield(this.editor?.id);
      if (saved) host.confirmDelete("airfield", saved);
    });
    click("sid-new", () => this.procedures.open(null, { kind: "sid", airfieldId: this.selected ?? "" }));
    click("star-new", () => this.procedures.open(null, { kind: "star", airfieldId: this.selected ?? "" }));
    click("procedure-chart", () => {
      const procedure = this.selectedProcedure();
      if (procedure) openChart(procedure.kind, procedure.id, ui["procedure-chart"]);
    });
    click("procedure-focus", () => {
      const procedure = this.selectedProcedure();
      const points = procedure ? this.route(procedure).points : [];
      if (points.length) host.center(points[Math.floor((points.length - 1) / 2)]);
    });
    click("procedure-edit", () => this.procedures.open(this.selectedProcedure()));
    const form = ui["airfield-form"];
    form.addEventListener("input", event => {
      // Idents are capitals and digits; typing in lower case is accepted and shown in capitals.
      if (event.target.name === "ident") {
        const input = event.target;
        const caret = input.selectionStart;
        input.value = input.value.toUpperCase();
        input.setSelectionRange(caret, caret);
      }
      this.readAirfield();
    });
    form.addEventListener("submit", event => {
      event.preventDefault();
      this.saveAirfield();
    });
  }

  savedAirfield(id) {
    return id ? this.host.state.airfields.find(airfield => airfield.id === id) ?? null : null;
  }

  selectedAirfield() {
    return this.savedAirfield(this.selected);
  }

  selectedProcedure() {
    return this.procedure ? this.host.state.procedures.find(procedure => procedure.id === this.procedure) ?? null : null;
  }

  /** The landing zones of the airfield being edited, or else of the selected airfield, for the map to emphasise. */
  highlightedZones() {
    const ids = this.editor ? this.editor.draft.landingZoneIds : this.selectedAirfield()?.landingZoneIds;
    return ids?.length ? new Set(ids) : null;
  }

  /** Whether an airfield or procedure editor is open. */
  editing() {
    return !!this.editor || !!this.procedures.editor;
  }

  reset() {
    this.selected = null;
    this.procedure = null;
    this.editor = null;
    this.problems = [];
    this.procedures.editor = null;
    this.procedures.issues = [];
  }

  /** Revalidates open editors after a list refresh, since fixes, zones and airfields can change underneath them. */
  listsChanged() {
    if (this.editor) this.readAirfield();
    if (this.procedures.editor) this.procedures.update();
  }

  /** The drawable route of a saved procedure, kept until the zone or fix lists change. */
  route(procedure) {
    const { zones, fixes } = this.host.state;
    const cached = this.routes.get(procedure);
    if (cached?.zones === zones && cached.fixes === fixes) return cached.route;
    const zone = zones.find(candidate => candidate.id === procedure.zoneId) ?? null;
    const route = procedureRoute(procedure, { zone, fixes });
    this.routes.set(procedure, { zones, fixes, route });
    return route;
  }

  selectAirfield(id) {
    if (!this.savedAirfield(id)) return false;
    this.selected = id;
    if (this.selectedProcedure()?.airfieldId !== id) this.procedure = null;
    this.host.refresh();
    this.host.invalidated();
    return true;
  }

  selectProcedure(id) {
    const procedure = this.host.state.procedures.find(candidate => candidate.id === id);
    if (!procedure) {
      this.host.refresh();
      return false;
    }
    this.procedure = id;
    this.selected = procedure.airfieldId;
    this.host.refresh();
    this.host.invalidated();
    return true;
  }

  /** Opens the Airfields tab on a procedure chosen on the map. */
  showProcedure(id) {
    if (this.editing()) return false;
    this.host.showTab("airfields");
    return this.selectProcedure(id);
  }

  focusAfterProcedure(editor) {
    const { ui } = this;
    const saved = editor?.id && this.procedure === editor.id && !ui["procedure-detail"].hidden;
    const target = saved ? ui["procedure-edit"] : editor?.kind === "star" ? ui["star-new"] : ui["sid-new"];
    if (!target.hidden && !target.closest("[hidden]")) target.focus();
  }

  procedureRemoved(record) {
    if (this.procedure === record.id) this.procedure = null;
    this.host.refresh();
    this.host.invalidated();
    this.focusAfterProcedure({ kind: record.kind });
  }

  editAirfield(saved) {
    if (!this.host.isWritable()) return;
    this.procedures.close();
    this.host.stopPlacement();
    this.editor = { id: saved?.id, revision: saved?.revision ?? 0,
      draft: { name: saved?.name ?? "", ident: saved?.ident ?? "", landingZoneIds: [...(saved?.landingZoneIds ?? [])] } };
    const { elements } = this.ui["airfield-form"];
    elements.name.value = this.editor.draft.name;
    elements.ident.value = this.editor.draft.ident;
    this.host.setFeedback("");
    this.readAirfield();
    this.host.refresh();
    elements.name.focus();
  }

  closeAirfield(returnFocus = false) {
    if (!this.editor) return;
    const id = this.editor.id;
    this.editor = null;
    this.problems = [];
    this.host.setFeedback("");
    this.host.refresh();
    this.host.invalidated();
    if (returnFocus) (id && !this.ui["airfield-detail"].hidden ? this.ui["airfield-edit"] : this.ui["airfield-new"]).focus();
  }

  readAirfield() {
    const editor = this.editor;
    if (!editor) return;
    const { elements } = this.ui["airfield-form"];
    const checked = new Set([...this.ui["airfield-zone-options"].querySelectorAll("input:checked")].map(input => input.value));
    const kept = editor.draft.landingZoneIds.filter(id => checked.has(id) || !this.rows.zones.has(id));
    editor.draft = { name: elements.name.value.trim(), ident: elements.ident.value.trim(),
      landingZoneIds: [...kept, ...[...checked].filter(id => !kept.includes(id))] };
    const { zones, airfields } = this.host.state;
    this.problems = airfieldProblems(editor.draft, { zones, airfields, id: editor.id ?? null });
    this.renderAirfieldForm();
    this.host.invalidated();
  }

  async saveAirfield() {
    const editor = this.editor;
    if (!editor) return;
    this.readAirfield();
    if (this.problems.length) {
      this.host.setFeedback(this.problems[0].message, "error");
      return;
    }
    const { dimension } = this.host.scope;
    const id = editor.id ?? crypto.randomUUID();
    const response = await this.host.submit("/api/v1/airfields/" + id, "PUT", airfieldBody(editor.draft, dimension, editor.revision));
    if (!response || response.status < 200 || response.status >= 300 || this.editor !== editor) return;
    const saved = response.data;
    if (saved?.id === id && Number.isSafeInteger(saved.revision)) {
      this.host.state.airfields = readAirfields([...this.host.state.airfields.filter(airfield => airfield.id !== id), saved], dimension);
    }
    this.host.lists.airfields.etag = null;
    this.selected = id;
    this.closeAirfield();
    this.host.setFeedback("Airfield saved", "live");
    this.host.scheduleLists(0);
    if (!this.ui["airfield-edit"].hidden) this.ui["airfield-edit"].focus();
  }

  /** What names an airfield, for explaining a refused delete. */
  airfieldUsers(id) {
    const { procedures, approaches } = this.host.state;
    const { sids, stars, approaches: named } = airfieldContents(id, { procedures, approaches });
    return [...sids, ...stars].map(procedure => ({ kind: procedure.kind, id: procedure.id, name: procedure.name }))
      .concat(named.map(approach => ({ kind: "approach", id: approach.id, name: approach.name })));
  }

  /** Deletes a confirmed airfield or procedure. A delete the server refuses keeps it, with its reason. */
  async remove({ kind, record }) {
    if (kind !== "airfield") return this.procedures.remove(record);
    const response = await this.host.submit(`/api/v1/airfields/${record.id}?expectedRevision=${record.revision}`, "DELETE");
    if (response?.status === 409) {
      const users = this.airfieldUsers(record.id);
      if (users.length) this.host.setFeedback(`${response.text} Used by ${describeUsers(users)}.`, "error");
      return;
    }
    if (response?.status !== 204) return;
    this.host.state.airfields = this.host.state.airfields.filter(airfield => airfield.id !== record.id);
    if (this.selected === record.id) this.selected = this.procedure = null;
    this.host.lists.airfields.etag = null;
    this.editor = null;
    this.problems = [];
    this.host.refresh();
    this.host.invalidated();
    this.host.setFeedback("Airfield deleted");
    this.host.scheduleLists(0);
    this.ui["airfield-new"].focus();
  }

  render() {
    const { ui, host } = this;
    const { airfields, procedures, approaches, zones } = host.state;
    const writable = host.isWritable();
    const manage = !!host.scope.manage;
    const editing = this.editing();
    if (this.selected && !this.selectedAirfield()) this.selected = null;
    if (this.procedure && !this.selectedProcedure()) this.procedure = null;
    const airfield = this.selectedAirfield();
    const procedure = this.selectedProcedure();
    ui["airfield-new"].hidden = !manage;
    ui["airfield-new"].disabled = !writable || host.lists.airfields.status !== 200 || editing;
    syncRows(ui["airfield-list"], this.rows.airfields, airfields, {
      key: item => item.id,
      create: item => rowButton("airfield-swatch", () => this.selectAirfield(item.id)),
      update: (button, item) => writeRow(button, { name: item.name, description: describeAirfield(item, { procedures }),
        pressed: item.id === this.selected })
    });
    const empty = ui["airfield-empty"];
    empty.hidden = airfields.length > 0;
    setText(empty, host.listMessage("airfields", "No airfields in this dimension"));
    ui["airfield-detail"].hidden = !airfield || editing;
    if (airfield && !editing) this.renderAirfield(airfield, { writable, manage, procedures, approaches, zones });
    ui["procedure-detail"].hidden = !procedure || editing;
    if (procedure && !editing) this.renderProcedure(procedure, { writable, manage });
    ui["airfield-form"].hidden = !this.editor;
    if (this.editor) this.renderAirfieldForm();
    this.procedures.render();
  }

  renderAirfield(airfield, { writable, manage, procedures, approaches, zones }) {
    const { ui } = this;
    setText(ui["airfield-title"], airfieldLabel(airfield) + " · v" + airfield.revision);
    const names = zones.filter(zone => airfield.landingZoneIds.includes(zone.id)).map(zone => zone.name);
    setText(ui["airfield-description"], names.length ? "Landing zones: " + names.join(", ") : "No landing zones");
    ui["airfield-edit"].hidden = !manage;
    ui["airfield-edit"].disabled = !writable;
    ui["airfield-focus"].disabled = !airfieldCentre(airfield, zones);
    const contents = airfieldContents(airfield.id, { procedures, approaches });
    for (const kind of ["sid", "star"]) {
      const items = contents[kind + "s"];
      ui[kind + "-new"].hidden = !manage;
      ui[kind + "-new"].disabled = !writable;
      ui[`airfield-${kind}s-empty`].hidden = items.length > 0;
      syncRows(ui[`airfield-${kind}s`], this.rows[kind], items, {
        key: item => item.id,
        create: item => rowButton(`procedure-swatch ${kind}`, () => this.selectProcedure(item.id)),
        update: (button, item) => {
          const count = `${item.points.length} point${item.points.length === 1 ? "" : "s"}`;
          const zone = kind === "sid" ? zones.find(candidate => candidate.id === item.zoneId)?.name : null;
          const feeds = kind === "star" ? starFeeds(item, approaches).map(approach => approach.name) : [];
          const description = [count, zone && "from " + zone, feeds.length && "feeds " + feeds.join(", ")].filter(Boolean).join(" · ");
          writeRow(button, { name: item.name, description, pressed: item.id === this.procedure });
        }
      });
    }
    ui["airfield-approaches-empty"].hidden = contents.approaches.length > 0;
    syncRows(ui["airfield-approaches"], this.rows.approaches, contents.approaches, {
      key: item => item.id,
      create: item => rowButton("approach-swatch", () => this.host.showApproach(item.id)),
      update: (button, item) => {
        const stars = feedingStars(item, procedures).map(star => star.name);
        writeRow(button, { name: item.name, description: [`${item.gates.length} gates`, stars.length && "from " + stars.join(", ")]
          .filter(Boolean).join(" · "), pressed: false });
      }
    });
  }

  renderProcedure(procedure, { writable, manage }) {
    const { ui, host } = this;
    const airfield = this.savedAirfield(procedure.airfieldId);
    setText(ui["procedure-title"], procedure.name);
    const parts = [kindNames[procedure.kind], airfield ? airfieldLabel(airfield) : "Unavailable airfield", "v" + procedure.revision];
    setText(ui["procedure-description"], parts.join(" · "));
    ui["procedure-edit"].hidden = !manage;
    ui["procedure-edit"].disabled = !writable;
    const route = this.route(procedure);
    const lines = route.points.map(point => [point.name || "Unnamed fix", describeRoutePoint(point)]);
    if (route.incomplete) lines.push(["Unavailable", "A fix or zone in this route is no longer listed"]);
    const list = ui["procedure-points"];
    const signature = JSON.stringify(lines);
    if (list.dataset.lines !== signature) {
      list.dataset.lines = signature;
      list.replaceChildren(...lines.map(([name, detail]) => {
        const item = document.createElement("li");
        const title = document.createElement("b");
        title.textContent = name;
        const description = document.createElement("small");
        description.textContent = detail;
        item.append(title, description);
        return item;
      }));
    }
    const feeds = ui["procedure-feeds"];
    feeds.hidden = procedure.kind !== "star";
    if (procedure.kind === "star") {
      const names = starFeeds(procedure, host.state.approaches).map(approach => approach.name);
      const last = route.points.at(-1)?.name ?? "its last fix";
      setText(feeds, names.length ? "Feeds " + names.join(", ")
        : `Feeds no approach yet. An approach at this airfield whose first gate uses ${last} continues it.`);
    }
  }

  renderAirfieldForm() {
    const { ui, host, editor } = this;
    const { zones, airfields } = host.state;
    const writable = host.isWritable();
    syncRows(ui["airfield-zone-options"], this.rows.zones, zones, {
      key: zone => zone.id,
      create: zone => {
        const label = document.createElement("label");
        label.className = "airfield-zone";
        const input = document.createElement("input");
        Object.assign(input, { type: "checkbox", name: "landingZone", value: zone.id });
        label.append(input, document.createElement("span"), document.createElement("small"));
        return label;
      },
      update: (label, zone) => {
        const [input, name, note] = label.children;
        const owner = zoneOwner(zone.id, airfields, editor.id ?? null);
        const chosen = editor.draft.landingZoneIds.includes(zone.id);
        setText(name, zone.name);
        setText(note, owner ? "In " + owner.name : "");
        input.checked = chosen;
        input.disabled = !writable || !!owner && !chosen;
      }
    });
    ui["airfield-zones-empty"].hidden = zones.length > 0;
    const problems = ui["airfield-problems"];
    const lines = this.problems.map(problem => problem.message);
    problems.hidden = !lines.length;
    if (problems.dataset.lines !== lines.join("\n")) {
      problems.dataset.lines = lines.join("\n");
      problems.replaceChildren(...lines.map(line => Object.assign(document.createElement("li"), { textContent: line })));
    }
    ui["airfield-delete"].hidden = !editor.id;
    ui["airfield-delete"].disabled = !writable;
    ui["airfield-form"].querySelector('button[type="submit"]').disabled = !writable;
  }

  /**
   * Draws every SID and STAR in the dimension: the selected or edited one highlighted, the
   * selected airfield's at full strength, and the rest dimmed while something is selected.
   * Returns the fixes drawn.
   */
  draw(context, project, view, { threeD = false, hits = [], selectedFixId = null } = {}) {
    const { procedures, zones, fixes } = this.host.state;
    const draft = this.procedures.draft();
    const focus = draft ? draft.id : this.procedure;
    const airfield = draft ? draft.airfieldId : this.selected;
    const entries = [];
    for (const procedure of procedures) {
      if (draft && procedure.id === draft.id) continue;
      const emphasis = focus != null ? (procedure.id === focus ? "selected" : "dim")
        : airfield ? (procedure.airfieldId === airfield ? "normal" : "dim") : "normal";
      entries.push({ id: procedure.id, kind: procedure.kind, name: procedure.name, emphasis, route: this.route(procedure) });
    }
    if (draft) {
      const zone = zones.find(candidate => candidate.id === draft.zoneId) ?? null;
      entries.push({ id: draft.id, kind: draft.kind, name: draft.name, emphasis: "selected",
        route: procedureRoute(draft, { zone, fixes: this.procedures.fixes() }) });
    }
    return drawProcedures(context, project, view, entries, { fixes: fixIndex(fixes), selectedFixId, threeD, hits });
  }
}
