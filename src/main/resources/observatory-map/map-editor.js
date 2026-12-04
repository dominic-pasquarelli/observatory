/**
 * Direct editing on the map with the management link (docs/NAVIGATION.md#edit-on-the-map).
 *
 * Select an item on the map, then drag its handles or nudge it with the keys. The selection is
 * the drawer's (navigation.js `selection`): a waypoint, an approach gate, a landing zone or an
 * obstruction. While a form in the drawer holds a draft (a new item or an edit in progress), that
 * draft is what the handles and keys change, and the form's Save keeps it. Otherwise a drag saves
 * the saved item when the pointer is released, and consecutive nudges save together once the keys
 * are idle; a refused save puts the item back and shows the server's reason. Saved edits can be
 * undone and redone unless someone else has saved the item since.
 *
 * While the airfield form is open, a click on a landing zone ticks it. While a SID or STAR point or
 * an approach gate is being edited, a click on a saved waypoint makes it that point's fix.
 *
 * The rules (snapping, arcs, nudge axes, readouts, undo) are map-edit.js. This module holds the
 * pointer, keyboard, drawing and saving, and works through its host, the Navigation drawer:
 * `state`, `scope`, `lists`, `ui`, `areas`, `airfields`, `operation`, `editHold`, `listFeed`, `selected()`, `submit()`,
 * `setFeedback()`, `readList()`, `readArea()`, `refresh()`, `invalidated()`, `scheduleLists()`, `hit()`,
 * `fixUsersOf()`, `fixChoices()`, `deselect()`, `renderGateEditor()` and `renderProfile()`.
 * Nothing here requests animation frames: the map redraws only on input or data changes.
 */
import { circlePoints } from "./navigation-geometry.js";
import { mapLabel, visible } from "./navigation-draw.js";
import { obstructionBody, obstructionSpec, zoneBody, zoneSpec } from "./navigation-areas.js";
import { gateBody } from "./navigation.js";
import { describeUsers, zoneOwner } from "./procedures.js";
import {
  EditHistory, arcCircles, axisVectors, boxCorners, centreOf, circleConstraint, cursorText, describeHeight, dragGeometry,
  editReadout, formatCoordinate, gripOffset, handleRadii, heightRate, hitHandle, hitRadius, legFrom, nudgeAxis, nudgeGeometry,
  nudgeIdleMillis, previousRoutePoint, sameGeometry, showsHeight, tapRadii, validGeometry, waypointSignature
} from "./map-edit.js";

const handleColor = "#ffd23f";
const outlineColor = "#10191f";
const blockedColor = "#8b989f";
const draftHint = "Handles and keys change the form. Save it to keep the change.";
const savedHint = "Drag a handle to edit; it saves when you let go. Shift+drag, or the ◆ grip in 3D, sets the height. "
  + "Arrow keys and Page Up/Down nudge. Ctrl+Z undoes.";
const fixGateBlocked = "This gate follows its fix, so only its height changes here. Move the fix's waypoint to move it";

function pointOf({ x, y, z }) {
  return { x, y, z };
}

function succeeded(response) {
  return !!response && response.status >= 200 && response.status < 300;
}

function sleep(milliseconds) {
  return new Promise(resolve => setTimeout(resolve, milliseconds));
}

/** The geometry of a landing zone or obstruction draft from the Zones and Obstructions forms. */
function draftGeometry(kind, draft) {
  if (kind === "zone") return { x: draft.x, y: draft.y, z: draft.z, radius: draft.radius };
  if (draft.shapeType === "box") {
    return { minX: Math.min(draft.ax, draft.bx), maxX: Math.max(draft.ax, draft.bx), minZ: Math.min(draft.az, draft.bz),
      maxZ: Math.max(draft.az, draft.bz), minY: draft.minY, maxY: draft.maxY };
  }
  return { x: draft.cx, z: draft.cz, radius: draft.radius, minY: draft.minY, maxY: draft.maxY };
}

function applyDraft(kind, draft, geometry) {
  if (kind === "zone") Object.assign(draft, geometry);
  else if (draft.shapeType === "box") {
    Object.assign(draft, { ax: geometry.minX, az: geometry.minZ, bx: geometry.maxX, bz: geometry.maxZ, minY: geometry.minY,
      maxY: geometry.maxY });
  } else Object.assign(draft, { cx: geometry.x, cz: geometry.z, radius: geometry.radius, minY: geometry.minY, maxY: geometry.maxY });
}

function obstructionGeometry(shape) {
  if (shape.type === "box") {
    const { minX, maxX, minZ, maxZ, minY, maxY } = shape;
    return { minX, maxX, minZ, maxZ, minY, maxY };
  }
  return { x: shape.x, z: shape.z, radius: shape.radius, minY: shape.minY, maxY: shape.maxY };
}

function obstructionShape(type, geometry) {
  return type === "box" ? { type, ...geometry } : { type, x: geometry.x, z: geometry.z, radius: geometry.radius,
    minY: geometry.minY, maxY: geometry.maxY };
}

export class MapEditor {
  /**
   * @param {object} options
   * @param options.navigation the Navigation drawer (navigation.js)
   * @param {HTMLCanvasElement} options.canvas the map canvas
   * @param {{readout: HTMLElement, status: HTMLElement, deselect: HTMLButtonElement}} options.elements the cursor
   *   and drag readout, the selection line in the drawer (a title and a hint), and its Deselect button
   * @param {(point: {x: number, y: number, z: number}) => {x: number, y: number}} options.project world to viewport
   * @param {(point: {x: number, y: number}, y: number) => {x: number, y: number, z: number}|null} options.unproject the
   *   world point under a viewport point, on the horizontal plane at `y`
   * @param {(point: {x: number, y: number}) => {x: number, y: number, z: number}} options.terrainPoint the terrain
   *   point under a viewport point, as placing an item finds it
   * @param {(x: number, z: number) => number|null} options.groundAt sampled ground height, or null
   * @param {() => boolean} options.threeD whether the view uses height
   * @param {() => number} options.scale map pixels per block
   */
  constructor({ navigation, canvas, elements, project, unproject, terrainPoint, groundAt, threeD, scale }) {
    Object.assign(this, { navigation, canvas, elements, project, unproject, terrainPoint, groundAt, threeD, scale });
    this.history = new EditHistory();
    this.drafts = { owner: null, undo: [], redo: [] };
    this.grabbed = null;
    this.pending = null;
    this.saving = null;
    this.queue = Promise.resolve();
    this.queued = 0;
    // Per item key: the newest geometry waiting to be saved, and a count a refused save raises so
    // the saves queued behind it are skipped.
    this.unsaved = new Map();
    this.refusals = new Map();
    this.cursor = null;
    this.hovered = null;
    this.pointerType = "mouse";
    this.scopeKey = "";
    canvas.addEventListener("pointerdown", event => { this.pointerType = event.pointerType || "mouse"; }, { capture: true });
    elements.deselect.addEventListener("click", () => {
      this.flushPending();
      this.navigation.deselect();
    });
  }

