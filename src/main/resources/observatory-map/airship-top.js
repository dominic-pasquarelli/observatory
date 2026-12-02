const SPRITE_SIDE = 320;
const PIXELS_PER_BLOCK = 12;
const SAMPLE_LIMIT = 800_000;
const DETAIL_TRIANGLE_LIMIT = 12_288;
const TILT_STEP = Math.PI / 36;
// Sprites kept per hull, one per rounded pitch and roll. A banking craft cycles through several.
const SPRITE_CACHE = 8;
// A coarse sprite that bakes in a few milliseconds stands in until the full one is baked.
const PREVIEW_SAMPLE_LIMIT = SAMPLE_LIMIT / 16;
const whenIdle = globalThis.requestIdleCallback
    ? callback => globalThis.requestIdleCallback(callback, { timeout: 250 })
    : callback => setTimeout(callback, 50);
const FACE_SHADE = [1.05, .46, .72, .56, .66, .82];
const DETAIL_COLOR = [136, 136, 136];

function orientationOf(orientation, yaw) {
    const length = orientation && Math.hypot(orientation.x, orientation.y, orientation.z, orientation.w);
    if (!length || !Number.isFinite(length)) return { angle: Number.isFinite(yaw) ? yaw * Math.PI / 180 : 0, pitch: 0, roll: 0 };
    const x = orientation.x / length;
    const y = orientation.y / length;
    const z = orientation.z / length;
    const w = orientation.w / length;
    const forwardX = 2 * (x * z + w * y);
    const forwardZ = 1 - 2 * (x * x + y * y);
    const uprightHeading = Math.hypot(forwardX, forwardZ) > .0001;
    const heading = uprightHeading ? Math.atan2(forwardX, forwardZ)
        : Math.atan2(2 * (w * y - x * z), 1 - 2 * (y * y + z * z));
    const pitch = Math.asin(Math.max(-1, Math.min(1, 2 * (w * x - y * z))));
    const roll = uprightHeading ? Math.atan2(2 * (x * y + w * z), 1 - 2 * (x * x + z * z)) : 0;
    return { angle: -heading, pitch: Math.round(pitch / TILT_STEP), roll: Math.round(roll / TILT_STEP) };
}

function texture(table, layer) {
    return layer >= 0 ? table?.textures?.[layer] : undefined;
}

function sameMaterials(ship, before, after) {
    if (before === after) return true;
    for (const key of ship.palette ?? []) {
        const oldFaces = before?.materials?.get(key);
        const newFaces = after?.materials?.get(key);
        for (let side = 0; side < 6; side++) {
            if (texture(before, oldFaces?.[side]) !== texture(after, newFaces?.[side])) return false;
        }
    }
    for (const material of new Set((ship.details ?? []).map(detail => detail[3]))) {
        const key = ship.palette?.[material];
        const model = before?.models?.get(key);
        if (model !== after?.models?.get(key)) return false;
        for (let offset = 15; offset < (model?.length ?? 0); offset += 17) {
            if (texture(before, model[offset]) !== texture(after, model[offset])) return false;
        }
    }
    return true;
}

function boundingRadius(ship) {
    let max = 0;
    for (const [x, y, z, , u, v] of ship.faces ?? []) {
        max = Math.max(max, Math.abs(x) + u, Math.abs(y) + v, Math.abs(z) + Math.max(u, v));
    }
    for (const [x, y, z] of ship.blocks ?? []) max = Math.max(max, Math.abs(x) + 1, Math.abs(y) + 1, Math.abs(z) + 1);
    for (const [x, y, z] of ship.details ?? []) max = Math.max(max, Math.abs(x) + 8, Math.abs(y) + 8, Math.abs(z) + 8);
    return Math.sqrt(3) * max;
}

function corners(x, y, z, side, u, v) {
    switch (side) {
        case 0: return [[x, y + 1, z], [x, y + 1, z + v], [x + u, y + 1, z + v], [x + u, y + 1, z]];
        case 1: return [[x, y, z], [x + u, y, z], [x + u, y, z + v], [x, y, z + v]];
        case 2: return [[x, y, z], [x, y, z + u], [x, y + v, z + u], [x, y + v, z]];
        case 3: return [[x + 1, y, z + u], [x + 1, y, z], [x + 1, y + v, z], [x + 1, y + v, z + u]];
        case 4: return [[x + u, y, z], [x, y, z], [x, y + v, z], [x + u, y + v, z]];
        default: return [[x, y, z + 1], [x + u, y, z + 1], [x + u, y + v, z + 1], [x, y + v, z + 1]];
    }
}

