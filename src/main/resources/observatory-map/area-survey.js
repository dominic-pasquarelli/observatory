/**
 * Explore area: draw a rectangle on the map and have Observatory fly the selected airship over it, through the ship's
 * controller, until the map has saved terrain detail for every chunk in it (docs/SHIP_CONTROL.md, "Area surveys").
 *
 * The server owns the survey. It sends `flight.goto` legs to the controller, keeps going while this page is closed,
 * and pauses when no player is aboard, telemetry goes stale or the controller goes away. This panel only starts,
 * pauses, resumes and cancels it, and shows its progress. `GET /api/v1/airships/{id}/survey` is a feed on the map's
 * session that polls while the ship panel is visible.
 *
 * The pure helpers are exported for tests: reading the response, checking an area against the server's limits,
 * estimating the lanes and describing the survey's state.
 */
import { createFeed } from "./feed.js";
import { h, setHidden, setText, uniqueId } from "./panel-dom.js";

/** The server's limits (AreaSurveys.java). */
export const surveyLimits = Object.freeze({ minSide: 16, maxSide: 2048, maxChunks: 4096, minLaneSpacing: 32,
  maxLaneSpacing: 512, coordinate: 30_000_000 });
const states = new Set(["running", "paused", "complete", "cancelled"]);
const legKinds = new Set(["lane", "fill"]);
const uuidPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const number = new Intl.NumberFormat(undefined, { maximumFractionDigits: 1 });
const colors = Object.freeze({ area: "#6de5c8", draft: "#f2c46d", lane: "rgba(109, 229, 200, .55)",
  done: "rgba(109, 229, 200, .22)", current: "#ffffff" });

const finite = value => typeof value === "number" && Number.isFinite(value);
const integer = value => Number.isInteger(value) && Math.abs(value) <= surveyLimits.coordinate;
const text = (value, limit) => typeof value === "string" && value.length <= limit ? value : null;

/** Whole-block area from two picked corners, either way round. */
export function areaFromCorners(a, b) {
  return { minX: Math.floor(Math.min(a.x, b.x)), minZ: Math.floor(Math.min(a.z, b.z)),
    maxX: Math.floor(Math.max(a.x, b.x)), maxZ: Math.floor(Math.max(a.z, b.z)) };
}

export function areaSize(area) {
  const width = area.maxX - area.minX + 1, depth = area.maxZ - area.minZ + 1;
  const chunks = (Math.floor(area.maxX / 16) - Math.floor(area.minX / 16) + 1)
    * (Math.floor(area.maxZ / 16) - Math.floor(area.minZ / 16) + 1);
  return { width, depth, chunks };
}

/** Why the server would refuse this area, or null. */
export function areaProblem(area) {
  if (!area) return "Draw an area on the map first.";
  const { width, depth, chunks } = areaSize(area);
  const { minSide, maxSide, maxChunks } = surveyLimits;
  if (Math.min(width, depth) < minSide) return `Each side must be at least ${minSide} blocks.`;
  if (Math.max(width, depth) > maxSide) return `Each side must be at most ${maxSide} blocks.`;
  if (chunks > maxChunks) return `The area covers ${chunks} chunks; the most is ${maxChunks}.`;
  return null;
}

/**
 * The lanes a survey of `area` would fly with `laneSpacing`, as the server plans them: back and forth along the
 * longer side. `distance` is the length of the lanes and the turns between them, not the trip to the first lane.
 */
export function laneEstimate(area, laneSpacing) {
  const { width, depth } = areaSize(area);
  const along = Math.max(width, depth), across = Math.min(width, depth);
  const lanes = Math.max(1, Math.ceil(across / laneSpacing));
  return { lanes, distance: lanes * (along - 1) + (lanes - 1) * across / lanes };
}

