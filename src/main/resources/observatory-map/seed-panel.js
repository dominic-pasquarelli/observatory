/**
 * The Seed drawer: switches for the seed layers, the seed itself (management link only), what is
 * in view, the selected structure, the loaded-chunk comparison and the limits of the prediction.
 * It reads the explorer (seed-explorer.js) and never fetches on its own.
 */
import { seedLayerDefaults } from "./seed-explorer.js";
import { biomeColor, cssColor, lightBackground, structureStyle, words } from "./seed-palette.js";
import { driftVisible, slimeVisible } from "./seed-tiles.js";

const storage = "observatory.map.seed";
const refreshMillis = 250;
const ids = [
  "map-seed", "seed-enabled", "seed-status", "seed-identity", "seed-value", "seed-copy", "seed-biomes", "seed-biome-y",
  "seed-opacity", "seed-structures", "seed-slime", "seed-spawn", "seed-drift", "seed-selection", "seed-selection-title",
  "seed-selection-facts", "seed-selection-center", "seed-selection-copy", "seed-selection-close", "seed-drift-section",
  "seed-drift-summary", "seed-structure-section", "seed-structure-list", "seed-structure-empty", "seed-structures-all",
  "seed-structures-none", "seed-biome-section", "seed-biome-list", "seed-notes", "seed-hover", "seed-action-status"
];

export class SeedPanel {
  /**
   * @param explorer the SeedExplorer this drawer controls.
   * @param center moves the map to world `x`, `z`.
   * @param twoD whether the map shows the 2D view the layers draw on.
   */
  constructor(explorer, { center, twoD }) {
    this.explorer = explorer;
    this.center = center;
    this.twoD = twoD;
    this.elements = Object.fromEntries(ids.map(id => [id, document.getElementById(id)]));
    this.timer = 0;
    this.lastRefresh = 0;
    this.heightsFor = null;
    this.selectionShown = null;
    const saved = readSaved();
    this.hidden = new Set(saved.hidden);
    explorer.setLayers(saved.layers);
    explorer.setHidden(this.hidden);
    this.showLayers(saved.layers);
    this.bind();
    this.refresh();
  }

  bind() {
    const { elements, explorer } = this;
    const toggles = { "seed-enabled": "enabled", "seed-biomes": "biomes", "seed-structures": "structures",
      "seed-slime": "slime", "seed-spawn": "spawn", "seed-drift": "drift" };
    for (const [id, layer] of Object.entries(toggles)) {
      elements[id].addEventListener("change", () => this.change({ [layer]: elements[id].checked }));
    }
    elements["seed-biome-y"].addEventListener("change", () => {
      const value = elements["seed-biome-y"].value;
      this.change({ y: value === "surface" ? "surface" : Number(value) });
    });
    elements["seed-opacity"].addEventListener("input", () => this.change({ opacity: Number(elements["seed-opacity"].value) / 100 }));
    elements["seed-structures-all"].addEventListener("click", () => this.setHidden([]));
    elements["seed-structures-none"].addEventListener("click", () => {
      const summary = explorer.summary;
      if (summary) this.setHidden([...this.hidden, ...[...explorer.inView.structures.keys()].map(index => summary.structures[index].id)]);
    });
    elements["seed-copy"].addEventListener("click", () => this.copy(elements["seed-value"].textContent, elements["seed-value"]));
    elements["seed-selection-close"].addEventListener("click", () => explorer.select(null));
    elements["seed-selection-center"].addEventListener("click", () => {
      const selected = explorer.selected;
      if (selected) this.center(selected.x, selected.z);
    });
    elements["seed-selection-copy"].addEventListener("click", () => {
      const selected = explorer.selected;
      if (selected) this.copy([selected.x, selected.y, selected.z].filter(Number.isFinite).join(" "));
    });
    elements["map-seed"].addEventListener("toggle", () => this.refresh(true));
  }

