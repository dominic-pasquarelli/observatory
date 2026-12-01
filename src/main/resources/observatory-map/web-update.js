const endpoint = "/api/v1/web-update";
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
  constructor({ readKey, managementKey, saveView, hasEdits, canPoll }) {
    Object.assign(this, { readKey, managementKey, saveView, hasEdits, canPoll });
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
    this.settings.addEventListener("toggle", () => this.sync(true));
    document.addEventListener("visibilitychange", () => this.sync(true));
  }

  sync(immediate = false) {
    if (!this.loadedBundle || !this.readKey() || !this.canPoll() || document.hidden) {
      clearTimeout(this.timer);
      this.timer = null;
      this.request?.abort();
      this.request = null;
      return;
    }
    if (this.request || this.busy || this.timer && !immediate) return;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => this.poll(), immediate ? 0 : this.settings.open ? 2500 : 20000);
  }

  async poll() {
    this.timer = null;
    if (this.busy || !this.canPoll() || document.hidden) return;
    const request = new AbortController();
    this.request = request;
    const timeout = setTimeout(() => request.abort(), 4500);
    try {
      const response = await fetch(endpoint, {
        cache: "no-store", redirect: "error", signal: request.signal,
        headers: { Authorization: "Bearer " + this.readKey() }
      });
      if (!response.ok || request.signal.aborted) return;
      const status = readStatus(await response.json());
      if (!request.signal.aborted && this.request === request) {
        this.status = status;
        this.render();
      }
    } catch {
      // Retry status without interrupting map rendering.
    } finally {
      clearTimeout(timeout);
      if (this.request === request) {
        this.request = null;
        this.sync();
      }
    }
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
    this.request?.abort();
    this.request = null;
    clearTimeout(this.timer);
    this.timer = null;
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
