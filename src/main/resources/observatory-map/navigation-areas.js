/**
 * The Zones and Obstructions tabs of the Navigation drawer (docs/NAVIGATION.md#landing-zones,
 * docs/NAVIGATION.md#obstructions): their lists, details and editors.
 *
 * Each tab is an AreaPanel configured by a spec (zoneSpec or obstructionSpec) that knows its
 * form fields, validation and request body. The panel works through its host, the drawer
 * (navigation.js), which owns the polled lists, the management key, map placement, the delete
 * confirmation and the feedback line. Host methods used: isWritable(), submit(), setFeedback(),
 * startPlacement(), stopPlacement(), confirmDelete(), invalidated(), center(), refresh(),
 * scheduleLists(), listMessage(), placementPoint(), and the `scope`, `state` and `lists` fields.
 */

const worldLimit = 30_000_000;
const number = new Intl.NumberFormat(undefined, { maximumFractionDigits: 1 });
const idPattern = /^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$/;
const zoneCategories = new Map([["landing_pad", "Landing pad"], ["dock", "Dock"], ["base", "Base"], ["waypoint", "Waypoint"]]);

function finiteIn(value, minimum, maximum) {
  return Number.isFinite(value) && value >= minimum && value <= maximum;
}

function codePoints(text) {
  return [...text].length;
}

function readNumber(input) {
  return !input || input.value === "" ? null : input.valueAsNumber;
}

function writeNumber(input, value) {
  if (input) input.value = Number.isFinite(value) ? String(value) : "";
}

function categoryLabel(category) {
  return zoneCategories.get(category) ?? category.replaceAll("_", " ").replace(/^./, character => character.toUpperCase());
}

function label(name, input) {
  const element = document.createElement("label");
  element.textContent = name + " ";
  element.append(input);
  return element;
}

function numberInput(name, { min, max, required = false, placeholder = "" } = {}) {
  const input = document.createElement("input");
  input.type = "number";
  input.step = "any";
  input.name = name;
  if (min !== undefined) input.min = String(min);
  if (max !== undefined) input.max = String(max);
  input.required = required;
  if (placeholder) input.placeholder = placeholder;
  return input;
}

/** Validation of a landing zone draft; returns a sentence for people, or null. */
export function zoneProblem(zone) {
  if (!zone.name || codePoints(zone.name) > 48) return "Enter a name of up to 48 characters";
  if (![zone.x, zone.y, zone.z].every(value => finiteIn(value, -worldLimit, worldLimit))) return "Pick the zone's centre or enter X, Y and Z";
  if (!finiteIn(zone.radius, .5, 1024)) return "Use a radius from 0.5 to 1,024 blocks";
  if (zone.headingDegrees != null && !finiteIn(zone.headingDegrees, -360, 360)) return "Use a heading from −360° to 360°, or leave it empty";
  if (zone.maxTouchdownSpeed != null && !finiteIn(zone.maxTouchdownSpeed, 0, 1024)) {
    return "Use a touchdown speed from 0 to 1,024 blocks per second, or leave it empty";
  }
  return null;
}

/** The PUT body for a zone draft in `dimension`. */
export function zoneBody(zone, dimension, expectedRevision) {
  const body = { name: zone.name, category: zone.category, dimension, x: zone.x, y: zone.y, z: zone.z, radius: zone.radius,
    expectedRevision };
  if (zone.headingDegrees != null) body.headingDegrees = zone.headingDegrees;
  if (zone.maxTouchdownSpeed != null) body.maxTouchdownSpeed = zone.maxTouchdownSpeed;
  return body;
}

/** An obstruction draft's shape as the API describes it, ordering box corners. */
export function obstructionShape(draft) {
  if (draft.shapeType === "box") {
    return { type: "box", minX: Math.min(draft.ax, draft.bx), minY: draft.minY, minZ: Math.min(draft.az, draft.bz),
      maxX: Math.max(draft.ax, draft.bx), maxY: draft.maxY, maxZ: Math.max(draft.az, draft.bz) };
  }
  return { type: "cylinder", x: draft.cx, z: draft.cz, radius: draft.radius, minY: draft.minY, maxY: draft.maxY };
}