  change(layers) {
    this.explorer.setLayers(layers);
    save(this.explorer.layers, this.hidden);
    this.refresh(true);
  }

  setHidden(hidden) {
    this.hidden = new Set(hidden);
    this.explorer.setHidden(this.hidden);
    save(this.explorer.layers, this.hidden);
    this.refresh(true);
  }

  showLayers(layers) {
    const { elements } = this;
    elements["seed-enabled"].checked = layers.enabled;
    elements["seed-biomes"].checked = layers.biomes;
    elements["seed-structures"].checked = layers.structures;
    elements["seed-slime"].checked = layers.slime;
    elements["seed-spawn"].checked = layers.spawn;
    elements["seed-drift"].checked = layers.drift;
    elements["seed-opacity"].value = String(Math.round(layers.opacity * 100));
  }

  /** Refreshes the drawer at most every `refreshMillis`, or now with `immediate`. */
  refresh(immediate = false) {
    const wait = immediate ? 0 : Math.max(0, this.lastRefresh + refreshMillis - performance.now());
    if (this.timer && !immediate) return;
    clearTimeout(this.timer);
    this.timer = setTimeout(() => {
      this.timer = 0;
      this.lastRefresh = performance.now();
      this.render();
    }, wait);
  }

  render() {
    const { elements, explorer } = this;
    const summary = explorer.summary;
    // The drawer shows only when the server offers the seed explorer to the key this tab holds.
    elements["map-seed"].hidden = !explorer.available;
    if (elements["map-seed"].hidden) return;
    setText(elements["seed-status"], this.status());
    elements["seed-identity"].hidden = !summary?.seed;
    setText(elements["seed-value"], summary?.seed ?? "");
    this.showHeights(summary);
    elements["seed-slime"].disabled = !!summary && !summary.slime.available;
    elements["seed-slime"].closest("label").title = summary && !summary.slime.available
      ? "No biome in this dimension lists slimes among its spawns" : "Chunks where slimes may spawn below Y 40, from the seed";
    if (!elements["map-seed"].open) return;
    this.showSelection(summary);
    this.showDrift(summary);
    this.showStructures(summary);
    this.showBiomes(summary);
    this.showNotes(summary);
  }

  status() {
    const explorer = this.explorer;
    const dimension = explorer.dimension;
    if (!dimension) return "Waiting for the map.";
    switch (dimension.status) {
      case "denied":
        return "This link cannot open the seed explorer. Open the map with the management link.";
      case "missing":
        return "Not available: the seed explorer is turned off on this server, or this dimension is not loaded.";
      case "failed":
        return "Could not load seed data. Trying again.";
      case "preparing":
        return "The server is preparing seed data…";
      case "ready":
        break;
      default:
        return "Loading seed data…";
    }
    if (!explorer.layers.enabled) return "Turn on Show seed layers to draw the predictions on the map.";
    if (!this.twoD()) return "Seed layers draw on the 2D map. Switch to 2D to see them.";
    const loading = explorer.inView.loading;
    return loading ? "Predicting… " + loading + (loading === 1 ? " tile" : " tiles") + " to go."
      : "Predicted from this server's current worldgen.";
  }

  /** The height choices: the surface, then fixed slices through the dimension's build height. */
  showHeights(summary) {
    const select = this.elements["seed-biome-y"];
    const key = summary ? summary.dimension + "|" + summary.minY + "|" + summary.maxY : null;
    if (key === this.heightsFor) return;
    this.heightsFor = key;
    select.replaceChildren(new Option("Surface", "surface"));
    if (summary) {
      const step = summary.maxY - summary.minY > 256 ? 32 : 16;
      for (let y = Math.ceil(summary.minY / step) * step; y <= summary.maxY; y += step) {
        select.append(new Option("Y " + y, String(y)));
      }
    }
    const wanted = String(this.explorer.layers.y);
    if ([...select.options].some(option => option.value === wanted)) select.value = wanted;
    else {
      select.value = "surface";
      if (wanted !== "surface") this.explorer.setLayers({ y: "surface" });
    }
  }

