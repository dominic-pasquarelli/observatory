/**
 * Browser map updates (docs/decisions/0013-live-browser-assets.md). Shows the listener's active
 * browser bundle in Settings; a management link can apply a staged bundle or roll back. When the
 * active bundle differs from the one this page loaded, the page saves its view and reloads.
 *
 * The status poll is a feed on the map's session (feed.js), so it shares the map key, pauses
 * while the page is hidden and yields to live positions.
 */
import { createFeed } from "./feed.js";

const endpoint = "/api/v1/web-update";
const openInterval = 2500;
const closedInterval = 20000;
const versionPattern = /^[A-Za-z0-9][A-Za-z0-9._+-]{0,63}$/;
const bundlePattern = /^[a-f0-9]{12,64}$/;

function readStatus(data) {
  if (!versionPattern.test(data?.version ?? "") || !bundlePattern.test(data?.bundleId ?? "")
      || typeof data.staged !== "boolean" || typeof data.rollbackAvailable !== "boolean") {
    throw new Error("Invalid map update response");
  }
  return data;
}

export class WebUpdate {
  /**
   * @param {object} options
   * @param options.session the map's feed session; its key reads the status
   * @param {() => string} options.managementKey the management key, or ""
   * @param {() => void} options.saveView saves the map view before a reload
   * @param {() => boolean} options.hasEdits whether an unsaved edit would be lost by a reload
   * @param {() => boolean} options.canPoll whether the world is live
   */
  constructor({ session, managementKey, saveView, hasEdits, canPoll }) {
    Object.assign(this, { session, managementKey, saveView, hasEdits, canPoll });
    this.loadedBundle = document.querySelector('meta[name="observatory-web-bundle"]')?.content;
    this.settings = document.getElementById("map-settings");
    this.section = document.getElementById("map-update");
    this.version = document.getElementById("map-update-version");
    this.message = document.getElementById("map-update-status");
    this.apply = document.getElementById("map-update-apply");
    this.rollback = document.getElementById("map-update-rollback");
    this.refresh = document.getElementById("map-update-refresh");
    this.apply.addEventListener("click", () => this.activate(false));
    this.rollback.addEventListener("click", () => this.activate(true));
    this.refresh.addEventListener("click", () => this.reload());
    this.feed = createFeed(session, {
      name: "webUpdate", cycle: request => this.poll(request), timeout: 4500, priority: "low", backoff: 4,
      // Poll often only while Settings, which shows the status, is open.
      interval: () => this.settings.open ? openInterval : closedInterval,
      wanted: () => Boolean(this.loadedBundle && this.session.key && !this.busy && this.canPoll())
    });
    this.settings.addEventListener("toggle", () => this.sync(true));
    document.addEventListener("visibilitychange", () => this.sync(true));
  }

  /** Polls the status after the current interval, or at once when `immediate`; stops when it can't. */
  sync(immediate = false) {
    this.feed.sync(immediate ? 0 : this.settings.open ? openInterval : closedInterval);
    if (immediate && this.feed.scheduled) this.feed.expedite(0);
  }

  async poll(request) {
    // Errors and invalid responses retry with backoff without interrupting map rendering.
    const response = await request.fetch(endpoint);
    if (!response.ok) return;
    this.status = readStatus(await request.json(response));
    this.render();
  }

  render() {
    const status = this.status;
    if (!status) return;
    const changed = status.bundleId !== this.loadedBundle;
    const canManage = Boolean(this.managementKey());
    this.section.hidden = false;
    this.version.textContent = status.version;
    this.settings.dataset.updateReady = String(changed || status.staged && canManage);
    this.apply.hidden = changed || !canManage || !status.staged;
    this.rollback.hidden = changed || !canManage || !status.rollbackAvailable;
    this.refresh.hidden = !changed;
    this.apply.disabled = this.rollback.disabled = this.refresh.disabled = Boolean(this.busy);
    this.message.textContent = this.feedback || (changed ? "An updated map is ready to open."
      : status.staged && canManage ? "A staged map update is ready." : "Current map version");
  }

  reload() {
    if (this.hasEdits()) {
      this.feedback = "Save or cancel the open edit before refreshing.";
      this.render();
      return;
    }
    this.saveView();
    location.reload();
  }

  async activate(rollback) {
    const key = this.managementKey();
    if (!key || this.busy) return;
    if (this.hasEdits()) {
      this.feedback = "Save or cancel the open edit before updating.";
      this.render();
      return;
    }
    this.feed.stop();
    this.busy = true;
    this.feedback = rollback ? "Restoring previous map…" : "Applying update…";
    this.render();
    try {
      const response = await fetch(endpoint + (rollback ? "?action=rollback" : ""), {
        method: "POST", cache: "no-store", redirect: "error", signal: AbortSignal.timeout(7500),
        headers: { Authorization: "Bearer " + key }
      });
      if (!response.ok) {
        this.feedback = response.status === 401 || response.status === 403 ? "Open the private management link to update."
          : response.status === 404 ? "Stage the map update on the Minecraft host first."
          : response.status === 409 ? (rollback ? "There is no previous map version to restore." : "There is no new staged update to apply.")
          : "The map bundle could not be applied. Check the bundle and server log.";
        return;
      }
      this.status = readStatus(await response.json());
      this.feedback = "";
      if (this.status.bundleId !== this.loadedBundle) this.reload();
    } catch {
      this.feedback = "The map update could not be confirmed. Check the current version before retrying.";
    } finally {
      this.busy = false;
      this.render();
      this.sync(true);
    }
  }
}
