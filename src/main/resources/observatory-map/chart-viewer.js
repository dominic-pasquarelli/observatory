/**
 * The chart viewer (docs/NAVIGATION.md#print-or-save-a-chart): a dialog that shows a printable
 * chart of a SID, STAR or approach. Anything on the page opens it by dispatching
 *
 *   new CustomEvent("observatory:open-chart", { detail: { kind: "sid" | "star" | "approach", id }, bubbles: true })
 *
 * on the document or an element in it. The viewer reads the chart's data with the map key, so the
 * regular map link and the management link both work, draws it with chart-svg.js and offers Print
 * and Save SVG. Print uses the `chart-open` print rules in app.css, which print only the chart.
 *
 * It only reads, and it leaves the map alone: opening, loading and closing a chart request no
 * map redraw, so an idle map stays idle behind it.
 */
import { buildChart, chartFileName, chartSvg, chartTitle } from "./chart-svg.js";

const kinds = new Set(["sid", "star", "approach"]);
const idPattern = /^[A-Za-z0-9_-]{1,64}$/;
const requestTimeout = 10000;
const names = { sid: "SID", star: "STAR", approach: "approach" };
const headings = { sid: "SID chart", star: "STAR chart", approach: "Approach chart" };

/** A failed load, with the sentence people see. */
class LoadError extends Error {}

/** A server's plain-text reason as one short sentence, or null. */
function reasonText(text) {
  const clean = String(text ?? "").replace(/[\u0000-\u001f\u007f-\u009f]+/g, " ").replace(/\s+/g, " ").trim();
  if (!clean) return null;
  const short = clean.length > 240 ? clean.slice(0, 239).trimEnd() + "…" : clean;
  return /[.!?…]$/.test(short) ? short : short + ".";
}

/** What a rejected response means, for the record the chart can't do without. */
function failure(status, kind, reason) {
  if (status === 404) return new LoadError(`This ${names[kind]} isn't available. It may have been deleted, `
    + "or this Observatory server doesn't support charts for it.");
  // A route the save can no longer resolve, such as one naming a deleted waypoint. The server says which.
  if (status === 409) return new LoadError(`This ${names[kind]} can't be charted. `
    + (reason ?? "Its saved data refers to a waypoint or landing zone that is missing."));
  if (status === 503) return new LoadError("Waiting for the world to start. Try again once it's running.");
  return new LoadError(`Couldn't load the chart (HTTP ${status}). Try again.`);
}

export class ChartViewer {
  /**
   * @param {object} options
   * @param {{fetch: (path: string, options: object) => Promise<Response>}} options.session the map's feed session
   *   (feed.js), which sends the map key
   * @param {() => void} [options.onDenied] the map key was rejected
   * @param {Document} [options.root]
   */
  constructor({ session, onDenied = () => {}, root = document }) {
    Object.assign(this, { session, onDenied, root });
    const element = id => root.getElementById(id);
    this.ui = { dialog: element("chart-viewer"), title: element("chart-viewer-title"), status: element("chart-viewer-status"),
      sheet: element("chart-sheet"), print: element("chart-print"), save: element("chart-save"), retry: element("chart-retry"),
      close: element("chart-close") };
    this.request = null;
    this.detail = null;
    this.chart = null;
    this.opener = null;
    this.active = false;
    this.download = null;
    this.pageTitle = null;
    this.bind();
  }