  /** Whether an edit is being dragged, waiting for the keys to go idle, or saving. */
  get busy() {
    return !!this.grabbed?.session || !!this.pending || this.queued > 0;
  }

  // Items: what a handle or key changes. Saved items preview on the map and save to the server;
  // draft items write into their open form.

  waypointItem(id) {
    const nav = this.navigation;
    const find = () => nav.state.markers.find(marker => marker.source === "manual" && marker.id === id && marker.expiresAt == null);
    const marker = find();
    if (!marker) return null;
    return {
      ref: { kind: "waypoint", id }, key: "waypoint:" + id, name: marker.label, shape: "point", draft: false,
      read: () => { const current = find(); return current ? pointOf(current) : null; },
      preview: geometry => this.previewWaypoint(id, geometry),
      revision: () => waypointSignature(find()),
      save: geometry => this.saveWaypoint(id, geometry)
    };
  }

  gateItem(approachId, index) {
    const nav = this.navigation;
    const find = () => nav.state.approaches.find(approach => approach.id === approachId);
    const approach = find();
    const gate = approach?.gates[index];
    if (!gate) return null;
    return {
      ref: { kind: "gate", approachId, index }, key: `gate:${approachId}:${index}`,
      name: `Gate ${index + 1} (${gate.name}) of ${approach.name}`, shape: "point", draft: false,
      read: () => { const current = find()?.gates[index]; return current ? pointOf(current) : null; },
      preview: geometry => this.previewGate(approachId, index, geometry),
      revision: () => find()?.gates[index] ? find().revision : undefined,
      save: geometry => this.saveGate(approachId, index, geometry)
    };
  }

  areaItem(kind, id) {
    const nav = this.navigation;
    const collection = kind === "zone" ? "zones" : "obstructions";
    const find = () => nav.state[collection].find(item => item.id === id);
    const record = find();
    if (!record) return null;
    const geometry = current => kind === "zone" ? { x: current.x, y: current.y, z: current.z, radius: current.radius }
      : obstructionGeometry(current.shape);
    return {
      ref: { kind, id }, key: `${kind}:${id}`, name: record.name, draft: false,
      shape: kind === "zone" ? "zone" : record.shape.type,
      read: () => { const current = find(); return current ? geometry(current) : null; },
      preview: value => this.previewArea(kind, id, value),
      revision: () => find()?.revision,
      save: value => this.saveArea(kind, id, value)
    };
  }

  /** The draft the open waypoint form holds. */
  waypointDraftItem() {
    const nav = this.navigation;
    const editor = nav.state.waypointEditor;
    return {
      ref: { kind: "draft" }, key: "draft:waypoint", owner: editor, name: editor.label || "New waypoint", shape: "point", draft: true,
      read: () => pointOf(editor),
      preview: geometry => {
        if (nav.state.waypointEditor !== editor) return;
        Object.assign(editor, pointOf(geometry));
        const form = nav.ui["waypoint-form"];
        for (const axis of ["x", "y", "z"]) form.elements.namedItem(axis).value = String(geometry[axis]);
        nav.invalidated();
      }
    };
  }

  /** The gate the approach form is editing. */
  gateDraftItem() {
    const nav = this.navigation;
    const editor = nav.state.approachEditor;
    const index = editor.gateIndex;
    const gate = editor.gates[index];
    return {
      ref: { kind: "draft" }, key: "draft:gate", owner: gate, name: `Gate ${index + 1} (${gate.name || "New gate"})`, shape: "point",
      draft: true,
      read: () => pointOf(gate),
      preview: geometry => {
        if (nav.state.approachEditor !== editor || editor.gates[editor.gateIndex] !== gate) return;
        Object.assign(gate, pointOf(geometry));
        nav.renderGateEditor();
        nav.renderProfile();
        nav.invalidated();
      }
    };
  }

  /** The landing zone or obstruction the Zones or Obstructions form is editing. */
  areaDraftItem(kind) {
    const nav = this.navigation;
    const panel = nav.areas[kind];
    const editor = panel.editor;
    const draft = editor.draft;
    return {
      ref: { kind: "draft" }, key: "draft:" + kind, owner: editor, draft: true,
      name: draft.name || (kind === "zone" ? "New zone" : "New obstruction"),
      shape: kind === "zone" ? "zone" : draft.shapeType === "box" ? "box" : "cylinder",
      read: () => draftGeometry(kind, draft),
      preview: geometry => {
        if (panel.editor !== editor) return;
        applyDraft(kind, draft, geometry);
        panel.spec.write(panel.ui.form, draft);
        nav.invalidated();
      }
    };
  }

  /** The new fix the SID or STAR editor is placing. */
  fixDraftItem() {
    const nav = this.navigation;
    const procedures = nav.airfields.procedures;
    const editor = procedures.editor;
    const fix = editor.newFix;
    return {
      ref: { kind: "draft" }, key: "draft:fix", owner: fix, name: fix.name || "New fix", shape: "point", draft: true,
      read: () => pointOf(fix),
      preview: geometry => {
        if (procedures.editor !== editor || editor.newFix !== fix) return;
        Object.assign(fix, pointOf(geometry));
        procedures.writeNewFix();
        nav.invalidated();
      }
    };
  }