/** Validation of an obstruction draft; returns a sentence for people, or null. */
export function obstructionProblem(draft) {
  if (!draft.name || codePoints(draft.name) > 48) return "Enter a name of up to 48 characters";
  const coordinates = draft.shapeType === "box" ? [draft.ax, draft.az, draft.bx, draft.bz] : [draft.cx, draft.cz];
  if (!coordinates.every(value => finiteIn(value, -worldLimit, worldLimit))) {
    return draft.shapeType === "box" ? "Pick both corners on the map or enter their X and Z" : "Pick the centre on the map or enter X and Z";
  }
  if (!finiteIn(draft.minY, -worldLimit, worldLimit) || !finiteIn(draft.maxY, -worldLimit, worldLimit)) return "Enter the floor and ceiling Y";
  if (draft.minY > draft.maxY) return "The floor must not be above the ceiling";
  if (draft.maxY - draft.minY > 8192) return "Keep the height within 8,192 blocks";
  if (draft.shapeType === "box") {
    if (Math.abs(draft.ax - draft.bx) > 8192 || Math.abs(draft.az - draft.bz) > 8192) return "Keep each side within 8,192 blocks";
  } else if (!finiteIn(draft.radius, .5, 4096)) return "Use a radius from 0.5 to 4,096 blocks";
  if (draft.buffer != null && !finiteIn(draft.buffer, 0, 256)) return "Use a buffer from 0 to 256 blocks, or leave it empty for 4";
  return null;
}

/** The PUT body for an obstruction draft in `dimension`. */
export function obstructionBody(draft, dimension, expectedRevision) {
  const body = { name: draft.name, dimension, shape: obstructionShape(draft), expectedRevision };
  if (draft.buffer != null) body.buffer = draft.buffer;
  return body;
}

/** The editable draft for a saved obstruction. */
function obstructionDraft(saved) {
  const shape = saved.shape;
  const draft = { name: saved.name, buffer: saved.buffer, shapeType: shape.type, minY: shape.minY, maxY: shape.maxY,
    cx: null, cz: null, radius: 16, ax: null, az: null, bx: null, bz: null };
  if (shape.type === "box") Object.assign(draft, { ax: shape.minX, az: shape.minZ, bx: shape.maxX, bz: shape.maxZ });
  else Object.assign(draft, { cx: shape.x, cz: shape.z, radius: shape.radius });
  return draft;
}

function validShape(shape) {
  if (shape?.type === "cylinder") {
    return [shape.x, shape.z, shape.radius, shape.minY, shape.maxY].every(Number.isFinite) && shape.minY <= shape.maxY;
  }
  return shape?.type === "box" && [shape.minX, shape.minY, shape.minZ, shape.maxX, shape.maxY, shape.maxZ].every(Number.isFinite)
    && shape.minX <= shape.maxX && shape.minY <= shape.maxY && shape.minZ <= shape.maxZ;
}

/** Keeps saved landing zones the browser can draw. */
export function readZones(values, dimension) {
  return values.filter(zone => zone?.dimension === dimension && typeof zone.id === "string" && idPattern.test(zone.id)
    && typeof zone.name === "string" && typeof zone.category === "string" && Number.isSafeInteger(zone.revision)
    && [zone.x, zone.y, zone.z, zone.radius].every(Number.isFinite)
    && (zone.headingDegrees == null || Number.isFinite(zone.headingDegrees))
    && (zone.maxTouchdownSpeed == null || Number.isFinite(zone.maxTouchdownSpeed)))
    .sort((a, b) => a.name.localeCompare(b.name));
}

/** Keeps saved obstructions the browser can draw. */
export function readObstructions(values, dimension) {
  return values.filter(item => item?.dimension === dimension && typeof item.id === "string" && idPattern.test(item.id)
    && typeof item.name === "string" && Number.isSafeInteger(item.revision) && Number.isFinite(item.buffer)
    && validShape(item.shape)).sort((a, b) => a.name.localeCompare(b.name));
}

/** A landing zone's one-line description. */
export function describeZone(zone) {
  const parts = [categoryLabel(zone.category), "r " + number.format(zone.radius) + " b"];
  if (Number.isFinite(zone.headingDegrees)) parts.push(number.format(zone.headingDegrees) + "°");
  if (Number.isFinite(zone.maxTouchdownSpeed)) parts.push("≤ " + number.format(zone.maxTouchdownSpeed) + " b/s");
  return parts.join(" · ");
}

/** An obstruction's one-line description. */
export function describeObstruction(item) {
  const shape = item.shape;
  const size = shape.type === "cylinder" ? "Cylinder r " + number.format(shape.radius)
    : `Box ${number.format(shape.maxX - shape.minX)} × ${number.format(shape.maxZ - shape.minZ)}`;
  return `${size} · Y ${number.format(shape.minY)}–${number.format(shape.maxY)} · buffer ${number.format(item.buffer)}`;
}