  bind() {
    const { ui, root } = this;
    root.addEventListener("observatory:open-chart", event => this.open(event.detail));
    ui.close.addEventListener("click", () => this.close());
    ui.retry.addEventListener("click", () => this.load(this.detail));
    ui.print.addEventListener("click", () => this.print());
    ui.save.addEventListener("click", () => this.save());
    // Keys pressed in the chart stay in the chart: the map's shortcuts and its own Escape handling don't see them.
    ui.dialog.addEventListener("keydown", event => {
      event.stopPropagation();
      if (event.key !== "Escape") return;
      event.preventDefault();
      this.close();
    });
    ui.dialog.addEventListener("cancel", event => {
      event.preventDefault();
      this.close();
    });
    // The close event arrives later, so a chart opened again in the meantime is left alone.
    ui.dialog.addEventListener("close", () => {
      if (!ui.dialog.open) this.closed();
    });
    // A printed page or a PDF takes its default name from the document title.
    const view = root.defaultView;
    view?.addEventListener("beforeprint", () => {
      if (!ui.dialog.open || !this.chart) return;
      this.pageTitle = root.title;
      root.title = this.chart.title + " · Observatory chart";
    });
    view?.addEventListener("afterprint", () => {
      if (this.pageTitle == null) return;
      root.title = this.pageTitle;
      this.pageTitle = null;
    });
  }

  /** Opens the dialog and loads the chart named by `detail`, replacing one already shown. */
  open(detail) {
    const { dialog } = this.ui;
    if (!dialog.open) {
      const active = this.root.activeElement;
      this.opener = active && active !== this.root.body ? active : null;
      dialog.showModal();
      this.active = true;
      this.root.documentElement.classList.add("chart-open");
    }
    this.load(detail);
    this.ui.close.focus();
  }

  close() {
    if (!this.ui.dialog.open) return;
    this.ui.dialog.close();
    this.closed();
  }

  /** Cleans up once after the dialog closes, however it closed, and returns focus to what opened it. */
  closed() {
    if (!this.active) return;
    this.active = false;
    this.request?.controller.abort();
    this.request = null;
    this.chart = null;
    this.root.documentElement.classList.remove("chart-open");
    this.ui.sheet.replaceChildren();
    this.revokeDownload();
    const opener = this.opener;
    this.opener = null;
    if (opener?.isConnected && typeof opener.focus === "function") opener.focus();
  }

  setState(state, message) {
    const { ui } = this;
    ui.dialog.dataset.state = state;
    ui.status.textContent = message;
    ui.status.dataset.state = state;
    ui.sheet.setAttribute("aria-busy", String(state === "loading"));
    ui.print.disabled = ui.save.disabled = state !== "ready";
    ui.retry.hidden = state !== "error";
  }

  async load(detail) {
    this.request?.controller.abort();
    const controller = new AbortController();
    const request = { detail, controller };
    this.request = request;
    this.detail = detail;
    this.chart = null;
    this.ui.sheet.replaceChildren();
    const kind = kinds.has(detail?.kind) ? detail.kind : null;
    this.ui.title.textContent = kind ? headings[kind] : "Chart";
    // Try again hides while loading; focus moves to Close rather than leaving the dialog.
    if (this.root.activeElement === this.ui.retry) this.ui.close.focus();
    this.setState("loading", "Loading the chart…");
    try {
      if (!kind || typeof detail.id !== "string" || !idPattern.test(detail.id)) throw new LoadError("This chart link isn't valid.");
      const input = kind === "approach" ? await this.approachData(detail.id, controller.signal)
        : await this.procedureData(kind, detail.id, controller.signal);
      if (this.request !== request) return;
      const model = buildChart(input);
      this.show(model, chartSvg(model, { idPrefix: "chart" }));
    } catch (error) {
      if (this.request !== request) return;
      const message = error instanceof LoadError ? error.message
        : "The server sent chart data this map can't read. Update Observatory, then try again.";
      this.setState("error", message);
      // Moving focus to Try again keeps keyboard users next to the way forward.
      if (this.ui.dialog.contains(this.root.activeElement) || this.root.activeElement === this.root.body) this.ui.retry.focus();
    }
  }