  /** Recreates a saved item from an undo entry's reference, or null when it no longer exists. */
  itemFor(ref) {
    if (ref.kind === "waypoint") return this.waypointItem(ref.id);
    if (ref.kind === "gate") return this.gateItem(ref.approachId, ref.index);
    if (ref.kind === "zone" || ref.kind === "obstruction") return this.areaItem(ref.kind, ref.id);
    return null;
  }

  // The subject: what is selected or being edited, its handles' geometry and how it may move.

  lists() {
    const { state } = this.navigation;
    return { procedures: state.procedures, approaches: state.approaches, zones: state.zones, fixes: state.fixes };
  }

  /** The waypoint constraint and fix users, shared by waypoints and the fix gates that move them. */
  fixDetails(id, position) {
    const nav = this.navigation;
    const users = nav.fixUsersOf(id);
    const constraint = circleConstraint(arcCircles({ kind: "fix", id, x: position.x, z: position.z }, this.lists()));
    return { users, constraint, previous: previousRoutePoint(id, this.lists()) };
  }

  /**
   * The selected item or the open draft, with the geometry its handles sit on and how each role
   * changes it; null when there is nothing to show. `editable` says whether handles and keys apply.
   */
  subject() {
    const nav = this.navigation;
    const { state, ui } = nav;
    if (!nav.scope.active || !nav.scope.dimension) return null;
    const procedures = nav.airfields.procedures;
    const free = circleConstraint([]);
    let subject = null;
    if (nav.airfields.editor) return null;
    if (procedures.editor) {
      const fix = procedures.editor.newFix;
      if (!fix || !validGeometry(pointOf(fix))) return null;
      const item = this.fixDraftItem();
      subject = { key: item.key, title: item.name, shape: "point", geometry: item.read(), move: item, vertical: item,
        constraint: free, layer: true };
    } else if (state.waypointEditor) {
      const item = this.waypointDraftItem();
      const geometry = item.read();
      if (!validGeometry(geometry)) return null;
      const details = state.waypointEditor.id ? this.fixDetails(state.waypointEditor.id, geometry) : null;
      subject = { key: item.key, title: item.name, shape: "point", geometry, move: item, vertical: item,
        constraint: details?.constraint ?? free, previous: details?.previous, layer: ui["map-waypoints"].checked };
    } else if (state.approachEditor) {
      const editor = state.approachEditor;
      const gate = editor.gates[editor.gateIndex];
      const geometry = gate && pointOf(gate);
      if (!validGeometry(geometry)) return null;
      const item = this.gateDraftItem();
      const constraint = circleConstraint(arcCircles({ kind: "gate", gates: editor.gates, index: editor.gateIndex,
        name: editor.name || "this approach" }));
      subject = { key: item.key, title: item.name, shape: "point", geometry, move: gate.fixId ? null : item, vertical: item,
        blocked: gate.fixId ? fixGateBlocked : null, constraint, layer: ui["map-approaches"].checked,
        previous: editor.gates[editor.gateIndex - 1] ?? null };
    } else {
      const kind = ["zone", "obstruction"].find(name => nav.areas[name].editor);
      if (kind) {
        const item = this.areaDraftItem(kind);
        const geometry = item.read();
        if (!validGeometry(geometry)) return null;
        const id = nav.areas[kind].editor.id;
        const constraint = kind === "zone" && id
          ? circleConstraint(arcCircles({ kind: "zone", id, x: geometry.x, z: geometry.z }, this.lists())) : free;
        subject = { key: item.key, title: item.name, shape: item.shape, geometry, move: item, vertical: item, constraint,
          layer: ui[kind === "zone" ? "map-zones" : "map-obstructions"].checked };
      } else subject = this.selectedSubject(free);
    }
    if (!subject) return null;
    if (subject.constraint?.type === "locked") subject.blocked = subject.constraint.reason;
    subject.draft = !!subject.vertical?.draft;
    subject.editable = !!(nav.scope.manage && !nav.placement && (subject.move || subject.vertical));
    return subject;
  }

  /** The saved item the drawer has selected, if it still exists. */
  selectedSubject(free) {
    const nav = this.navigation;
    const { state, ui } = nav;
    const selection = nav.selected();
    if (!selection) return null;
    if (selection.kind === "waypoint") {
      const marker = state.markers.find(candidate => candidate.source + "/" + candidate.id === selection.id);
      if (!marker) return null;
      const item = marker.source === "manual" && marker.expiresAt == null ? this.waypointItem(marker.id) : null;
      const details = item ? this.fixDetails(marker.id, marker) : null;
      const users = details?.users ?? [];
      return { key: item?.key ?? "marker:" + selection.id, title: marker.label, shape: "point", geometry: pointOf(marker),
        move: item, vertical: item, constraint: details?.constraint ?? free, previous: details?.previous,
        note: users.length ? "Fix for " + describeUsers(users) : "",
        layer: ui["map-waypoints"].checked || ui["map-procedures"].checked && users.length > 0 };
    }
    if (selection.kind === "gate") {
      const approach = state.approaches.find(candidate => candidate.id === selection.approachId);
      const gate = approach?.gates[selection.index];
      if (!gate) return null;
      const item = this.gateItem(approach.id, selection.index);
      const subject = { key: item.key, title: `${approach.name} · gate ${selection.index + 1} (${gate.name})`, shape: "point",
        geometry: pointOf(gate), vertical: item, layer: ui["map-approaches"].checked,
        previous: approach.gates[selection.index - 1] ?? null };
      if (gate.fixId) {
        // The gate's X and Z are its fix's: the horizontal handle moves that waypoint, the vertical one the gate's own Y.
        const fix = this.waypointItem(gate.fixId);
        const details = fix ? this.fixDetails(gate.fixId, fix.read()) : null;
        const users = details?.users ?? [];
        Object.assign(subject, { move: fix, constraint: details?.constraint ?? free,
          note: fix ? `Moves fix ${fix.name}${users.length ? ", used by " + describeUsers(users) : ""}` : "",
          blocked: fix ? null : "This gate's fix isn't a saved waypoint in this dimension, so only its height changes here" });
      } else {
        Object.assign(subject, { move: item, constraint: circleConstraint(arcCircles({ kind: "gate", gates: approach.gates,
          index: selection.index, name: approach.name })) });
      }
      return subject;
    }
    if (selection.kind === "zone" || selection.kind === "obstruction") {
      const item = this.areaItem(selection.kind, selection.id);
      if (!item) return null;
      const geometry = item.read();
      const constraint = selection.kind === "zone"
        ? circleConstraint(arcCircles({ kind: "zone", id: selection.id, x: geometry.x, z: geometry.z }, this.lists())) : free;
      return { key: item.key, title: item.name, shape: item.shape, geometry, move: item, vertical: item, constraint,
        layer: ui[selection.kind === "zone" ? "map-zones" : "map-obstructions"].checked };
    }
    return null;
  }