  showSelection(summary) {
    const { elements, explorer } = this;
    const selected = explorer.selected;
    elements["seed-selection"].hidden = !selected || !summary;
    if (!selected || !summary || this.selectionShown === selected) return;
    this.selectionShown = selected;
    const facts = [];
    let title;
    if (selected.kind === "spawn") {
      title = "World spawn";
      facts.push(["Position", coordinates(selected)]);
      facts.push(["Meaning", "The world's shared spawn point. Players spawn within the spawn radius around it."]);
    } else {
      const structure = summary.structures[selected.structure];
      title = structure ? words(structure.id) : "Unknown structure";
      if (structure) facts.push(["Structure", structure.id]);
      if (selected.kind === "unexpected") {
        facts.push(["Found", "A loaded chunk stores this structure start, but the prediction has none here."]);
      } else {
        const set = summary.sets[selected.set];
        if (set) facts.push(["Placement", set.id + " · " + placement(set)]);
        facts.push(["Prediction", predictionStatus(selected.status, summary)]);
      }
      facts.push(["Position", coordinates(selected)]);
      facts.push(["Start chunk", selected.chunkX + ", " + selected.chunkZ]);
    }
    setText(elements["seed-selection-title"], title);
    elements["seed-selection-facts"].replaceChildren(...facts.flatMap(([term, value]) => [element("dt", term), element("dd", value)]));
  }

  showDrift(summary) {
    const { elements, explorer } = this;
    const section = elements["seed-drift-section"];
    section.hidden = !summary || !explorer.layers.enabled || !explorer.layers.drift;
    if (section.hidden) return;
    const scene = explorer.scene;
    const drift = explorer.inView.drift;
    let text;
    if (!this.twoD()) text = "Switch to the 2D map to compare loaded chunks.";
    else if (scene && !driftVisible(scene.camera.scale, scene.view)) text = "Zoom in to compare: views up to 2,560 blocks across.";
    else if (!drift) text = "Reading loaded chunks…";
    else if (!drift.compared) text = "No chunk in view is loaded, so nothing was compared. Unloaded chunks are never loaded or generated for this.";
    else {
      text = plural(drift.compared, "loaded chunk") + " compared; " + plural(drift.differing, "chunk")
        + (drift.differing === 1 ? " stores" : " store") + " biomes that differ from the prediction (orange).";
      text += drift.structuresCompared
        ? " Structure starts: " + drift.matched + " matched, " + drift.missing + " missing (red ×), " + drift.unexpected + " unexpected (orange ◆)."
        : " Structure starts were not compared because this world generates no structures.";
      if (drift.oldest !== null) text += " Read " + age(drift.oldest) + ".";
      if (drift.errors.length) text += " Some chunks could not be read: " + drift.errors[0];
    }
    setText(elements["seed-drift-summary"], text);
  }

  showStructures(summary) {
    const { elements, explorer } = this;
    const section = elements["seed-structure-section"];
    section.hidden = !summary || !explorer.layers.enabled || !explorer.layers.structures;
    if (section.hidden) return;
    const counts = [...explorer.inView.structures].sort((first, second) => second[1] - first[1]
      || summary.structures[first[0]].id.localeCompare(summary.structures[second[0]].id));
    elements["seed-structure-empty"].hidden = counts.length > 0;
    const rows = counts.map(([index, count]) => {
      const structure = summary.structures[index];
      const style = structureStyle(structure);
      const label = element("label", "", "layer seed-structure-row");
      label.title = structure.id;
      const key = element("span", style.shape === "star" ? "★" : style.glyph, "seed-glyph seed-glyph-" + style.shape);
      key.style.background = style.shape === "star" ? "transparent" : cssColor(style.color);
      key.style.color = style.shape === "star" ? cssColor(style.color) : lightBackground(style.color) ? "#10191f" : "#ffffff";
      key.setAttribute("aria-hidden", "true");
      const name = element("span", words(structure.id) + " ");
      name.append(element("span", String(count), "entity-count"));
      const input = element("input");
      input.type = "checkbox";
      input.dataset.id = structure.id;
      input.addEventListener("change", () => {
        const hidden = new Set(this.hidden);
        if (input.checked) hidden.delete(structure.id);
        else hidden.add(structure.id);
        this.setHidden(hidden);
      });
      label.append(key, name, input);
      return element("li", label);
    });
    const list = elements["seed-structure-list"];
    replaceList(list, rows, counts.map(([index, count]) => index + ":" + count).join(","));
    for (const input of list.querySelectorAll("input")) input.checked = !this.hidden.has(input.dataset.id);
  }