  /** GET `path` with the map key: `{status, run, data, reason}`. Throws a LoadError for a lost connection. */
  async get(path, signal) {
    let response;
    try {
      response = await this.session.fetch(path, { signal: AbortSignal.any([signal, AbortSignal.timeout(requestTimeout)]) });
    } catch (error) {
      if (signal.aborted) throw error;
      throw new LoadError(error?.name === "TimeoutError" ? "Observatory didn't answer in time. Check the connection and try again."
        : "Couldn't reach Observatory. Check that the world and the map are running, then try again.");
    }
    if (response.status === 401 || response.status === 403) {
      this.onDenied();
      throw new LoadError("This map link no longer has access. Open a new map link from Minecraft.");
    }
    const result = { status: response.status, run: response.headers.get("X-Observatory-Run"), data: null, reason: null };
    try {
      if (response.status === 200) result.data = await response.json();
      else if (/^text\/plain\b/.test(response.headers.get("Content-Type") ?? "")) result.reason = reasonText(await response.text());
    } catch (error) {
      if (signal.aborted) throw error;
      if (response.status === 200) result.status = 422;
    }
    return result;
  }

  /** The airfield, zones and obstructions for a chart in `dimension`, and which of them couldn't be loaded. */
  async context(dimension, airfieldId, signal) {
    const query = "?" + new URLSearchParams({ dimension });
    const [airfield, zones, obstructions] = await Promise.all([
      airfieldId ? this.get("/api/v1/airfields/" + encodeURIComponent(airfieldId), signal) : null,
      this.get("/api/v1/zones" + query, signal),
      this.get("/api/v1/obstructions" + query, signal)
    ]);
    const listed = (result, name) => result.status === 200 && result.data?.schemaVersion === 1
      && result.data.dimension === dimension && Array.isArray(result.data[name]);
    const unavailable = [];
    if (airfield && (airfield.status !== 200 || airfield.data?.id !== airfieldId)) unavailable.push("airfield");
    if (!listed(zones, "zones")) unavailable.push("zones");
    if (!listed(obstructions, "obstructions")) unavailable.push("obstructions");
    return { results: [airfield, zones, obstructions].filter(Boolean), unavailable,
      airfield: unavailable.includes("airfield") ? null : airfield?.data ?? null,
      zones: unavailable.includes("zones") ? [] : zones.data.zones,
      obstructions: unavailable.includes("obstructions") ? [] : obstructions.data.obstructions };
  }

  /**
   * A SID or STAR: the reference geometry, the record for its name, then its airfield and the
   * dimension's zones and obstructions. A write between the two first reads is retried once.
   */
  async procedureData(kind, id, signal) {
    const path = "/api/v1/procedures/" + encodeURIComponent(id);
    for (let attempt = 0; ; attempt++) {
      const [geometry, record] = await Promise.all([this.get(path + "/geometry", signal), this.get(path, signal)]);
      if (geometry.status !== 200) throw failure(geometry.status, kind, geometry.reason);
      const data = geometry.data;
      if (data?.schemaVersion !== 1 || data.procedureId !== id || typeof data.dimension !== "string") {
        throw new LoadError("The server sent chart data this map can't read. Update Observatory, then try again.");
      }
      const procedure = record.status === 200 && record.data?.id === id ? record.data : null;
      if (procedure && procedure.revision !== data.revision && attempt === 0) continue;
      const context = await this.context(data.dimension, data.airfieldId, signal);
      this.sameRun([geometry, record, ...context.results]);
      return { kind: data.kind === "sid" || data.kind === "star" ? data.kind : kind, geometry: data, procedure, ...context };
    }
  }

  /** An approach: the record with its gates, its reference geometry, then its airfield, zones and obstructions. */
  async approachData(id, signal) {
    const path = "/api/v1/approaches/" + encodeURIComponent(id);
    for (let attempt = 0; ; attempt++) {
      const [record, geometry] = await Promise.all([this.get(path, signal), this.get(path + "/geometry", signal)]);
      if (record.status !== 200) throw failure(record.status, "approach", record.reason);
      if (geometry.status !== 200) throw failure(geometry.status, "approach", geometry.reason);
      const approach = record.data;
      if (approach?.id !== id || typeof approach.dimension !== "string" || geometry.data?.approachId !== id) {
        throw new LoadError("The server sent chart data this map can't read. Update Observatory, then try again.");
      }
      if (approach.revision !== geometry.data.revision) {
        if (attempt === 0) continue;
        throw new LoadError("The approach changed while the chart was loading. Try again.");
      }
      const [context, links] = await Promise.all([this.context(approach.dimension, approach.airfieldId, signal),
        this.approachLinks(approach, signal)]);
      this.sameRun([record, geometry, ...context.results, ...links.results]);
      return { kind: "approach", approach, geometry: geometry.data, ...context, fixes: links.fixes, arrivals: links.arrivals,
        unavailable: [...context.unavailable, ...links.unavailable] };
    }
  }