/** Landing zones: centre, touchdown surface, radius, category, optional heading and speed cap. */
export const zoneSpec = {
  kind: "zone", noun: "landing zone", collection: "zones", title: "Landing zone",
  emptyText: "No landing zones in this dimension",
  build(form) {
    const category = document.createElement("select");
    category.name = "category";
    for (const [value, text] of zoneCategories) category.add(new Option(text, value));
    const coordinates = document.createElement("div");
    coordinates.className = "navigation-coordinates";
    coordinates.append(...["x", "y", "z"].map(axis => label(axis.toUpperCase(),
      numberInput(axis, { min: -worldLimit, max: worldLimit, required: true }))));
    const pick = document.createElement("button");
    Object.assign(pick, { type: "button", className: "button navigation-pick", textContent: "Pick centre on map" });
    pick.setAttribute("aria-pressed", "false");
    const sizes = document.createElement("div");
    sizes.className = "navigation-coordinates";
    sizes.append(label("Radius (b)", numberInput("radius", { min: .5, max: 1024, required: true })),
      label("Heading (°)", numberInput("headingDegrees", { min: -360, max: 360, placeholder: "Any" })),
      label("Touchdown ≤ (b/s)", numberInput("maxTouchdownSpeed", { min: 0, max: 1024, placeholder: "Any" })));
    form.append(label("Category", category), coordinates, pick, sizes);
    return { placements: [{ type: "zone", button: pick, label: "Click the map to place the zone's centre",
      apply: (draft, position) => Object.assign(draft, { x: position.x, y: position.y, z: position.z }) }] };
  },
  newDraft(position) {
    return { name: "", category: "landing_pad", x: position.x, y: position.y, z: position.z, radius: 8,
      headingDegrees: null, maxTouchdownSpeed: null };
  },
  draftOf(saved) {
    const { name, category, x, y, z, radius, headingDegrees, maxTouchdownSpeed } = saved;
    return { name, category, x, y, z, radius, headingDegrees: headingDegrees ?? null, maxTouchdownSpeed: maxTouchdownSpeed ?? null };
  },
  write(form, draft) {
    const select = form.elements.category;
    if (![...select.options].some(option => option.value === draft.category)) select.add(new Option(categoryLabel(draft.category), draft.category));
    select.value = draft.category;
    for (const field of ["x", "y", "z", "radius", "headingDegrees", "maxTouchdownSpeed"]) writeNumber(form.elements[field], draft[field]);
  },
  read(form, draft) {
    const values = { category: form.elements.category.value };
    for (const field of ["x", "y", "z", "radius", "headingDegrees", "maxTouchdownSpeed"]) values[field] = readNumber(form.elements[field]);
    return Object.assign(draft, values);
  },
  problem: zoneProblem,
  body: zoneBody,
  describe: describeZone,
  /** The zone as drawn while it is being edited. */
  preview(draft, id) {
    return zoneProblem({ ...draft, name: draft.name || "New zone" }) ? null : { ...draft, id: id ?? "", name: draft.name || "New zone" };
  }
};

