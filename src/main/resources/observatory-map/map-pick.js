/**
 * Picks points on the map for any panel: one click per point, with a banner naming what the click sets and a Cancel
 * button. It is separate from the Navigation drawer's placement (navigation.js), which edits charts with the
 * management key; a pick here only hands world coordinates to its caller.
 *
 * The host (app.js) passes clicks to `placeAt` before selecting, the pointer to `pointer`, and Escape to `stop`.
 */
export class MapPick {
  /**
   * @param {object} options
   * @param {HTMLElement} options.banner the banner element, holding a `[role=status]` label and a Cancel button
   * @param {HTMLElement} options.map the map element, which shows a crosshair while picking
   * @param {(point: {x: number, y: number}) => {x: number, y: number, z: number}|null} options.worldAt
   *   the world point under a viewport point
   * @param {() => void} [options.invalidated] redraws the map
   * @param {() => void} [options.onStart] ends any other pick on the map, such as the Navigation drawer's
   */
  constructor({ banner, map, worldAt, invalidated = () => {}, onStart = () => {} }) {
    Object.assign(this, { banner, map, worldAt, invalidated, onStart });
    this.label = banner.querySelector("[role=status]");
    this.request = null;
    this.hover = null;
    banner.querySelector("button")?.addEventListener("click", () => this.stop(true));
  }

  /** Whether a pick is in progress, optionally for `owner`. */
  active(owner = undefined) {
    return !!this.request && (owner === undefined || this.request.owner === owner);
  }

  /**
   * Starts a pick, replacing one in progress.
   * @param {object} request
   * @param request.owner who asked, so a panel can tell its own pick apart
   * @param {string} request.label what the click sets, such as "Click the map to set the Go to target"
   * @param {(position: {x: number, y: number, z: number}) => void} request.place receives the picked point
   * @param {HTMLElement} [request.button] gets aria-pressed while picking and focus when cancelled
   * @param {() => void} [request.cancelled] called when the pick is cancelled or replaced
   */
  start(request) {
    this.stop();
    this.onStart();
    this.request = request;
    request.button?.setAttribute("aria-pressed", "true");
    this.label.textContent = request.label;
    this.banner.hidden = false;
    this.map.classList.add("picking");
    this.map.focus({ preventScroll: true });
    this.invalidated();
  }

  /** Changes the banner's text while the same pick goes on. */
  relabel(label) {
    if (this.request) this.label.textContent = this.request.label = label;
  }

  /**
   * Ends the pick in progress without placing anything.
   * @returns {boolean} whether one was in progress
   */
  stop(returnFocus = false) {
    const request = this.request;
    if (!request) return false;
    this.finish();
    request.cancelled?.();
    if (returnFocus && request.button?.isConnected) request.button.focus();
    return true;
  }

  finish() {
    this.request.button?.setAttribute("aria-pressed", "false");
    this.request = null;
    this.hover = null;
    this.banner.hidden = true;
    this.map.classList.remove("picking");
    this.invalidated();
  }

  /**
   * Places the pick at viewport point `point`.
   * @returns {boolean} whether the click was taken by a pick
   */
  placeAt(point) {
    const request = this.request;
    if (!request) return false;
    const position = point ? this.worldAt(point) : null;
    if (!position || ![position.x, position.y, position.z].every(Number.isFinite)) return true;
    this.finish();
    request.place(position);
    return true;
  }

  /** Follows the pointer, so a panel can preview the pick. */
  pointer(point) {
    if (!this.request) return;
    this.hover = point ? this.worldAt(point) : null;
    this.invalidated();
  }
}