  /**
   * An approach's links to fixes and STARs: the fix names when a gate uses a fix, and the airfield's
   * STARs, with the server's `feeds`, when the first gate uses one. Either can be missing.
   */
  async approachLinks(approach, signal) {
    const { dimension, airfieldId } = approach;
    const usesFix = approach.gates.some(gate => typeof gate?.fixId === "string");
    const canBeFed = typeof airfieldId === "string" && typeof approach.gates[0]?.fixId === "string";
    const [fixes, arrivals] = await Promise.all([
      usesFix ? this.get("/api/v1/fixes?" + new URLSearchParams({ dimension }), signal) : null,
      canBeFed ? this.get("/api/v1/procedures?" + new URLSearchParams({ dimension, airfieldId, kind: "star" }), signal) : null
    ]);
    const listed = (result, name) => result?.status === 200 && result.data?.schemaVersion === 1
      && result.data.dimension === dimension && Array.isArray(result.data[name]);
    const unavailable = [];
    if (fixes && !listed(fixes, "fixes")) unavailable.push("fixes");
    if (arrivals && !listed(arrivals, "procedures")) unavailable.push("arrivals");
    return { results: [fixes, arrivals].filter(Boolean), unavailable,
      fixes: listed(fixes, "fixes") ? fixes.data.fixes : undefined,
      arrivals: listed(arrivals, "procedures") ? arrivals.data.procedures : undefined };
  }

  /** Throws when the responses came from different listener runs: the world restarted while loading. */
  sameRun(results) {
    const runs = new Set(results.map(result => result.run).filter(Boolean));
    if (runs.size > 1) throw new LoadError("The world restarted while the chart was loading. Try again.");
  }

  show(model, svg) {
    const parsed = new DOMParser().parseFromString(svg, "image/svg+xml");
    if (parsed.documentElement.localName !== "svg" || parsed.getElementsByTagName("parsererror").length) {
      throw new LoadError("This chart couldn't be drawn.");
    }
    const sheet = this.root.importNode(parsed.documentElement, true);
    // The page's CSS sizes the chart on screen and on paper; the saved file keeps its A4 size.
    sheet.removeAttribute("width");
    sheet.removeAttribute("height");
    this.ui.sheet.replaceChildren(sheet);
    this.chart = { svg, title: chartTitle(model), fileName: chartFileName(model) };
    this.ui.title.textContent = this.chart.title;
    this.setState("ready", "Ready to print or save.");
  }

  print() {
    if (this.chart) this.root.defaultView.print();
  }

  /** Downloads the chart as a standalone SVG file. */
  save() {
    if (!this.chart) return;
    this.revokeDownload();
    const blob = new Blob(['<?xml version="1.0" encoding="UTF-8"?>\n', this.chart.svg, "\n"], { type: "image/svg+xml" });
    this.download = URL.createObjectURL(blob);
    const link = this.root.createElement("a");
    link.href = this.download;
    link.download = this.chart.fileName;
    link.hidden = true;
    // Inside the modal dialog, so the rest of the page being inert doesn't matter.
    this.ui.dialog.append(link);
    link.click();
    link.remove();
    this.ui.status.textContent = "Saved as " + this.chart.fileName + ".";
  }

  revokeDownload() {
    if (!this.download) return;
    // A download still starting keeps its own reference to the file.
    const url = this.download;
    this.download = null;
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
}
