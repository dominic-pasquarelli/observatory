/**
 * The 2D overlay drawn over the terrain: markers, mob routes, structure outlines, the overhead
 * flight path and distant overview points, plus hit testing against what was last drawn.
 *
 * The overlay reads the shared view state (`scene`, see camera.js) for the camera, the
 * projection, and `selected`, `hovered` and `selectedStructure`. It draws `scene.drawnMarkers`
 * and records structure outlines in `scene.drawnStructures` for hit testing.
 */
import { screenPoint } from "./camera.js";
import { archiveGrid, missingHeight } from "./protocol.js";

export const mobColor = "#b9a4ff";
const structureColor = "#85c9ff";
const playerColor = "#7fefd0";
const airshipColor = "#f6c581";
const outline = "#10191f";
const markerHitRadius = 13;
const structureHitRadius = 8;

export class Overlay {
  /**
   * @param {CanvasRenderingContext2D} context
   * @param scene shared view state
   * @param {object} options
   * @param {(marker: object) => boolean} options.visible whether a marker's layer is shown
   * @param {{hit(x: number, y: number): string|null}} options.hulls overhead hull sprites, for hit testing
   */
  constructor(context, scene, { visible, hulls }) {
    this.context = context;
    this.scene = scene;
    this.visible = visible;
    this.hulls = hulls;
  }

  project({ x, y, z }) {
    return screenPoint(this.scene, x, z, y);
  }

  stroke(color, width) {
    const { context } = this;
    context.strokeStyle = outline;
    context.lineWidth = width + 2;
    context.stroke();
    context.strokeStyle = color;
    context.lineWidth = width;
    context.stroke();
  }

  /** Draws one point per distant overview square when squares are smaller than two pixels. */
  atlasPoints(archive) {
    const { context, scene } = this;
    if (!archive?.previews?.size || archive.previewSize * 16 * scene.camera.scale >= 2) return false;
    const spacing = archive.previewSize * 16 / archiveGrid;
    const { width, height } = scene.view;
    context.save();
    context.globalAlpha = .86;
    for (const tile of archive.previews.values()) {
      const cell = tile.heights.findIndex(height => height !== missingHeight);
      if (cell < 0) continue;
      const x = tile.x * 16 + (cell % archiveGrid + .5) * spacing;
      const z = tile.z * 16 + (Math.floor(cell / archiveGrid) + .5) * spacing;
      const point = screenPoint(scene, x, z, tile.heights[cell]);
      if (point.x < 0 || point.x >= width || point.y < 0 || point.y >= height) continue;
      const offset = cell * 3;
      context.fillStyle = `rgb(${tile.colors[offset]}, ${tile.colors[offset + 1]}, ${tile.colors[offset + 2]})`;
      context.fillRect(Math.round(point.x) - 1, Math.round(point.y) - 1, 2, 2);
    }
    context.restore();
    return true;
  }

  /** Draws a selected craft's recent flight path in the overhead view. */
  trail(trail) {
    if (trail.length < 2) return;
    const { context } = this;
    context.save();
    context.lineCap = context.lineJoin = "round";
    context.beginPath();
    for (const { position, breakBefore } of trail) {
      const point = this.project(position);
      if (breakBefore) context.moveTo(point.x, point.y);
      else context.lineTo(point.x, point.y);
    }
    this.stroke("rgba(251, 206, 139, .85)", 1.5);
    context.restore();
  }

  mobRoute(id, mob, faded) {
    const { context, scene } = this;
    const focus = id === scene.selected || id === scene.hovered;
    const end = focus ? mob.path.length : Math.min(mob.path.length, mob.pathIndex + 32);
    context.globalAlpha = faded ? .45 : focus ? 1 : .62;
    if (mob.pathIndex < end) {
      const start = this.project(mob);
      context.beginPath();
      context.moveTo(start.x, start.y);
      for (let index = mob.pathIndex; index < end; index++) {
        const point = this.project(mob.path[index]);
        context.lineTo(point.x, point.y);
      }
      this.stroke(mobColor, focus ? 2.5 : 1.5);
      const waypoint = this.project(mob.path[mob.pathIndex]);
      context.beginPath();
      context.arc(waypoint.x, waypoint.y, focus ? 4 : 2.5, 0, Math.PI * 2);
      context.fillStyle = mobColor;
      context.fill();
      context.strokeStyle = outline;
      context.lineWidth = 1;
      context.stroke();
    }
    if (mob.target && (focus || scene.camera.scale >= 2)) {
      const target = this.project(mob.target);
      const size = focus ? 5 : 3;
      context.beginPath();
      context.moveTo(target.x - size, target.y - size);
      context.lineTo(target.x + size, target.y + size);
      context.moveTo(target.x + size, target.y - size);
      context.lineTo(target.x - size, target.y + size);
      this.stroke(mobColor, focus ? 2 : 1.5);
    }
  }

