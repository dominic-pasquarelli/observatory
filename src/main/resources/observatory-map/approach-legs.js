/**
 * Editing a gate's incoming leg in the approach editor (docs/NAVIGATION.md#curved-legs).
 *
 * The editor keeps a draft beside each gate that says how its arc is built:
 *   shape   "straight", "left" or "right"
 *   centre  "radius": from a radius and the minor or `major` arc between the gates
 *           "zone": the approach's landing zone centre, concentric with the zone
 *           "custom": an explicit centre, which keeps a saved arc exactly as it was
 * resolveLeg() turns a draft into the API's `leg` object and checks it with the same rules as the
 * server. LegFields binds the draft to the form controls.
 */
import {
  LegError, arcCenterFromRadius, gateTerms, legGeometry, minimumRadiusBetween, snapToCircle
} from "./navigation-geometry.js";

const blocks = new Intl.NumberFormat("en-US", { maximumFractionDigits: 1 });
const sameCentre = 1e-6;

function roundTenth(value) {
  return Math.round(value * 10) / 10;
}

/** A straight draft with a radius suggestion for when the user turns it into an arc. */
export function straightDraft(previous, gate) {
  const suggestion = previous && gate ? Math.max(minimumRadiusBetween(previous, gate), Math.hypot(gate.x - previous.x, gate.z - previous.z)) : 32;
  return { shape: "straight", centre: "radius", radius: roundTenth(Math.max(1, suggestion)), major: false, centerX: null, centerZ: null };
}

/**
 * The draft for a gate as loaded: an arc around the approach's landing zone centre edits as
 * concentric with the zone, any other arc keeps its explicit centre.
 */
export function legDraft(gate, previous, zone) {
  const leg = gate?.leg;
  if (leg?.type !== "arc" || !previous) return straightDraft(previous, gate);
  let radius = 32, major = false;
  try {
    const geometry = legGeometry(1, previous, gate, leg);
    radius = roundTenth(geometry.radius);
    major = geometry.sweepDegrees > 180;
  } catch (error) {
    if (!(error instanceof LegError)) throw error;
  }
  const concentric = !!zone && Math.abs(zone.x - leg.centerX) < sameCentre && Math.abs(zone.z - leg.centerZ) < sameCentre;
  return { shape: leg.turn === "left" ? "left" : "right", centre: concentric ? "zone" : "custom", radius, major,
    centerX: leg.centerX, centerZ: leg.centerZ };
}

/**
 * Builds the incoming leg of `gate` (index `index`) from its draft. Returns `{leg, geometry,
 * error}`: `leg` is the API object or null for a straight leg, `geometry` the leg's parameters,
 * and `error` a sentence for people, worded with `terms`, when the arc can't be built.
 */
export function resolveLeg(draft, previous, gate, zone, index = 1, terms = gateTerms) {
  if (!previous || !draft || draft.shape === "straight") {
    return { leg: null, geometry: previous ? legGeometry(index, previous, gate, null, terms) : null, error: null };
  }
  const turn = draft.shape === "left" ? "left" : "right";
  let centre = null;
  if (draft.centre === "radius") {
    centre = Number.isFinite(draft.radius) ? arcCenterFromRadius(previous, gate, draft.radius, turn, draft.major) : null;
    if (!centre) {
      const shortest = minimumRadiusBetween(previous, gate);
      return { leg: null, geometry: null, error: Number.isFinite(draft.radius)
        ? `Use a radius of at least ${blocks.format(Math.ceil(shortest * 10) / 10)} blocks to join ${terms.join}`
        : "Enter the arc's radius" };
    }
  } else if (draft.centre === "zone") {
    if (!zone) return { leg: null, geometry: null, error: terms.zone };
    centre = { centerX: zone.x, centerZ: zone.z };
  } else {
    if (!Number.isFinite(draft.centerX) || !Number.isFinite(draft.centerZ)) {
      return { leg: null, geometry: null, error: "Enter the arc's centre" };
    }
    centre = { centerX: draft.centerX, centerZ: draft.centerZ };
  }
  const leg = { type: "arc", turn, centerX: centre.centerX, centerZ: centre.centerZ };
  try {
    return { leg, geometry: legGeometry(index, previous, gate, leg, terms), error: null };
  } catch (error) {
    if (!(error instanceof LegError)) throw error;
    return { leg, geometry: null, error: error.message };
  }
}