function detailGroups(ship, materials) {
    const groups = new Map();
    for (const detail of ship.details ?? []) {
        const material = detail[3];
        const model = materials?.models?.get(ship.palette?.[material]);
        if (!model) continue;
        if (!groups.has(material)) groups.set(material, { model, offsets: [] });
        groups.get(material).offsets.push(detail);
    }
    let remaining = DETAIL_TRIANGLE_LIMIT;
    for (const [material, group] of groups) {
        const count = group.model.length / 17 * group.offsets.length;
        if (count > remaining) groups.delete(material);
        else remaining -= count;
    }
    return groups;
}

function projectHull(ship, materials, pitch, roll) {
    const flat = pitch === 0 && roll === 0;
    const cp = Math.cos(pitch * TILT_STEP), sp = Math.sin(pitch * TILT_STEP);
    const cr = Math.cos(roll * TILT_STEP), sr = Math.sin(roll * TILT_STEP);
    const triangles = [];
    const bounds = { left: Infinity, top: Infinity, right: -Infinity, bottom: -Infinity, area: 0, edges: 0 };
    function vertex(x, y, z, u, v) {
        if (flat) return [x, y, z, u, v];
        const height = x * sr + y * cr;
        return [x * cr - y * sr, height * cp - z * sp, height * sp + z * cp, u, v];
    }
    function triangle(a, b, c, image, rgb, shade, backfaces = false) {
        const area = (b[0] - a[0]) * (c[2] - a[2]) - (b[2] - a[2]) * (c[0] - a[0]);
        if (Math.abs(area) < .00001 || (area > 0 && !backfaces)) return;
        const left = Math.min(a[0], b[0], c[0]), right = Math.max(a[0], b[0], c[0]);
        const top = Math.min(a[2], b[2], c[2]), bottom = Math.max(a[2], b[2], c[2]);
        bounds.left = Math.min(bounds.left, left);
        bounds.right = Math.max(bounds.right, right);
        bounds.top = Math.min(bounds.top, top);
        bounds.bottom = Math.max(bounds.bottom, bottom);
        bounds.area += (right - left) * (bottom - top);
        bounds.edges += right - left + bottom - top;
        triangles.push({ a, b, c, area, image, rgb, shade, left, right, top, bottom });
    }
    function face(x, y, z, side, u, v, rgb, material = -1) {
        if (flat && side !== 0) return;
        const key = ship.palette?.[material];
        const image = texture(materials, materials?.materials?.get(key)?.[side]);
        const shade = FACE_SHADE[side];
        const [a, b, c, d] = corners(x, y, z, side, u, v).map(([px, py, pz]) => vertex(px, py, pz,
            side === 2 || side === 3 ? pz - z : px - x, side < 2 ? pz - z : y + v - py));
        triangle(a, b, c, image, rgb, shade);
        triangle(a, c, d, image, rgb, shade);
    }
    const groups = detailGroups(ship, materials);
    if (ship.faces?.length) {
        for (const [x, y, z, side, u, v, red, green, blue, material] of ship.faces) {
            if (!groups.has(material)) face(x, y, z, side, u, v, [red, green, blue], material);
        }
    } else {
        for (const [x, y, z, red, green, blue] of ship.blocks ?? []) {
            for (let side = 0; side < (flat ? 1 : 6); side++) face(x, y, z, side, 1, 1, [red, green, blue]);
        }
    }
    for (const { model, offsets } of groups.values()) {
        for (const [x, y, z] of offsets) {
            for (let start = 0; start < model.length; start += 17) {
                const at = index => vertex(x + model[index], y + model[index + 1], z + model[index + 2],
                    model[index + 3], model[index + 4]);
                triangle(at(start), at(start + 5), at(start + 10), texture(materials, model[start + 15]),
                    DETAIL_COLOR, model[start + 16], true);
            }
        }
    }
    return { triangles, bounds };
}