  /** Projects a structure's bounds to screen edges: the footprint, plus the box in 3D. */
  structureEdges({ minX, minY, minZ, maxX, maxY, maxZ }) {
    const { scene } = this;
    const corners = [
      [minX, minZ], [maxX + 1, minZ], [maxX + 1, maxZ + 1], [minX, maxZ + 1]
    ];
    const ring = y => corners.map(([x, z]) => screenPoint(scene, x, z, y));
    const bottom = ring(minY);
    const edges = bottom.map((point, index) => [point, bottom[(index + 1) % 4]]);
    if (scene.mode === "3d") {
      const top = ring(maxY + 1);
      for (const [index, point] of top.entries()) edges.push([point, top[(index + 1) % 4]], [point, bottom[index]]);
    }
    return edges;
  }

  structure(id, edges, faded) {
    const { context, scene } = this;
    const focus = id === scene.selectedStructure || id === scene.hovered;
    context.globalAlpha = faded ? .4 : focus ? 1 : .78;
    if (focus && scene.mode === "2d") {
      context.beginPath();
      context.moveTo(edges[0][0].x, edges[0][0].y);
      for (const [, end] of edges) context.lineTo(end.x, end.y);
      context.fillStyle = "rgba(133, 201, 255, .15)";
      context.fill();
    }
    context.beginPath();
    for (const [start, end] of edges) {
      context.moveTo(start.x, start.y);
      context.lineTo(end.x, end.y);
    }
    this.stroke(structureColor, focus ? 2.5 : 1.5);
  }

  /**
   * Draws a diagnostics sample. Selected and hovered items draw last, on top.
   * @param sample decoded diagnostics, or null
   * @param {{structures: boolean, mobs: boolean, faded: boolean}} layers
   */
  diagnostics(sample, { structures, mobs, faded }) {
    const { context, scene } = this;
    scene.drawnStructures.clear();
    if (!sample) return;
    context.save();
    context.lineJoin = context.lineCap = "round";
    if (structures) {
      for (const [id, structure] of sample.structures) {
        const edges = this.structureEdges(structure.bounds);
        scene.drawnStructures.set(id, edges);
        if (id !== scene.selectedStructure && id !== scene.hovered) this.structure(id, edges, faded);
      }
      for (const id of new Set([scene.selectedStructure, scene.hovered])) {
        const edges = scene.drawnStructures.get(id);
        if (edges) this.structure(id, edges, faded);
      }
    }
    if (mobs) {
      for (const [id, mob] of sample.mobs) {
        if (id !== scene.selected && id !== scene.hovered) this.mobRoute(id, mob, faded);
      }
      for (const id of new Set([scene.selected, scene.hovered])) {
        const mob = sample.mobs.get(id);
        if (mob) this.mobRoute(id, mob, faded);
      }
    }
    context.restore();
  }