  showBiomes(summary) {
    const { elements, explorer } = this;
    const section = elements["seed-biome-section"];
    section.hidden = !summary || !explorer.layers.enabled || !explorer.layers.biomes;
    if (section.hidden) return;
    const shares = explorer.biomesInView();
    const rows = shares.map(({ index, share }) => {
      const biome = summary.biomes[index];
      const button = element("button", "", "seed-biome-row");
      button.type = "button";
      button.title = biome.id + " · click to highlight";
      button.dataset.index = String(index);
      const swatch = element("span", "", "seed-swatch");
      swatch.style.background = cssColor(biomeColor(biome));
      swatch.setAttribute("aria-hidden", "true");
      button.append(swatch, element("span", biome.name), element("span", percent(share), "entity-count"));
      button.addEventListener("click", () => {
        explorer.setHighlight(explorer.highlight === index ? null : index);
        this.refresh(true);
      });
      return element("li", button);
    });
    const list = elements["seed-biome-list"];
    replaceList(list, rows, shares.map(({ index, share }) => index + ":" + percent(share)).join(","));
    for (const button of list.querySelectorAll("button")) {
      button.setAttribute("aria-pressed", String(explorer.highlight === Number(button.dataset.index)));
    }
  }

  showNotes(summary) {
    const { elements, explorer } = this;
    const notes = [];
    if (summary) {
      const view = explorer.inView;
      notes.push("Predictions come from this server's current worldgen: its seed, datapacks and mods. Chunks generated "
        + "before worldgen changed keep what they were generated with; turn on Compare loaded chunks to check.");
      if (explorer.layers.y !== "surface") notes.push("Biomes at Y " + explorer.layers.y + ", so cave biomes show.");
      if (view.omitted.size) {
        notes.push("Zoom in to see: " + [...view.omitted].map(index => words(summary.sets[index].id)).join(", ") + ".");
      }
      if (view.truncated) notes.push("Too many candidate positions in view; some structures are left out. Zoom in.");
      if (view.pending) notes.push("Checking " + plural(view.pending, "candidate position") + " (faint rings).");
      for (const error of [...view.errors].slice(0, 2)) notes.push("A structure check failed: " + error);
      if (!summary.structuresEnabled) notes.push("This world does not generate structures, so none of the predicted starts exist in it.");
      if (explorer.layers.slime && summary.slime.available) {
        const scene = explorer.scene;
        if (scene && !slimeVisible(scene.camera.scale)) notes.push("Zoom in to see slime chunks.");
        for (const limit of summary.slime.limits) notes.push(limit);
      }
      notes.push("Generator: " + (summary.generator || "unknown") + " · biome source: " + (summary.biomeSource || "unknown") + ".");
    }
    replaceList(elements["seed-notes"], notes.map(note => element("li", note)), notes.join("\n"));
  }