  /** The item a handle role changes. */
  itemForRole(subject, role) {
    return role === "vertical" || role === "ceiling" ? subject.vertical : subject.move;
  }

  /** Each handle of `subject` with its world anchor and viewport position. */
  handlesOf(subject) {
    const { shape, geometry } = subject;
    const centre = centreOf(shape, geometry);
    const at = (role, world, extra = {}) => ({ role, world, ...this.project(world), ...extra });
    const handles = [at("move", centre, { blocked: !subject.move || !!subject.blocked })];
    if (shape === "zone" || shape === "cylinder") handles.push(at("radius", { x: centre.x + geometry.radius, y: centre.y, z: centre.z }));
    if (shape === "box") for (const corner of boxCorners(geometry)) handles.push(at("corner", corner, { corner: corner.corner }));
    if (this.threeD() && subject.vertical) {
      const up = axisVectors(this.project, centre).y;
      if (showsHeight(up)) {
        const origin = this.project(centre);
        const length = Math.hypot(up.dx, up.dy);
        handles.push({ role: shape === "cylinder" || shape === "box" ? "ceiling" : "vertical", world: centre, anchor: origin,
          x: origin.x + up.dx / length * gripOffset, y: origin.y + up.dy / length * gripOffset });
      }
    }
    return handles;
  }

  /** The handle under viewport `point`, for a pointer of `pointerType`. */
  handleAt(subject, point, pointerType = this.pointerType) {
    if (!subject?.editable || !subject.layer) return null;
    return hitHandle(this.handlesOf(subject), point, hitRadius(pointerType, handleRadii));
  }

  /** The radius for selecting an item with the last pointer used. */
  tapRadius() {
    return hitRadius(this.pointerType, tapRadii);
  }

  // Pointer input: bindCameraInput (camera.js) offers each pointer-down to grab().

  /**
   * Claims a pointer-down on a handle of the selected item. Returns null to let the camera pan,
   * or the drag's `{move, end, cancel}`. Shift on the item itself changes its height.
   */
  grab(point, event) {
    this.checkScope();
    const subject = this.subject();
    const handle = this.handleAt(subject, point, event.pointerType || "mouse");
    if (!handle) return null;
    const role = event.shiftKey && handle.role === "move" ? "vertical" : handle.role;
    const grabbed = { subject, handle, role, start: point, session: null, cancelled: false };
    this.grabbed = grabbed;
    return {
      move: (position, moveEvent) => this.dragMove(grabbed, position, moveEvent),
      end: (position, endEvent) => this.dragEnd(grabbed, position, endEvent),
      cancel: () => this.dragCancel(grabbed)
    };
  }

  /** Starts the edit a grab makes once the pointer moves, or explains why it can't. */
  beginDrag(grabbed) {
    const { subject, handle, role } = grabbed;
    const item = this.itemForRole(subject, role);
    const blocked = role === "move" ? subject.blocked ?? (item ? null : "This can't move sideways") : item ? null : "This can't change here";
    if (blocked) return { blocked };
    if (this.saving === item.key) return { blocked: "Saving the last change…" };
    // Nudges waiting to be saved for another item are saved first; for the same item, this drag continues them.
    const continuing = this.pending?.item.key === item.key ? this.pending : null;
    if (continuing) this.stopPendingTimer();
    else this.flushPending();
    const start = item.read();
    if (!validGeometry(start)) return { blocked: "This can't change here" };
    const plane = handle.world.y;
    const startShape = item.shape;
    const session = { item, role, shape: startShape, start, current: start, before: continuing?.before ?? start,
      grab: this.unproject(grabbed.start, plane) ?? handle.world, plane, corner: handle.corner,
      constraint: role === "move" ? subject.constraint : null, vertical: axisVectors(this.project, handle.world).y,
      fallback: heightRate(this.scale()), groundAt: (x, z) => this.groundAt(x, z), subject };
    if (continuing) this.pending = null;
    if (!item.draft) this.hold(true);
    return session;
  }

  dragMove(grabbed, point, event) {
    if (grabbed.cancelled) return;
    grabbed.session ??= this.beginDrag(grabbed);
    const session = grabbed.session;
    if (session.blocked) {
      this.showReadout(session.blocked);
      return;
    }
    const delta = { x: point.x - grabbed.start.x, y: point.y - grabbed.start.y };
    const geometry = dragGeometry(session, this.unproject(point, session.plane), delta, event.altKey);
    session.free = event.altKey;
    if (!sameGeometry(geometry, session.current)) {
      session.current = geometry;
      session.item.preview(geometry);
    }
    this.showReadout(this.readoutFor(session, geometry));
    this.navigation.invalidated();
  }

  dragEnd(grabbed) {
    const session = grabbed.session;
    if (this.grabbed === grabbed) this.grabbed = null;
    if (!session || session.blocked || grabbed.cancelled) {
      if (session?.blocked) this.navigation.setFeedback(session.blocked, "error");
      return;
    }
    this.finish(session);
  }

  dragCancel(grabbed) {
    if (this.grabbed === grabbed) this.grabbed = null;
    if (grabbed.cancelled) return;
    grabbed.cancelled = true;
    const session = grabbed.session;
    if (!session || session.blocked) return;
    session.item.preview(session.start);
    if (session.before !== session.start && !session.item.draft) {
      // The nudges this drag continued are still to be saved.
      this.finish({ ...session, current: session.start });
      return;
    }
    if (!session.item.draft) this.hold(false);
    this.navigation.refresh();
    this.navigation.invalidated();
  }