function bakeHull(ship, materials, pitch, roll, sampleLimit = SAMPLE_LIMIT) {
    const { triangles, bounds } = projectHull(ship, materials, pitch, roll);
    if (!triangles.length) return null;
    const span = Math.max(bounds.right - bounds.left, bounds.bottom - bounds.top);
    const resolution = Math.min(PIXELS_PER_BLOCK, (SPRITE_SIDE - 2) / span,
        Math.sqrt(sampleLimit / (2 * bounds.area)), sampleLimit / (4 * bounds.edges));
    const width = Math.ceil((bounds.right - bounds.left) * resolution) + 2;
    const height = Math.ceil((bounds.bottom - bounds.top) * resolution) + 2;
    const left = bounds.left - .5 / resolution, top = bounds.top - .5 / resolution;
    const canvas = document.createElement("canvas");
    canvas.width = width;
    canvas.height = height;
    const context = canvas.getContext("2d");
    const pixels = context.createImageData(width, height);
    const depth = new Float32Array(width * height).fill(-Infinity);
    const occupied = new Uint8Array(width * height);
    let samples = 0, painted = false;
    for (const face of triangles) {
        const startColumn = Math.max(0, Math.floor((face.left - left) * resolution));
        const endColumn = Math.min(width, Math.ceil((face.right - left) * resolution));
        const startRow = Math.max(0, Math.floor((face.top - top) * resolution));
        const endRow = Math.min(height, Math.ceil((face.bottom - top) * resolution));
        samples += (endColumn - startColumn) * (endRow - startRow);
        if (samples > sampleLimit) return null;
        const { a, b, c, image, rgb, shade } = face;
        const ax = a[0], az = a[2], bx = b[0] - ax, bz = b[2] - az, cx = c[0] - ax, cz = c[2] - az;
        const inverse = 1 / face.area;
        const red = rgb[0] * shade, green = rgb[1] * shade, blue = rgb[2] * shade;
        for (let row = startRow; row < endRow; row++) {
            const z = top + (row + .5) / resolution - az;
            for (let column = startColumn; column < endColumn; column++) {
                const x = left + (column + .5) / resolution - ax;
                const w1 = (x * cz - z * cx) * inverse, w2 = (bx * z - bz * x) * inverse, w0 = 1 - w1 - w2;
                if (w0 < -.000001 || w1 < -.000001 || w2 < -.000001) continue;
                const index = row * width + column;
                const y = a[1] * w0 + b[1] * w1 + c[1] * w2;
                if (y <= depth[index]) continue;
                const pixel = index * 4;
                if (image) {
                    const u = a[3] * w0 + b[3] * w1 + c[3] * w2;
                    const v = a[4] * w0 + b[4] * w1 + c[4] * w2;
                    const source = (Math.floor((v - Math.floor(v)) * 16) * 16 + Math.floor((u - Math.floor(u)) * 16)) * 4;
                    if (image[source + 3] < 128) continue;
                    pixels.data[pixel] = image[source] * shade;
                    pixels.data[pixel + 1] = image[source + 1] * shade;
                    pixels.data[pixel + 2] = image[source + 2] * shade;
                } else {
                    pixels.data[pixel] = red;
                    pixels.data[pixel + 1] = green;
                    pixels.data[pixel + 2] = blue;
                }
                pixels.data[pixel + 3] = 255;
                depth[index] = y;
                occupied[index] = 1;
                painted = true;
            }
        }
    }
    if (!painted) return null;
    context.putImageData(pixels, 0, 0);
    return { canvas, left, top, width: width / resolution, height: height / resolution, resolution, occupied };
}

/** The cached sprite with the closest pitch and roll, or undefined when none is cached. */
function nearestSprite(sprites, pitch, roll) {
    let nearest, best = Infinity;
    for (const entry of sprites.values()) {
        const distance = Math.abs(entry.pitch - pitch) + Math.abs(entry.roll - roll);
        if (entry.sprite && distance < best) {
            nearest = entry.sprite;
            best = distance;
        }
    }
    return nearest;
}

function remember(hull, mode, entry) {
    hull.sprites.delete(mode);
    if (hull.sprites.size >= SPRITE_CACHE) hull.sprites.delete(hull.sprites.keys().next().value);
    hull.sprites.set(mode, entry);
    return entry;
}

/** Draws bounded overhead sprites from cached hull geometry instead of meshing 3D terrain. */
export class TopAirshipRenderer {
    constructor() {
        this.hulls = new WeakMap();
        this.visible = [];
    }