  /** The footer line for world `x`, `z` under the pointer, or hides it. */
  showPointer(position) {
    const hover = this.elements["seed-hover"];
    const described = position && this.twoD() ? this.explorer.describe(position.x, position.z) : null;
    const parts = [];
    if (described) {
      if (described.biome !== null) parts.push(this.explorer.name("biomes", described.biome));
      if (described.slime) parts.push("slime chunk");
      const drift = described.drift;
      if (drift?.differing && drift.stored !== null) parts.push("loaded chunk stores " + this.explorer.name("biomes", drift.stored));
    }
    hover.hidden = !parts.length;
    setText(hover, parts.length ? "Predicted: " + parts.join(" · ") : "");
  }

  async copy(text, fallback = null) {
    const status = this.elements["seed-action-status"];
    try {
      await navigator.clipboard.writeText(text);
      setText(status, "Copied.");
    } catch {
      // The clipboard API needs a secure page; select the text so it can be copied by hand.
      if (fallback) getSelection()?.selectAllChildren(fallback);
      setText(status, fallback ? "Selected. Press Ctrl+C or ⌘C to copy." : text);
    }
    clearTimeout(this.statusTimer);
    this.statusTimer = setTimeout(() => setText(status, ""), 4000);
  }
}

function readSaved() {
  try {
    const saved = JSON.parse(localStorage.getItem(storage)) ?? {};
    const layers = { ...seedLayerDefaults };
    for (const key of ["enabled", "biomes", "structures", "slime", "spawn", "drift"]) {
      if (typeof saved[key] === "boolean") layers[key] = saved[key];
    }
    if (saved.y === "surface" || Number.isInteger(saved.y)) layers.y = saved.y;
    if (Number.isFinite(saved.opacity)) layers.opacity = Math.max(.2, Math.min(1, saved.opacity));
    const hidden = Array.isArray(saved.hidden) ? saved.hidden.filter(id => typeof id === "string" && id.length <= 256).slice(0, 512) : [];
    return { layers, hidden };
  } catch {
    return { layers: { ...seedLayerDefaults }, hidden: [] };
  }
}

function save(layers, hidden) {
  try {
    localStorage.setItem(storage, JSON.stringify({ ...layers, hidden: [...hidden] }));
  } catch {
    // Preferences last for this page only when storage is unavailable.
  }
}

function placement(set) {
  if (set.kind === "rings") return "concentric rings";
  if (set.kind === "random_spread" && set.spacing) {
    return "one attempt per " + set.spacing + "-chunk cell, at least " + set.separation + " chunks apart";
  }
  return words(set.placement || "custom placement").toLowerCase();
}

function predictionStatus(status, summary) {
  if (status === "matched") return "A loaded chunk holds this structure start.";
  if (status === "missing") return "The loaded chunk holds no such start: worldgen changed after it generated, or placement failed.";
  return summary.structuresEnabled
    ? "Predicted; not checked against the world. The structure's pieces may still fail to place."
    : "Predicted, but this world does not generate structures.";
}

function coordinates(position) {
  return "X " + position.x + (Number.isFinite(position.y) ? " · Y " + position.y : "") + " · Z " + position.z;
}

function plural(count, noun) {
  return count.toLocaleString() + " " + noun + (count === 1 ? "" : "s");
}

function percent(share) {
  return share >= .995 ? "100%" : share < .01 ? "<1%" : Math.round(share * 100) + "%";
}

function age(readAt) {
  const seconds = Math.max(0, Math.round((Date.now() - readAt) / 1000));
  return seconds < 5 ? "just now" : seconds < 120 ? seconds + " s ago" : Math.round(seconds / 60) + " min ago";
}

function element(tag, content = "", className = "") {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (typeof content === "string") node.textContent = content;
  else node.append(content);
  return node;
}

function setText(node, value) {
  if (node.textContent !== value) node.textContent = value;
}

/** Replaces a list's rows only when `signature` changed, so focus and hover survive refreshes. */
function replaceList(list, rows, signature) {
  if (list.dataset.signature === signature) return;
  list.dataset.signature = signature;
  list.replaceChildren(...rows);
}