  /** Keeps a finished drag or nudge: in the draft's undo list, or by saving the saved item. */
  finish(session) {
    const { item, before, current } = session;
    this.navigation.refresh();
    this.navigation.invalidated();
    if (item.draft) {
      if (!sameGeometry(before, current)) this.recordDraft(item, before, current);
      return;
    }
    if (sameGeometry(before, current)) {
      this.hold(false);
      return;
    }
    this.commit(item, before, current);
  }

  hover(point) {
    const handle = point ? this.handleAt(this.subject(), point, "mouse") : null;
    const role = handle?.role ?? "";
    if ((this.canvas.dataset.handle ?? "") !== role) {
      if (role) this.canvas.dataset.handle = role;
      else delete this.canvas.dataset.handle;
    }
    const hovered = handle ? handle.role + (handle.corner ?? "") : null;
    if (hovered !== this.hovered) {
      this.hovered = hovered;
      this.navigation.invalidated();
    }
    return !!handle;
  }

  /** The pointer moved over the map (or left it, with null): updates the cursor readout. */
  pointer(point) {
    this.cursor = point;
    if (!this.grabbed?.session && !this.pending) this.showReadout(this.cursorReadout());
  }

  cursorReadout() {
    const nav = this.navigation;
    if (!this.cursor || !nav.scope.manage || !nav.scope.active || !(nav.placement || this.subject()?.editable)) return "";
    const position = this.terrainPoint(this.cursor);
    if (!position) return "";
    return cursorText(position, this.groundAt(position.x, position.z));
  }

  readoutFor(session, geometry) {
    const { subject, shape, role } = session;
    const centre = centreOf(shape, geometry);
    const point = shape === "point" || shape === "zone" ? geometry : centre;
    return editReadout({ shape, role, geometry, ground: this.groundAt(centre.x, centre.z), free: session.free,
      leg: role === "move" || role === "vertical" ? legFrom(subject.previous, point) : null, constraint: session.constraint,
      note: role === "move" ? subject.note && subject.move !== subject.vertical ? subject.note : "" : "" });
  }

  showReadout(text) {
    const readout = this.elements.readout;
    if (readout.textContent !== text) readout.textContent = text;
    readout.hidden = !text;
  }

  // Keys: bindCameraInput offers each key press outside text fields to key() first.

  /** Handles a key for the selection or undo; returns whether it used it. */
  key(event) {
    const nav = this.navigation;
    if (!nav.scope.manage || !nav.scope.active || nav.placement || document.querySelector("dialog[open]")) return false;
    const command = event.ctrlKey || event.metaKey;
    const letter = event.key.toLowerCase();
    if (command && !event.altKey && (letter === "z" || letter === "y")) {
      const direction = letter === "y" || event.shiftKey ? "redo" : "undo";
      // With nothing selected and nothing to undo, the key does what it did before.
      if (!this.subject() && !this.history.peek(direction) && !this.pending) return false;
      this.undo(direction);
      return true;
    }
    if (command || event.altKey) return false;
    const vertical = event.key === "PageUp" || event.key === "PageDown";
    if (!vertical && !event.key.startsWith("Arrow")) return false;
    this.checkScope();
    const subject = this.subject();
    if (!subject?.editable || !subject.layer || this.grabbed?.session) return false;
    const step = event.shiftKey ? 10 : 1;
    const role = vertical ? "vertical" : "move";
    const item = this.itemForRole(subject, role);
    if (!vertical && (subject.blocked || !item)) {
      nav.setFeedback(subject.blocked ?? "This can't move sideways", "error");
      return true;
    }
    if (!item) return false;
    const direction = vertical ? { axis: "y", sign: event.key === "PageUp" ? 1 : -1, step }
      : { ...nudgeAxis(axisVectors(this.project, centreOf(subject.shape, subject.geometry)), event.key), step };
    if (!direction.axis) return false;
    this.nudge(subject, item, role, direction);
    return true;
  }

  nudge(subject, item, role, direction) {
    const continuing = this.pending?.item.key === item.key ? this.pending : null;
    if (!continuing) this.flushPending();
    const current = item.read();
    if (!validGeometry(current)) return;
    const constraint = continuing?.constraint ?? (role === "move" ? subject.constraint : null);
    const geometry = nudgeGeometry(item.shape, current, direction, { constraint, groundAt: (x, z) => this.groundAt(x, z) });
    if (!geometry) return;
    item.preview(geometry);
    const session = { item, role, shape: item.shape, subject, constraint, current: geometry, free: false };
    this.showReadout(this.readoutFor(session, geometry));
    if (item.draft) {
      this.recordDraft(item, current, geometry);
      this.navigation.refresh();
      return;
    }
    this.hold(true);
    this.pending = { ...session, before: continuing?.before ?? current, timer: setTimeout(() => this.flushPending(), nudgeIdleMillis) };
    if (continuing) clearTimeout(continuing.timer);
    this.navigation.invalidated();
  }

  stopPendingTimer() {
    if (this.pending) clearTimeout(this.pending.timer);
  }

  /** Saves nudges waiting for the keys to go idle, now. */
  flushPending() {
    const pending = this.pending;
    if (!pending) return;
    clearTimeout(pending.timer);
    this.pending = null;
    this.navigation.refresh();
    if (sameGeometry(pending.before, pending.current)) this.hold(false);
    else this.commit(pending.item, pending.before, pending.current);
  }

  // Saving, in order, one request at a time.

  /** Saves `after` for a saved item, recording the edit for undo, or puts it back at `before` if refused. */
  commit(item, before, after) {
    const refusals = this.refusals.get(item.key) ?? 0;
    this.unsaved.set(item.key, after);
    this.enqueue(async () => {
      // An earlier save of this item was refused after this one was queued: it started from a refused position.
      if ((this.refusals.get(item.key) ?? 0) !== refusals) return;
      const result = await this.save(item, after);
      const newest = this.unsaved.get(item.key);
      if (newest === after) this.unsaved.delete(item.key);
      if (result.ok) {
        this.history.record({ ref: item.ref, key: item.key, name: item.name, before, after, revision: result.revision });
        this.navigation.setFeedback(`${item.name} saved`, "live");
        this.keepNewerEdit(item, newest === after ? null : newest);
      } else {
        this.refusals.set(item.key, refusals + 1);
        this.unsaved.delete(item.key);
        this.dropNewerEdit(item);
        this.revert(item, before);
      }
    });
  }