  marker(id, marker, models, overheadHulls, faded) {
    const { context, scene } = this;
    if (!this.visible(marker)) return;
    const { x, y } = screenPoint(scene, marker.x, marker.z, marker.y);
    if (x < -10 || x > scene.view.width + 10 || y < -10 || y > scene.view.height + 10) return;
    const player = marker.kind === "player";
    const mob = marker.kind === "mob";
    const color = mob ? mobColor : player ? playerColor : airshipColor;
    const focus = id === scene.selected || id === scene.hovered;
    const showHull = scene.mode === "3d" ? !player && marker.orientation && models.has(marker.id)
      : overheadHulls?.has(marker.id);
    if (showHull && !focus && scene.camera.scale >= 2.5) return;
    context.save();
    context.translate(x, y);
    // A marker whose sample stopped advancing keeps its last position, dimmed like stale routes.
    if (faded) context.globalAlpha = focus ? .7 : .45;
    if (focus) {
      context.beginPath();
      context.arc(0, 0, 11, 0, Math.PI * 2);
      context.strokeStyle = "#0c1519";
      context.lineWidth = 4;
      context.stroke();
      context.strokeStyle = color;
      context.lineWidth = 1.5;
      context.stroke();
    }
    context.fillStyle = color;
    context.strokeStyle = "#102026";
    context.lineWidth = 2;
    context.beginPath();
    if (player || mob) {
      context.arc(0, 0, mob ? 4 : 5, 0, Math.PI * 2);
    } else {
      const heading = Number.isFinite(marker.yaw);
      // Minecraft yaw is zero toward south and ninety degrees toward west.
      const yaw = marker.yaw * Math.PI / 180;
      let angle = heading ? yaw + Math.PI : 0;
      if (heading && scene.mode === "3d") {
        const front = screenPoint(scene, marker.x - Math.sin(yaw), marker.z + Math.cos(yaw), marker.y);
        angle = Math.atan2(front.x - x, y - front.y);
      }
      context.save();
      context.rotate(angle);
      context.moveTo(0, heading ? -8 : -6);
      context.lineTo(6, 0);
      context.lineTo(0, 6);
      context.lineTo(-6, 0);
      context.closePath();
      context.restore();
    }
    context.fill();
    context.stroke();
    if (focus) {
      context.font = "600 12px system-ui";
      const width = Math.min(168, Math.max(24, context.measureText(marker.label).width + 14));
      const left = x + width + 15 <= scene.view.width ? 13 : -width - 13;
      context.beginPath();
      context.roundRect(left, -11, width, 22, 5);
      context.fillStyle = "rgba(14, 24, 29, .96)";
      context.fill();
      context.strokeStyle = "rgba(161, 192, 202, .32)";
      context.lineWidth = 1;
      context.stroke();
      context.fillStyle = "#edf5f5";
      context.textBaseline = "middle";
      context.fillText(marker.label, left + 7, 0, width - 14);
    }
    context.restore();
  }

  /**
   * Draws `scene.drawnMarkers`, with the selected and hovered markers on top.
   * @param {Map} models captured craft models by marker id; a craft with a 3D hull skips its symbol up close
   * @param {Set} [overheadHulls] crafts whose overhead hull sprite was drawn
   * @param {(marker: object) => boolean} [stale] whether a marker's position is no longer live
   */
  markers(models, overheadHulls, stale = () => false) {
    const { scene } = this;
    for (const [id, marker] of scene.drawnMarkers) {
      if (id !== scene.selected && id !== scene.hovered) this.marker(id, marker, models, overheadHulls, stale(marker));
    }
    for (const id of new Set([scene.selected, scene.hovered])) {
      const marker = scene.drawnMarkers.get(id);
      if (marker) this.marker(id, marker, models, overheadHulls, stale(marker));
    }
  }

  /** The id of the drawn marker nearest a viewport point, or of the overhead hull under it. */
  nearestMarker(point, airships) {
    const { scene } = this;
    let hit = null;
    let best = markerHitRadius ** 2;
    for (const [id, marker] of scene.drawnMarkers) {
      if (!this.visible(marker)) continue;
      const at = screenPoint(scene, marker.x, marker.z, marker.y);
      const distance = (point.x - at.x) ** 2 + (point.y - at.y) ** 2;
      if (distance <= best) {
        hit = id;
        best = distance;
      }
    }
    if (hit || scene.mode !== "2d" && !(scene.preferredMode === "explore" && scene.exploreMix < 1)) return hit;
    const hull = this.hulls.hit(point.x, point.y);
    const id = "aeronautics/" + hull;
    return hull && airships && scene.drawnMarkers.has(id) ? id : null;
  }

  /** The id of the drawn structure outline nearest a viewport point. */
  nearestStructure(point) {
    let hit = null;
    let best = structureHitRadius ** 2;
    for (const [id, edges] of this.scene.drawnStructures) {
      for (const [start, end] of edges) {
        const dx = end.x - start.x, dy = end.y - start.y;
        const length = dx ** 2 + dy ** 2;
        if (!length) continue;
        const offset = ((point.x - start.x) * dx + (point.y - start.y) * dy) / length;
        const along = Math.max(0, Math.min(1, offset));
        const distance = (point.x - start.x - along * dx) ** 2 + (point.y - start.y - along * dy) ** 2;
        if (distance < best) {
          hit = id;
          best = distance;
        }
      }
    }
    return hit;
  }
}