    /**
     * Draws visible hulls and returns the ids drawn. A pose that is not cached yet draws the nearest
     * cached pose, or a quick coarse bake when there is none, while the full sprite bakes when the
     * page is idle; `refine` then asks for a frame to show it.
     */
    draw(context, ships, materials, camera, view, refine = null) {
        const drawn = new Set();
        this.visible.length = 0;
        if (!view.width || !view.height || !(camera.scale > 0)) return drawn;
        const visible = ships.filter(ship => ship.position && (ship.faces?.length || ship.blocks?.length || ship.details?.length));
        visible.sort((a, b) => a.position.y - b.position.y);
        for (const ship of visible) {
            const key = ship.faces?.length ? ship.faces : ship.blocks?.length ? ship.blocks : ship.details;
            let hull = this.hulls.get(key);
            if (!hull || hull.details !== ship.details || hull.palette !== ship.palette || hull.blocks !== ship.blocks) {
                hull = { radius: boundingRadius(ship), details: ship.details, palette: ship.palette, blocks: ship.blocks,
                    materials, sprites: new Map() };
                this.hulls.set(key, hull);
            }
            const x = (ship.position.x - camera.x) * camera.scale + view.width / 2;
            const y = (ship.position.z - camera.z) * camera.scale + view.height / 2;
            const radius = hull.radius * camera.scale;
            if (radius < 3 || x + radius < 0 || y + radius < 0 || x - radius > view.width || y - radius > view.height) continue;
            if (!sameMaterials(ship, hull.materials, materials)) hull.sprites.clear();
            hull.materials = materials;
            const { angle, pitch, roll } = orientationOf(ship.orientation, ship.position.yaw);
            const mode = pitch + "/" + roll;
            let entry = hull.sprites.get(mode);
            let sprite = entry?.sprite;
            // Keep recently used poses; the oldest pose is evicted first.
            if (entry) remember(hull, mode, entry);
            else {
                sprite = nearestSprite(hull.sprites, pitch, roll);
                if (!sprite) {
                    entry = remember(hull, mode, { pitch, roll, full: false,
                        sprite: bakeHull(ship, materials, pitch, roll, PREVIEW_SAMPLE_LIMIT) });
                    sprite = entry.sprite;
                }
            }
            if (!entry?.full) this.bakeLater({ hull, ship, materials, pitch, roll, mode }, refine);
            if (!sprite || Math.max(sprite.width, sprite.height) * camera.scale < 6) continue;
            context.save();
            context.translate(x, y);
            context.rotate(angle);
            context.scale(camera.scale, camera.scale);
            context.drawImage(sprite.canvas, sprite.left, sprite.top, sprite.width, sprite.height);
            context.restore();
            this.visible.push({ id: ship.id, x, y, angle, scale: camera.scale, sprite });
            drawn.add(ship.id);
        }
        return drawn;
    }

    /** Bakes the full sprite for the most recently requested pose when the page is idle. */
    bakeLater(job, refine) {
        const waiting = this.job;
        this.job = job;
        if (waiting) return;
        whenIdle(() => {
            const { hull, ship, materials, pitch, roll, mode } = this.job;
            this.job = null;
            if (hull.materials !== materials || hull.sprites.get(mode)?.full) return;
            remember(hull, mode, { pitch, roll, full: true, sprite: bakeHull(ship, materials, pitch, roll) });
            refine?.();
        });
    }

    /** Finds the uppermost visible hull pixel at a viewport point. */
    hit(x, y) {
        for (let index = this.visible.length - 1; index >= 0; index--) {
            const { id, x: centerX, y: centerY, angle, scale, sprite } = this.visible[index];
            const dx = (x - centerX) / scale, dy = (y - centerY) / scale;
            const cos = Math.cos(angle), sin = Math.sin(angle);
            const column = Math.floor((dx * cos + dy * sin - sprite.left) * sprite.resolution);
            const row = Math.floor((-dx * sin + dy * cos - sprite.top) * sprite.resolution);
            const width = sprite.canvas.width;
            if (column >= 0 && column < width && row >= 0 && row < sprite.canvas.height
                && sprite.occupied[row * width + column]) return id;
        }
        return null;
    }
}