  /**
   * Keys pressed or drags made while a save is on its way continue from the unsaved position. When
   * that save is answered, the map keeps showing the newer edit, which saves in its turn.
   */
  keepNewerEdit(item, queued) {
    const session = this.grabbed?.session;
    const newer = this.pending?.item.key === item.key ? this.pending.current
      : session && !session.blocked && session.item.key === item.key ? session.current : queued;
    if (newer) item.preview(newer);
  }

  /** A refused save takes back the nudges made on top of it, so nothing saves from the refused position. */
  dropNewerEdit(item) {
    if (this.pending?.item.key !== item.key) return;
    clearTimeout(this.pending.timer);
    this.pending = null;
  }

  async save(item, geometry) {
    const nav = this.navigation;
    // A form save or delete in flight comes first.
    for (let waited = 0; nav.operation && waited < 10000; waited += 50) await sleep(50);
    this.saving = item.key;
    try {
      return await item.save(geometry);
    } catch {
      return { ok: false };
    } finally {
      this.saving = null;
    }
  }

  revert(item, before) {
    item.preview(before);
    this.navigation.refresh();
    this.navigation.invalidated();
  }

  enqueue(task) {
    this.queued++;
    this.hold(true);
    this.queue = this.queue.then(task).catch(() => {}).finally(() => {
      this.queued--;
      this.hold(false);
    });
    return this.queue;
  }

  /** Pauses list polling while an edit is shown but not saved, so a refresh can't move the item back mid-edit. */
  hold(active) {
    const nav = this.navigation;
    const held = active || this.queued > 0 || !!this.pending || !!(this.grabbed?.session && !this.grabbed.session.blocked
      && !this.grabbed.session.item.draft);
    if (held === !!nav.editHold) return;
    nav.editHold = held;
    if (held) nav.listFeed.stop();
    else nav.scheduleLists(0);
  }

  async saveWaypoint(id, geometry) {
    const nav = this.navigation;
    const marker = nav.state.markers.find(candidate => candidate.source === "manual" && candidate.id === id);
    if (!marker) return { ok: false };
    const body = { label: marker.label, category: marker.category, dimension: nav.scope.dimension,
      x: geometry.x, y: geometry.y, z: geometry.z };
    const response = await nav.submit("/api/v1/markers/" + id, "PUT", body);
    if (!succeeded(response)) return { ok: false, response };
    this.previewWaypoint(id, geometry);
    // Routes that use the waypoint as a fix move with it.
    for (const name of ["markers", "fixes", "procedures", "approaches"]) nav.lists[name].etag = null;
    return { ok: true, revision: waypointSignature(body) };
  }

  async saveGate(approachId, index, geometry) {
    const nav = this.navigation;
    const approach = nav.state.approaches.find(candidate => candidate.id === approachId);
    if (!approach?.gates[index]) return { ok: false };
    const gates = approach.gates.map((gate, at) => at === index ? { ...gate, ...pointOf(geometry) } : gate);
    const body = { name: approach.name, dimension: nav.scope.dimension, expectedRevision: approach.revision,
      gates: gates.map(gateBody) };
    if (approach.landingZoneId) body.landingZoneId = approach.landingZoneId;
    if (approach.airfieldId) body.airfieldId = approach.airfieldId;
    const response = await nav.submit("/api/v1/approaches/" + approachId, "PUT", body);
    if (!succeeded(response)) return { ok: false, response };
    const saved = response.data;
    if (saved?.id === approachId && Number.isSafeInteger(saved.revision)) {
      nav.state.approaches = nav.readList("approaches", [...nav.state.approaches.filter(item => item.id !== approachId), saved],
        nav.scope.dimension);
    }
    for (const name of ["approaches", "procedures", "fixes"]) nav.lists[name].etag = null;
    return { ok: true, revision: saved?.revision };
  }

  async saveArea(kind, id, geometry) {
    const nav = this.navigation;
    const collection = kind === "zone" ? "zones" : "obstructions";
    const record = nav.state[collection].find(item => item.id === id);
    if (!record) return { ok: false };
    const { dimension } = nav.scope;
    let body;
    if (kind === "zone") body = zoneBody({ ...zoneSpec.draftOf(record), ...geometry }, dimension, record.revision);
    else {
      const draft = obstructionSpec.draftOf(record);
      applyDraft(kind, draft, geometry);
      body = obstructionBody(draft, dimension, record.revision);
    }
    const response = await nav.submit(`/api/v1/${collection}/${id}`, "PUT", body);
    if (!succeeded(response)) return { ok: false, response };
    const saved = response.data;
    if (saved?.id === id && Number.isSafeInteger(saved.revision)) {
      nav.state[collection] = nav.readArea(collection, [...nav.state[collection].filter(item => item.id !== id), saved], dimension);
    }
    nav.lists[collection].etag = null;
    return { ok: true, revision: saved?.revision };
  }

  previewWaypoint(id, geometry) {
    const { state } = this.navigation;
    const position = pointOf(geometry);
    state.markers = state.markers.map(marker => marker.source === "manual" && marker.id === id ? { ...marker, ...position } : marker);
    // SIDs, STARs and fix gates draw from the fix list and the approaches, so they move along.
    if (state.fixes.some(fix => fix.id === id)) state.fixes = state.fixes.map(fix => fix.id === id ? { ...fix, ...position } : fix);
    if (state.approaches.some(approach => approach.gates.some(gate => gate.fixId === id))) {
      state.approaches = state.approaches.map(approach => approach.gates.some(gate => gate.fixId === id)
        ? { ...approach, gates: approach.gates.map(gate => gate.fixId === id ? { ...gate, x: position.x, z: position.z } : gate) }
        : approach);
    }
    this.navigation.invalidated();
  }