function readArea(value) {
  if (!value || typeof value !== "object") return null;
  const { minX, minZ, maxX, maxZ } = value;
  if (![minX, minZ, maxX, maxZ].every(integer) || minX > maxX || minZ > maxZ) return null;
  return { minX, minZ, maxX, maxZ };
}

function readSurveyState(value, airshipId) {
  if (!value || typeof value !== "object") return null;
  const area = readArea(value.area);
  if (!area || value.airshipId?.toLowerCase() !== airshipId || !states.has(value.state)) return null;
  if (!text(value.dimension, 256) || !finite(value.altitude) || !Number.isInteger(value.laneSpacing)) return null;
  if (!Array.isArray(value.legs) || value.legs.length > 4096) return null;
  const legs = [];
  for (const leg of value.legs) {
    if (!leg || !finite(leg.x) || !finite(leg.z) || !legKinds.has(leg.kind)) return null;
    legs.push({ x: leg.x, z: leg.z, kind: leg.kind });
  }
  const counts = [value.pass, value.legIndex, value.mappedChunks, value.totalChunks];
  if (!counts.every(count => Number.isInteger(count) && count >= 0)) return null;
  return {
    airshipId, dimension: value.dimension, area, altitude: value.altitude, laneSpacing: value.laneSpacing,
    state: value.state, reason: text(value.reason, 64), message: text(value.message, 400), pass: value.pass,
    legIndex: value.legIndex, legs, mappedChunks: value.mappedChunks, totalChunks: value.totalChunks,
    startedAt: finite(value.startedAt) ? value.startedAt : null, updatedAt: finite(value.updatedAt) ? value.updatedAt : null,
    finishedAt: finite(value.finishedAt) ? value.finishedAt : null
  };
}

/**
 * Reads a survey response: `{schemaVersion: 1, survey?, suggestion?}`. Returns null when it is malformed or for
 * another craft. `survey` is null when the craft has none.
 */
export function readSurveyResponse(data, airshipId) {
  if (!data || typeof data !== "object" || data.schemaVersion !== 1 || !uuidPattern.test(airshipId ?? "")) return null;
  const id = airshipId.toLowerCase();
  let survey = null;
  if (data.survey != null) {
    survey = readSurveyState(data.survey, id);
    if (!survey) return null;
  }
  let suggestion = null;
  if (data.suggestion != null) {
    const { laneSpacing, basis, altitude } = data.suggestion;
    if (!Number.isInteger(laneSpacing) || !text(basis, 400)) return null;
    suggestion = { laneSpacing, basis, altitude: finite(altitude) ? altitude : null };
  }
  return { survey, suggestion };
}

/**
 * What the survey is doing, in words: `title` such as "Running", "Paused" or "Complete", `detail` (the server's
 * message, or the leg being flown) and `progress`, the share of the area's chunks mapped, from 0 to 1.
 */
export function describeSurvey(survey) {
  if (!survey) return null;
  const progress = survey.totalChunks ? Math.min(1, survey.mappedChunks / survey.totalChunks) : 0;
  const counted = `${survey.mappedChunks} of ${survey.totalChunks} chunks mapped`;
  const pass = survey.pass ? `fill pass ${survey.pass}` : "lanes";
  const leg = survey.legs.length ? `leg ${Math.min(survey.legIndex + 1, survey.legs.length)} of ${survey.legs.length}, ${pass}` : "";
  switch (survey.state) {
    case "running":
      return { title: "Running", detail: [counted, leg].filter(Boolean).join(" · "), progress, waiting: false };
    case "paused":
      return { title: "Paused", detail: survey.message ?? "Paused.", progress, counted, waiting: true };
    case "complete":
      return { title: "Complete", detail: survey.message ?? counted, progress, waiting: false };
    default:
      return { title: "Cancelled", detail: survey.message ?? counted, progress, waiting: false };
  }
}