/** A one-line summary of a built leg: its shape, radius, turn and length. */
export function describeLeg(geometry) {
  if (!geometry) return "";
  if (geometry.type !== "arc") return `Straight · ${blocks.format(geometry.length)} blocks`;
  return `Arc ${geometry.turn} · radius ${blocks.format(geometry.radius)} · turns ${blocks.format(geometry.sweepDegrees)}° · ${
    blocks.format(geometry.length)} blocks`;
}

/**
 * The position that puts `gate` on the circle around `zone`'s centre through `previous`, so an
 * arc concentric with the zone keeps both gates at the same radius. Null when it can't.
 */
export function snapGateToZone(zone, previous, gate) {
  if (!zone || !previous || !gate) return null;
  return snapToCircle(zone.x, zone.z, previous, gate);
}

/** The leg controls in the approach form. */
export class LegFields {
  /**
   * @param {HTMLFormElement} form with controls named legShape, legCentre, legRadius, legMajor,
   *   legCenterX and legCenterZ
   * @param {object} elements the `fieldset`, the `summary` paragraph, the `snap` button and the
   *   `first` note shown for gate 1
   */
  constructor(form, { fieldset, summary, snap, first }) {
    Object.assign(this, { form, fieldset, summary, snap, first });
  }

  field(name) {
    return this.form.elements.namedItem(name);
  }

  /**
   * Shows `draft` for the gate at `index`, or a straight leg without one, so no control keeps
   * another gate's values. The first gate has no incoming leg.
   */
  write(draft = straightDraft(), index) {
    const firstGate = index === 0;
    this.fieldset.hidden = firstGate;
    // A disabled fieldset's controls are left out of form validation while it is hidden.
    this.fieldset.disabled = firstGate;
    this.first.hidden = !firstGate;
    if (firstGate) return;
    this.field("legShape").value = draft.shape;
    this.field("legCentre").value = draft.centre;
    this.field("legRadius").value = Number.isFinite(draft.radius) ? String(draft.radius) : "";
    this.field("legMajor").checked = !!draft.major;
    this.field("legCenterX").value = Number.isFinite(draft.centerX) ? String(draft.centerX) : "";
    this.field("legCenterZ").value = Number.isFinite(draft.centerZ) ? String(draft.centerZ) : "";
    this.layout(draft);
  }

  /** Reads the draft from the controls, keeping `previous` values the controls don't show. */
  read(previous) {
    const number = name => {
      const input = this.field(name);
      return input.value === "" ? null : input.valueAsNumber;
    };
    const draft = { ...previous, shape: this.field("legShape").value, centre: this.field("legCentre").value,
      radius: number("legRadius"), major: this.field("legMajor").checked,
      centerX: number("legCenterX"), centerZ: number("legCenterZ") };
    this.layout(draft);
    return draft;
  }

  layout(draft) {
    const arc = draft.shape !== "straight";
    for (const element of this.fieldset.querySelectorAll("[data-leg]")) {
      const kind = element.dataset.leg;
      element.hidden = !arc || kind !== "arc" && kind !== draft.centre;
      // Hidden fields stay out of form validation, so a stale value can't block saving.
      for (const input of element.querySelectorAll("input, select")) input.disabled = element.hidden;
    }
    this.snap.hidden = !arc || draft.centre !== "zone";
  }

  /** Shows the leg's summary, or why it can't be built. */
  showResult({ geometry, error }) {
    const text = error ?? describeLeg(geometry);
    if (this.summary.textContent !== text) this.summary.textContent = text;
    this.summary.dataset.state = error ? "error" : "pending";
    this.summary.hidden = !text;
  }
}