/** Obstructions: a cylinder or a box between a floor and a ceiling, with a warning buffer. */
export const obstructionSpec = {
  kind: "obstruction", noun: "obstruction", collection: "obstructions", title: "Obstruction",
  emptyText: "No obstructions in this dimension",
  build(form) {
    const shape = document.createElement("select");
    shape.name = "shapeType";
    shape.add(new Option("Cylinder", "cylinder"));
    shape.add(new Option("Box", "box"));
    const button = text => {
      const element = document.createElement("button");
      Object.assign(element, { type: "button", className: "button navigation-pick", textContent: text });
      element.setAttribute("aria-pressed", "false");
      return element;
    };
    const centre = document.createElement("div");
    centre.className = "navigation-coordinates";
    centre.dataset.shape = "cylinder";
    centre.append(label("Centre X", numberInput("cx", { min: -worldLimit, max: worldLimit })),
      label("Centre Z", numberInput("cz", { min: -worldLimit, max: worldLimit })),
      label("Radius (b)", numberInput("radius", { min: .5, max: 4096 })));
    const pickCentre = button("Pick centre on map");
    pickCentre.dataset.shape = "cylinder";
    const corners = document.createElement("div");
    corners.className = "navigation-coordinates obstruction-corners";
    corners.dataset.shape = "box";
    corners.append(label("Corner 1 X", numberInput("ax", { min: -worldLimit, max: worldLimit })),
      label("Corner 1 Z", numberInput("az", { min: -worldLimit, max: worldLimit })),
      label("Corner 2 X", numberInput("bx", { min: -worldLimit, max: worldLimit })),
      label("Corner 2 Z", numberInput("bz", { min: -worldLimit, max: worldLimit })));
    const cornerActions = document.createElement("div");
    cornerActions.className = "navigation-actions";
    cornerActions.dataset.shape = "box";
    const pickA = button("Pick corner 1");
    const pickB = button("Pick corner 2");
    cornerActions.append(pickA, pickB);
    const heights = document.createElement("div");
    heights.className = "navigation-coordinates";
    heights.append(label("Floor Y", numberInput("minY", { min: -worldLimit, max: worldLimit, required: true })),
      label("Ceiling Y", numberInput("maxY", { min: -worldLimit, max: worldLimit, required: true })),
      label("Buffer (b)", numberInput("buffer", { min: 0, max: 256, placeholder: "4" })));
    form.append(label("Shape", shape), centre, pickCentre, corners, cornerActions, heights);
    const ground = (draft, position) => {
      if (!Number.isFinite(draft.minY)) draft.minY = Math.floor(position.y);
      if (!Number.isFinite(draft.maxY)) draft.maxY = draft.minY + 16;
    };
    return { placements: [
      { type: "obstruction-centre", button: pickCentre, label: "Click the map to place the obstruction's centre",
        apply: (draft, position) => { Object.assign(draft, { cx: position.x, cz: position.z }); ground(draft, position); } },
      { type: "obstruction-a", button: pickA, label: "Click the map to place the first corner",
        apply: (draft, position) => { Object.assign(draft, { ax: position.x, az: position.z }); ground(draft, position); },
        next: "obstruction-b" },
      { type: "obstruction-b", button: pickB, label: "Click the map to place the opposite corner",
        apply: (draft, position) => { Object.assign(draft, { bx: position.x, bz: position.z }); ground(draft, position); } }
    ] };
  },
  newDraft(position) {
    return { name: "", shapeType: "cylinder", cx: position.x, cz: position.z, radius: 16, ax: null, az: null, bx: null, bz: null,
      minY: null, maxY: null, buffer: null };
  },
  draftOf: obstructionDraft,
  write(form, draft) {
    form.elements.shapeType.value = draft.shapeType;
    for (const field of ["cx", "cz", "radius", "ax", "az", "bx", "bz", "minY", "maxY", "buffer"]) writeNumber(form.elements[field], draft[field]);
    this.layout(form, draft);
  },
  read(form, draft) {
    const values = { shapeType: form.elements.shapeType.value };
    for (const field of ["cx", "cz", "radius", "ax", "az", "bx", "bz", "minY", "maxY", "buffer"]) values[field] = readNumber(form.elements[field]);
    Object.assign(draft, values);
    this.layout(form, draft);
    return draft;
  },
  layout(form, draft) {
    for (const element of form.querySelectorAll("[data-shape]")) {
      element.hidden = element.dataset.shape !== draft.shapeType;
      // Hidden fields stay out of form validation, so the other shape's values can't block saving.
      for (const input of element.querySelectorAll("input")) input.disabled = element.hidden;
    }
  },
  firstPlacement: draft => draft.shapeType === "box" ? "obstruction-a" : "obstruction-centre",
  problem: obstructionProblem,
  body: obstructionBody,
  describe: describeObstruction,
  /** The obstruction as drawn while it is being edited. */
  preview(draft, id) {
    if (obstructionProblem({ ...draft, name: draft.name || "New obstruction" })) return null;
    return { id: id ?? "", name: draft.name || "New obstruction", buffer: draft.buffer ?? 4, shape: obstructionShape(draft) };
  }
};

/** One tab: its list, the selected item's details and the editor. */
export class AreaPanel {
  /**
   * @param {object} spec zoneSpec or obstructionSpec
   * @param {object} host the Navigation drawer
   * @param {string} prefix element ID prefix: "zone" or "obstruction"
   */
  constructor(spec, host, prefix) {
    this.spec = spec;
    this.host = host;
    const ids = ["new", "list", "empty", "detail", "title", "description", "focus", "edit", "form", "cancel", "delete", "usage"];
    this.ui = Object.fromEntries(ids.map(id => [id, document.getElementById(`${prefix}-${id}`)]));
    this.selected = null;
    this.editor = null;
    this.rows = new Map();
    const fields = this.ui.form.querySelector(".area-fields");
    const { placements } = spec.build(fields);
    this.placements = new Map(placements.map(placement => [placement.type, placement]));
    this.bind();
  }