  previewGate(approachId, index, geometry) {
    const { state } = this.navigation;
    state.approaches = state.approaches.map(approach => approach.id === approachId
      ? { ...approach, gates: approach.gates.map((gate, at) => at === index ? { ...gate, ...pointOf(geometry) } : gate) } : approach);
    this.navigation.invalidated();
  }

  previewArea(kind, id, geometry) {
    const { state } = this.navigation;
    if (kind === "zone") state.zones = state.zones.map(zone => zone.id === id ? { ...zone, ...geometry } : zone);
    else {
      state.obstructions = state.obstructions.map(item => item.id === id
        ? { ...item, shape: obstructionShape(item.shape.type, geometry) } : item);
    }
    this.navigation.invalidated();
  }

  // Undo and redo.

  recordDraft(item, before, after) {
    if (this.drafts.owner !== item.owner) this.drafts = { owner: item.owner, undo: [], redo: [] };
    this.drafts.undo.push({ before, after });
    this.drafts.redo.length = 0;
  }

  /** Undoes (`"undo"`) or redoes (`"redo"`) the last map edit: in the open draft, or by saving the saved item again. */
  undo(direction) {
    if (this.grabbed?.session) return;
    const subject = this.subject();
    if (subject?.draft) {
      const item = subject.vertical;
      const stack = this.drafts.owner === item.owner ? this.drafts[direction] : [];
      const entry = stack.pop();
      if (!entry) {
        this.navigation.setFeedback(direction === "undo" ? "Nothing to undo in this form" : "Nothing to redo in this form");
        return;
      }
      this.drafts[direction === "undo" ? "redo" : "undo"].push(entry);
      item.preview(direction === "undo" ? entry.before : entry.after);
      this.navigation.refresh();
      return;
    }
    this.flushPending();
    this.enqueue(async () => {
      const nav = this.navigation;
      const entry = this.history.peek(direction);
      if (!entry) {
        nav.setFeedback(direction === "undo" ? "Nothing to undo" : "Nothing to redo");
        return;
      }
      const item = this.itemFor(entry.ref);
      const conflict = EditHistory.conflict(entry, item?.revision(), direction);
      if (conflict) {
        this.history.discard(direction);
        nav.setFeedback(conflict, "error");
        return;
      }
      const target = EditHistory.target(entry, direction);
      const current = item.read();
      item.preview(target);
      const result = await this.save(item, target);
      if (!result.ok) {
        this.revert(item, current);
        const status = result.response?.status;
        if (status >= 400 && status < 500) this.history.discard(direction);
        // The server saw a newer revision than this browser had loaded. (A waypoint has no revision:
        // its 409 is the server's own reason, such as an arc the move would break.)
        if (status === 409 && entry.ref.kind !== "waypoint") nav.setFeedback(EditHistory.changed(entry, direction), "error");
        return;
      }
      this.history.settle(direction, result.revision);
      nav.refresh();
      nav.setFeedback(`${direction === "undo" ? "Undid" : "Redid"} the change to ${entry.name}`, "live");
    });
  }

  // Clicks that build airfields and routes from the map.

  /**
   * A click on the map while a form builds from it: a landing zone for the airfield form, or a saved
   * waypoint as the fix of the SID or STAR point or approach gate being edited. Returns whether the
   * click was used.
   */
  pick(point) {
    const nav = this.navigation;
    if (!nav.scope.manage || !nav.scope.active) return false;
    const panel = nav.airfields;
    const procedures = panel.procedures;
    if (!panel.editor && !procedures.editor && !nav.state.approachEditor) return false;
    const hit = nav.hit(point, this.tapRadius());
    if (panel.editor) return hit?.type === "zone" && this.toggleAirfieldZone(hit.id);
    if (hit?.type !== "waypoint") return false;
    const fixId = hit.id.startsWith("manual/") ? hit.id.slice(7) : null;
    const choices = procedures.editor ? procedures.fixes() : nav.fixChoices();
    const fix = fixId ? choices.find(candidate => candidate.id === fixId) : null;
    if (!fix) {
      nav.setFeedback("Only a saved waypoint can be a fix", "error");
      return true;
    }
    if (procedures.editor) {
      const editor = procedures.editor;
      if (!editor.points[editor.pointIndex]) return false;
      if (editor.newFix) procedures.cancelNewFix();
      this.choose(procedures.ui["procedure-fix"], fix.id);
      nav.setFeedback(`Point ${editor.pointIndex + 1} uses fix ${fix.name}`, "live");
      return true;
    }
    const editor = nav.state.approachEditor;
    this.choose(nav.ui["gate-fix"], fix.id);
    nav.setFeedback(`Gate ${editor.gateIndex + 1} follows fix ${fix.name}`, "live");
    return true;
  }

  /** Selects `value` in a form's select and lets the form read it, as if chosen by hand. */
  choose(select, value) {
    select.value = value;
    select.dispatchEvent(new Event("input", { bubbles: true }));
    select.dispatchEvent(new Event("change", { bubbles: true }));
  }

  toggleAirfieldZone(zoneId) {
    const nav = this.navigation;
    const panel = nav.airfields;
    const editor = panel.editor;
    const zone = nav.state.zones.find(candidate => candidate.id === zoneId);
    if (!zone) return false;
    const owner = zoneOwner(zoneId, nav.state.airfields, editor.id ?? null);
    const chosen = editor.draft.landingZoneIds.includes(zoneId);
    if (owner && !chosen) {
      nav.setFeedback(`${zone.name} belongs to ${owner.name}`, "error");
      return true;
    }
    const input = [...panel.ui["airfield-zone-options"].querySelectorAll("input")].find(candidate => candidate.value === zoneId);
    if (!input) return false;
    input.checked = !chosen;
    input.dispatchEvent(new Event("input", { bubbles: true }));
    nav.setFeedback(`${zone.name} ${chosen ? "removed from" : "added to"} the airfield`, "live");
    return true;
  }

  // Selection.

  /** Escape: cancels a drag, then deselects. Returns whether it did anything. */
  escape() {
    const grabbed = this.grabbed;
    if (grabbed?.session && !grabbed.cancelled) {
      this.dragCancel(grabbed);
      this.showReadout("");
      return true;
    }
    const subject = this.subject();
    if (!this.navigation.selected() || subject?.draft) return false;
    this.flushPending();
    this.navigation.deselect();
    this.showReadout(this.cursorReadout());
    return true;
  }