/** Whether a paused survey resumes by itself, from the server's pause codes (AreaSurveys.Pause). */
export function resumesByItself(reason) {
  return ["no_player", "no_telemetry", "wrong_dimension", "no_controller", "no_goto", "map_unavailable"].includes(reason);
}

/**
 * The Explore area section of the ship panel. ShipControls builds it with itself as `host`.
 * Host members used: ship, session, managementKey(), onKeyLost(), visible(), usable(intent), marker, fetch,
 * render().
 */
export class AreaSurvey {
  /**
   * @param host the ship panel
   * @param {import("./map-pick.js").MapPick|null} picker picks the corners on the map, or null where there is no map
   * @param {() => void} invalidated redraws the map
   */
  constructor(host, picker, invalidated = () => {}) {
    Object.assign(this, { host, picker, invalidated });
    this.ship = null;
    this.survey = null;
    this.suggestion = null;
    this.unavailable = false;
    this.area = null;
    this.corner = null;
    this.busy = false;
    this.problem = null;
    this.feed = createFeed(host.session, {
      name: "areaSurvey", cycle: request => this.poll(request), interval: () => this.interval(), timeout: 5000,
      backoff: 4, wanted: () => this.host.visible() && !this.unavailable
    });
    this.build();
  }

  interval() {
    return this.survey?.state === "running" ? 2000 : 5000;
  }

  /** Follows the panel's selection: a new craft clears the drawn area and the survey shown. */
  select(ship) {
    if (ship === this.ship) return;
    this.ship = ship;
    this.feed.stop();
    if (this.picker?.active(this)) this.picker.stop();
    Object.assign(this, { survey: null, suggestion: null, unavailable: false, area: null, corner: null, problem: null });
    this.ui.altitude.value = "";
    this.ui.spacing.value = "";
    this.invalidated();
  }

  sync(delay) {
    this.feed.sync(delay);
  }

  request(path, init = {}) {
    const key = this.host.managementKey() || this.host.session.key;
    return this.host.fetch("/api/v1/airships/" + this.ship + "/survey" + path, {
      ...init, cache: "no-store", credentials: "omit", redirect: "error", referrerPolicy: "no-referrer",
      headers: { Authorization: "Bearer " + key, Accept: "application/json",
        ...(init.body ? { "Content-Type": "application/json" } : {}) }
    });
  }

  async poll(request) {
    const ship = this.ship;
    const manage = this.host.managementKey();
    const response = await this.request("", { signal: request.signal });
    if (!request.current() || this.ship !== ship) return null;
    if (response.status === 401 || response.status === 403) {
      if (!manage) return null;
      this.host.onKeyLost();
      return 0;
    }
    if (response.status === 404 || response.status === 503) {
      // An older server has no survey route, or this one runs without ship control.
      this.unavailable = true;
      this.render();
      return null;
    }
    if (!response.ok) throw new Error("HTTP " + response.status);
    const read = readSurveyResponse(await response.json(), ship);
    if (!read) throw new Error("Unexpected survey response");
    this.survey = read.survey;
    this.suggestion = read.suggestion;
    this.render();
    this.invalidated();
    return undefined;
  }

  /** Starts, pauses, resumes or cancels, then shows the answer. */
  async change(method, path = "", body = null) {
    if (this.busy) return;
    const ship = this.ship;
    this.busy = true;
    this.problem = null;
    this.render();
    try {
      const response = await this.request(path, { method, body: body ? JSON.stringify(body) : undefined });
      if (this.ship !== ship) return;
      if (response.status === 401 || response.status === 403) {
        this.problem = "Open the management link to control this ship.";
        this.host.onKeyLost();
      } else if (!response.ok) {
        this.problem = (await response.text()).trim().slice(0, 300) || `Observatory answered HTTP ${response.status}.`;
      } else {
        const read = readSurveyResponse(await response.json(), ship);
        if (read?.survey) this.survey = read.survey;
        if (method === "PUT") this.area = null;
      }
    } catch {
      if (this.ship === ship) this.problem = "Couldn’t reach Observatory.";
    } finally {
      if (this.ship === ship) {
        this.busy = false;
        this.render();
        this.invalidated();
        this.feed.expedite(500);
      }
    }
  }