  bind() {
    const { ui } = this;
    ui.new.addEventListener("click", () => this.edit());
    ui.edit.addEventListener("click", () => this.edit(this.selectedItem()));
    ui.focus.addEventListener("click", () => {
      const item = this.selectedItem();
      if (item) this.host.center(this.spec.kind === "zone" ? item : this.centreOf(item));
    });
    ui.cancel.addEventListener("click", () => this.close(true));
    ui.delete.addEventListener("click", () => {
      if (this.editor?.id) this.host.confirmDelete(this.spec.kind, this.savedItem(this.editor.id));
    });
    for (const placement of this.placements.values()) {
      placement.button.addEventListener("click", () => {
        if (this.host.state.placement === placement.type) this.host.stopPlacement();
        else this.place(placement.type);
      });
    }
    ui.form.addEventListener("input", () => this.readForm());
    ui.form.addEventListener("change", () => this.readForm());
    ui.form.addEventListener("submit", event => {
      event.preventDefault();
      this.save();
    });
  }

  items() {
    return this.host.state[this.spec.collection];
  }

  savedItem(id) {
    return this.items().find(item => item.id === id) ?? null;
  }

  selectedItem() {
    return this.savedItem(this.selected);
  }

  centreOf(item) {
    const shape = item.shape;
    if (!shape) return item;
    return shape.type === "cylinder" ? { x: shape.x, y: shape.maxY, z: shape.z }
      : { x: (shape.minX + shape.maxX) / 2, y: shape.maxY, z: (shape.minZ + shape.maxZ) / 2 };
  }

  /** Items to draw, with the editor's draft in place of its saved version. */
  drawable() {
    const items = this.items().filter(item => item.id !== this.editor?.id);
    const preview = this.editor ? this.spec.preview(this.editor.draft, this.editor.id) : null;
    if (preview) items.push(preview);
    return items;
  }

  /** The highlighted item: the one being edited or the selected one. */
  highlighted() {
    return this.editor ? this.editor.id ?? "" : this.selected;
  }

  select(id, center = false) {
    const item = this.savedItem(id);
    if (!item) return false;
    this.selected = id;
    this.host.selection = { kind: this.spec.kind, id };
    if (center) this.host.center(this.spec.kind === "zone" ? item : this.centreOf(item));
    this.host.refresh();
    this.host.invalidated();
    return true;
  }

  reset() {
    this.selected = null;
    this.editor = null;
  }

  edit(saved) {
    if (!this.host.isWritable()) return;
    const position = this.host.placementPoint(null) ?? { x: 0, y: 64, z: 0 };
    const draft = saved ? this.spec.draftOf(saved) : this.spec.newDraft(position);
    this.editor = { id: saved?.id, revision: saved?.revision ?? 0, draft };
    this.ui.form.elements.name.value = draft.name;
    this.spec.write(this.ui.form, draft);
    this.host.setFeedback("");
    this.host.refresh();
    this.host.invalidated();
    if (saved) this.ui.form.elements.name.focus();
    else this.place(this.spec.firstPlacement?.(draft) ?? this.placements.keys().next().value);
  }

  readForm() {
    const editor = this.editor;
    if (!editor) return;
    editor.draft.name = this.ui.form.elements.name.value.trim();
    this.spec.read(this.ui.form, editor.draft);
    this.host.invalidated();
  }

  place(type) {
    const placement = this.placements.get(type);
    if (!placement || !this.editor) return;
    this.host.startPlacement({ type, button: placement.button, label: placement.label, place: position => {
      this.readForm();
      placement.apply(this.editor.draft, position);
      this.spec.write(this.ui.form, this.editor.draft);
      this.host.invalidated();
      if (placement.next && !Number.isFinite(this.editor.draft.bx)) this.place(placement.next);
      else (this.editor.draft.name ? placement.button : this.ui.form.elements.name).focus();
    } });
  }

  close(returnFocus = false) {
    this.host.stopPlacement();
    this.editor = null;
    this.host.setFeedback("");
    this.host.refresh();
    this.host.invalidated();
    if (returnFocus) this.ui.new.focus();
  }