  /** Forgets edits from another listener run, dimension or key. */
  checkScope() {
    const { run, dimension, manage } = this.navigation.scope;
    const key = [run, dimension, manage].join("\n");
    if (key === this.scopeKey) return;
    this.scopeKey = key;
    if (this.pending) clearTimeout(this.pending.timer);
    this.pending = null;
    if (this.grabbed) this.grabbed.cancelled = true;
    this.grabbed = null;
    this.history.clear();
    this.drafts = { owner: null, undo: [], redo: [] };
    this.hold(false);
  }

  // Drawing.

  /** Draws the selected item's handles above the navigation layers and updates the drawer's selection line. */
  draw(context, view, { threeD = false } = {}) {
    this.checkScope();
    const subject = this.subject();
    this.renderStatus(subject);
    if (!subject?.editable || !subject.layer) return;
    const { shape, geometry } = subject;
    const centre = centreOf(shape, geometry);
    context.save();
    context.lineCap = context.lineJoin = "round";
    if (subject.constraint?.type === "circle" && subject.move) {
      // The circle a point slides along to keep its arcs buildable.
      const { circle } = subject.constraint;
      const ring = circlePoints(circle.centerX, centre.y, circle.centerZ, circle.radius, 96).map(this.project);
      context.beginPath();
      ring.forEach((point, index) => index ? context.lineTo(point.x, point.y) : context.moveTo(point.x, point.y));
      context.setLineDash([3, 5]);
      context.strokeStyle = "rgba(255, 210, 63, .55)";
      context.lineWidth = 1.2;
      context.stroke();
      context.setLineDash([]);
    }
    if (threeD && shape !== "cylinder" && shape !== "box") {
      // A stalk from the ground up to the point shows its height above the terrain.
      const ground = this.groundAt(centre.x, centre.z);
      if (Number.isFinite(ground) && Math.abs(ground - centre.y) >= .5) {
        const foot = this.project({ x: centre.x, y: ground, z: centre.z }), top = this.project(centre);
        context.beginPath();
        context.moveTo(foot.x, foot.y);
        context.lineTo(top.x, top.y);
        context.setLineDash([2, 3]);
        context.strokeStyle = "rgba(255, 210, 63, .8)";
        context.lineWidth = 1.4;
        context.stroke();
        context.setLineDash([]);
        context.beginPath();
        context.ellipse(foot.x, foot.y, 5, 2.5, 0, 0, Math.PI * 2);
        context.strokeStyle = handleColor;
        context.stroke();
      }
    }
    if (subject.vertical?.key === "draft:fix") {
      const point = this.project(geometry);
      mapLabel(context, view.width, point.x + 4, point.y - 14, subject.title, handleColor);
    }
    for (const handle of this.handlesOf(subject)) this.drawHandle(context, handle, view);
    const session = this.grabbed?.session;
    if (session && !session.blocked) {
      const point = this.project(centre);
      const text = `X ${formatCoordinate(centre.x)}  Y ${formatCoordinate(centre.y)}  Z ${formatCoordinate(centre.z)}`;
      if (visible(point, view)) mapLabel(context, view.width, point.x + 10, point.y + 20, text, handleColor);
    }
    context.restore();
  }

  drawHandle(context, handle, view) {
    if (!visible(handle, view, 24)) return;
    const hovered = this.hovered === handle.role + (handle.corner ?? "");
    const fill = handle.blocked ? blockedColor : handleColor;
    const size = hovered ? 1.3 : 1;
    context.beginPath();
    if (handle.role === "move") context.arc(handle.x, handle.y, 6.5 * size, 0, Math.PI * 2);
    else if (handle.role === "radius" || handle.role === "corner") context.rect(handle.x - 5 * size, handle.y - 5 * size, 10 * size, 10 * size);
    else {
      context.moveTo(handle.anchor.x, handle.anchor.y);
      context.lineTo(handle.x, handle.y);
      context.strokeStyle = outlineColor;
      context.lineWidth = 4;
      context.stroke();
      context.strokeStyle = fill;
      context.lineWidth = 1.6;
      context.stroke();
      context.beginPath();
      const s = 7 * size;
      context.moveTo(handle.x, handle.y - s);
      context.lineTo(handle.x + s * .75, handle.y);
      context.lineTo(handle.x, handle.y + s);
      context.lineTo(handle.x - s * .75, handle.y);
      context.closePath();
    }
    context.strokeStyle = outlineColor;
    context.lineWidth = 3;
    context.stroke();
    context.fillStyle = fill;
    context.fill();
    if (handle.role === "move") {
      context.beginPath();
      context.arc(handle.x, handle.y, 1.8, 0, Math.PI * 2);
      context.fillStyle = outlineColor;
      context.fill();
    }
  }

  /** The drawer's line about the selection: where it is, its height above the ground, and how to edit it. */
  renderStatus(subject) {
    const status = this.elements.status;
    const [title, detail] = status.children;
    let heading = "", hint = "";
    if (subject) {
      const { shape, geometry } = subject;
      const centre = centreOf(shape, geometry);
      const ground = this.groundAt(centre.x, centre.z);
      const height = shape === "cylinder" || shape === "box"
        ? `Floor Y ${formatCoordinate(geometry.minY)} · Ceiling Y ${formatCoordinate(geometry.maxY)} (${describeHeight(geometry.maxY, ground)})`
        : `Y ${formatCoordinate(geometry.y)} · ${describeHeight(geometry.y, ground)}`;
      heading = `${subject.title} · ${height}`;
      const notes = [subject.note, subject.blocked];
      if (subject.editable && subject.layer) notes.push(subject.draft ? draftHint : savedHint);
      hint = notes.filter(Boolean).join(". ").replace(/\.\./g, ".");
    }
    if (title.textContent !== heading) title.textContent = heading;
    if (detail.textContent !== hint) detail.textContent = hint;
    detail.hidden = !hint;
    status.hidden = !heading;
    this.elements.deselect.hidden = !subject || subject.draft || !this.navigation.selected();
  }
}