  build() {
    const ui = this.ui = {};
    const id = name => uniqueId("survey-" + name);
    ui.pick = h("button", { type: "button", className: "button", text: "Draw on map", "aria-pressed": "false",
      onclick: () => this.pick() });
    ui.clear = h("button", { type: "button", className: "button", text: "Clear", onclick: () => {
      this.area = null;
      this.problem = null;
      this.render();
      this.invalidated();
    } });
    ui.areaText = h("p", { className: "ship-caption survey-area", id: id("area") });
    ui.altitude = h("input", { type: "number", inputmode: "decimal", step: "any", id: id("altitude"),
      min: -surveyLimits.coordinate, max: surveyLimits.coordinate, placeholder: "Y", autocomplete: "off",
      "aria-label": "Cruise height, Y" });
    ui.spacing = h("input", { type: "number", inputmode: "numeric", step: 1, id: id("spacing"),
      min: surveyLimits.minLaneSpacing, max: surveyLimits.maxLaneSpacing, autocomplete: "off",
      "aria-label": "Lane spacing, blocks", oninput: () => this.render() });
    ui.estimate = h("p", { className: "ship-caption" });
    ui.start = h("button", { type: "submit", className: "button", text: "Start" });
    ui.reason = h("p", { className: "ship-reason", hidden: true });
    ui.problem = h("p", { className: "ship-problem", role: "alert", hidden: true });
    const form = h("form", { className: "survey-form", novalidate: true, onsubmit: event => {
      event.preventDefault();
      this.start();
    } },
    h("div", { className: "ship-inline" }, ui.pick, ui.clear), ui.areaText,
    h("div", { className: "ship-inline" }, h("label", { for: ui.altitude.id, text: "Cruise Y" }), ui.altitude,
      h("label", { for: ui.spacing.id, text: "Lanes every" }), ui.spacing),
    ui.estimate, h("div", { className: "ship-inline" }, ui.start));

    ui.statusTitle = h("strong");
    ui.statusDetail = h("p", { className: "ship-caption" });
    ui.progress = h("progress", { max: 1, value: 0, "aria-label": "Chunks mapped" });
    ui.pause = h("button", { type: "button", className: "button", text: "Pause", onclick: () => this.change("POST", "/pause") });
    ui.resume = h("button", { type: "button", className: "button", text: "Resume", onclick: () => this.change("POST", "/resume") });
    ui.cancel = h("button", { type: "button", className: "button", text: "Cancel", onclick: () => this.change("DELETE") });
    ui.status = h("div", { className: "survey-status", role: "status" }, ui.statusTitle, ui.progress, ui.statusDetail,
      h("div", { className: "ship-inline" }, ui.pause, ui.resume, ui.cancel));

    this.element = h("section", { className: "ship-section survey", "aria-label": "Explore area" },
      h("div", { className: "ship-section-heading" }, h("h3", { text: "Explore area" }),
        h("small", { text: "Flies lanes until the map has the terrain" })),
      h("p", { className: "ship-caption", text: "Observatory sends Go to legs to the controller. A player must stay "
        + "aboard: the map saves the terrain that loads around them. It pauses when nobody is aboard." }),
      ui.status, form, ui.reason, ui.problem);
  }

  /** Picks the two corners: the second pick previews the rectangle from the first. */
  pick() {
    const picker = this.picker;
    if (!picker) return;
    if (picker.active(this)) {
      picker.stop(true);
      return;
    }
    this.corner = null;
    picker.start({ owner: this, button: this.ui.pick, label: "Click the first corner of the area to explore",
      cancelled: () => {
        this.corner = null;
        this.invalidated();
      },
      place: first => {
        this.corner = first;
        picker.start({ owner: this, button: this.ui.pick, label: "Click the opposite corner",
          cancelled: () => {
            this.corner = null;
            this.invalidated();
          },
          place: second => {
            this.area = areaFromCorners(first, second);
            this.corner = null;
            this.problem = null;
            this.render();
            this.invalidated();
            this.ui.start.focus();
          } });
      } });
  }