  async save() {
    const editor = this.editor;
    if (!editor) return;
    this.readForm();
    const problem = this.spec.problem(editor.draft);
    if (problem) {
      this.host.setFeedback(problem, "error");
      return;
    }
    const id = editor.id ?? crypto.randomUUID();
    const { dimension } = this.host.scope;
    const body = this.spec.body(editor.draft, dimension, editor.revision);
    const response = await this.host.submit(`/api/v1/${this.spec.collection}/${id}`, "PUT", body);
    if (!response || response.status < 200 || response.status >= 300) return;
    const saved = response.data;
    if (saved?.id === id && Number.isSafeInteger(saved.revision)) {
      const list = this.host.readArea(this.spec.collection, [...this.items().filter(item => item.id !== id), saved], dimension);
      this.host.state[this.spec.collection] = list;
    }
    this.host.lists[this.spec.collection].etag = null;
    this.selected = id;
    this.host.selection = { kind: this.spec.kind, id };
    this.close(true);
    this.host.setFeedback(this.spec.title + " saved", "live");
    this.host.scheduleLists(0);
  }

  /** Deletes a confirmed item. A zone that an approach uses stays, with the server's reason. */
  async remove(record) {
    const path = `/api/v1/${this.spec.collection}/${record.id}?expectedRevision=${record.revision}`;
    const response = await this.host.submit(path, "DELETE");
    if (response?.status === 409 && this.spec.kind === "zone") {
      const users = this.host.approachesUsing(record.id);
      if (users.length) this.host.setFeedback(`${response.text} Used by ${users.join(", ")}.`, "error");
      return;
    }
    if (response?.status !== 204) return;
    this.host.state[this.spec.collection] = this.items().filter(item => item.id !== record.id);
    if (this.selected === record.id) this.selected = null;
    this.host.lists[this.spec.collection].etag = null;
    this.close(true);
    this.host.setFeedback(this.spec.title + " deleted");
    this.host.scheduleLists(0);
  }

  render() {
    const { ui, host, spec } = this;
    const writable = host.isWritable();
    const available = host.lists[spec.collection].status === 200;
    const editor = this.editor;
    const selected = this.selectedItem();
    if (this.selected && !selected) this.selected = null;
    ui.new.hidden = !host.scope.manage;
    ui.new.disabled = !writable || !available || !!editor;
    ui.form.hidden = !editor;
    ui.detail.hidden = !selected || !!editor;
    ui.edit.hidden = !host.scope.manage;
    ui.edit.disabled = !writable;
    ui.delete.hidden = !editor?.id;
    ui.form.querySelector('button[type="submit"]').disabled = !writable;
    const items = this.items();
    const ids = new Set(items.map(item => item.id));
    for (const [id, row] of this.rows) {
      if (ids.has(id)) continue;
      row.remove();
      this.rows.delete(id);
    }
    for (const [index, item] of items.entries()) {
      let row = this.rows.get(item.id);
      if (!row) {
        row = document.createElement("li");
        const button = document.createElement("button");
        button.type = "button";
        const icon = document.createElement("span");
        icon.className = spec.kind + "-swatch";
        icon.setAttribute("aria-hidden", "true");
        button.append(icon, document.createElement("b"), document.createElement("small"));
        button.addEventListener("click", () => this.select(item.id, true));
        row.append(button);
        this.rows.set(item.id, row);
      }
      const [, name, detail] = row.firstElementChild.children;
      if (name.textContent !== item.name) name.textContent = name.title = item.name;
      const description = spec.describe(item);
      if (detail.textContent !== description) detail.textContent = description;
      row.firstElementChild.setAttribute("aria-pressed", String(this.selected === item.id));
      if (ui.list.children[index] !== row) ui.list.insertBefore(row, ui.list.children[index] ?? null);
    }
    ui.empty.hidden = items.length > 0 || !!editor;
    ui.empty.textContent = host.listMessage(spec.collection, spec.emptyText);
    if (selected) {
      ui.title.textContent = selected.name;
      ui.description.textContent = spec.describe(selected);
    }
    if (ui.usage) {
      const id = editor?.id ?? (editor ? null : this.selected);
      const users = id ? host.approachesUsing(id) : [];
      ui.usage.hidden = !users.length;
      ui.usage.textContent = users.length ? "Used by " + users.join(", ") : "";
    }
  }
}