  altitude() {
    const input = this.ui.altitude;
    return input.value !== "" && Number.isFinite(input.valueAsNumber) ? input.valueAsNumber : null;
  }

  spacing() {
    const input = this.ui.spacing;
    if (input.value === "") return null;
    return Number.isInteger(input.valueAsNumber) ? input.valueAsNumber : NaN;
  }

  /** Why Start is unavailable, or null. */
  startProblem() {
    if (!this.host.managementKey()) return "Open the management link to explore an area.";
    if (!this.host.usable("flight.goto")) return "The controller must support Go to with x, y and z.";
    return areaProblem(this.area);
  }

  start() {
    const problem = this.startProblem();
    const altitude = this.altitude();
    const spacing = this.spacing();
    const { minLaneSpacing, maxLaneSpacing, coordinate } = surveyLimits;
    this.problem = problem
      ?? (altitude === null ? "Enter a cruise height." : Math.abs(altitude) > coordinate ? "Cruise height is out of range." : null)
      ?? (spacing !== null && !(spacing >= minLaneSpacing && spacing <= maxLaneSpacing)
        ? `Lane spacing must be a whole number from ${minLaneSpacing} to ${maxLaneSpacing}.` : null);
    if (this.problem) {
      this.render();
      return;
    }
    const body = { area: this.area, altitude };
    if (spacing !== null) body.laneSpacing = spacing;
    this.change("PUT", "", body);
  }

  render() {
    const { ui, survey } = this;
    setHidden(this.element, this.unavailable || !this.ship);
    if (this.element.hidden) return;
    const active = survey?.state === "running" || survey?.state === "paused";
    const described = describeSurvey(survey);
    setHidden(ui.status, !described);
    if (described) {
      setText(ui.statusTitle, described.title);
      ui.status.dataset.state = survey.state;
      ui.progress.value = described.progress;
      const detail = survey.state === "paused" && survey.reason
        ? described.detail + (resumesByItself(survey.reason) ? " It resumes by itself." : "") + " · " + described.counted
        : described.detail;
      setText(ui.statusDetail, detail);
      const manage = !!this.host.managementKey();
      setHidden(ui.pause, survey.state !== "running");
      setHidden(ui.resume, survey.state !== "paused");
      setHidden(ui.cancel, !active);
      for (const button of [ui.pause, ui.resume, ui.cancel]) button.disabled = this.busy || !manage;
    }

    // The cruise height starts at the craft's altitude, then keeps what was typed.
    if (ui.altitude.value === "" && document.activeElement !== ui.altitude) {
      const y = this.host.marker?.live && finite(this.host.marker.y) ? this.host.marker.y : this.suggestion?.altitude;
      if (finite(y)) ui.altitude.value = String(Math.round(y));
    }
    ui.spacing.placeholder = this.suggestion ? String(this.suggestion.laneSpacing) : "auto";
    ui.spacing.title = this.suggestion?.basis ?? "";

    const area = this.area;
    setHidden(ui.clear, !area);
    if (area) {
      const { width, depth, chunks } = areaSize(area);
      setText(ui.areaText, `X ${area.minX} to ${area.maxX}, Z ${area.minZ} to ${area.maxZ} · ${width} × ${depth} blocks · ${chunks} chunks`);
    } else setText(ui.areaText, this.picker ? "No area drawn." : "This page has no map to draw on.");
    const spacing = this.spacing() ?? this.suggestion?.laneSpacing;
    const areaIssue = area ? areaProblem(area) : null;
    if (area && !areaIssue && Number.isInteger(spacing) && spacing > 0) {
      const { lanes, distance } = laneEstimate(area, spacing);
      setText(ui.estimate, `About ${lanes} ${lanes === 1 ? "lane" : "lanes"}, ${number.format(distance / 1000)} km of flying`
        + (this.spacing() === null && this.suggestion ? ". " + this.suggestion.basis : "."));
    } else setText(ui.estimate, "");
    setHidden(ui.estimate, !ui.estimate.textContent);

    ui.start.textContent = active ? "Replace survey" : "Start";
    const reason = this.startProblem();
    ui.start.disabled = this.busy || !!reason;
    ui.pick.disabled = !this.picker;
    const shown = area || !this.host.managementKey() || !this.host.usable("flight.goto") ? reason : null;
    setText(ui.reason, shown ?? "");
    setHidden(ui.reason, !shown);
    setText(ui.problem, this.problem ?? "");
    setHidden(ui.problem, !this.problem);
  }

  /**
   * Draws the area being drawn, or the survey's area and legs, on the map.
   * @param {CanvasRenderingContext2D} context
   * @param {(position: {x: number, y: number, z: number}) => {x: number, y: number}|null} project
   * @param {string} dimension the dimension on screen
   */
  draw(context, project, dimension) {
    if (!this.ship) return;
    const y = this.altitude() ?? this.host.marker?.y ?? 64;
    const hover = this.picker?.active(this) ? this.picker.hover : null;
    const draft = this.corner && hover ? areaFromCorners(this.corner, hover) : this.area;
    context.save();
    context.lineJoin = "round";
    const survey = this.survey;
    if (survey && survey.dimension === dimension && (survey.state === "running" || survey.state === "paused")) {
      outline(context, project, survey.area, survey.altitude, colors.area, []);
      legs(context, project, survey);
    }
    if (draft) outline(context, project, draft, y, colors.draft, [6, 4]);
    else if (this.corner) {
      const point = project({ x: this.corner.x, y, z: this.corner.z });
      if (point) {
        context.fillStyle = colors.draft;
        context.beginPath();
        context.arc(point.x, point.y, 4, 0, Math.PI * 2);
        context.fill();
      }
    }
    context.restore();
  }
}

function outline(context, project, area, y, color, dash) {
  const corners = [[area.minX, area.minZ], [area.maxX + 1, area.minZ], [area.maxX + 1, area.maxZ + 1], [area.minX, area.maxZ + 1]]
    .map(([x, z]) => project({ x, y, z }));
  if (corners.some(point => !point)) return;
  context.beginPath();
  corners.forEach((point, index) => index ? context.lineTo(point.x, point.y) : context.moveTo(point.x, point.y));
  context.closePath();
  context.fillStyle = color + "14";
  context.fill();
  context.setLineDash(dash);
  context.lineWidth = 2;
  context.strokeStyle = color;
  context.stroke();
  context.setLineDash([]);
}

function legs(context, project, survey) {
  const points = survey.legs.map(leg => project({ x: leg.x, y: survey.altitude, z: leg.z }));
  if (points.length < 2 || points.some(point => !point)) return;
  const current = Math.min(survey.legIndex, points.length - 1);
  context.lineWidth = 1.5;
  for (let index = 1; index < points.length; index++) {
    context.strokeStyle = index <= current ? colors.done : colors.lane;
    context.setLineDash(index <= current ? [] : [4, 4]);
    context.beginPath();
    context.moveTo(points[index - 1].x, points[index - 1].y);
    context.lineTo(points[index].x, points[index].y);
    context.stroke();
  }
  context.setLineDash([]);
  const target = points[current];
  context.strokeStyle = colors.current;
  context.lineWidth = 2;
  context.beginPath();
  context.arc(target.x, target.y, 6, 0, Math.PI * 2);
  context.stroke();
}
