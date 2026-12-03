import { Arrivals, seamOpacity } from "./terrain-detail.js";

const TILE_SIZE = 16;
const VOID_HEIGHT = -32768;
// Blocks by which the overview is drawn farther from the camera, so detail blending over it wins.
const ARCHIVE_DEPTH_BIAS = 16;
const ARCHIVE_GRID = 4;
const ARCHIVE_REGION_CHUNKS = 8;
const ARCHIVE_MARGIN = 32;
const MAX_ARCHIVE_TILES = 32768;
const MAX_ARCHIVE_CELLS = 16384;
const MAX_ARCHIVE_BATCHES = 512;
const MAX_ARCHIVE_BYTES = 56 * 1024 * 1024;
const SURFACE_REGION_CHUNKS = 4;
const MAX_SURFACE_BATCHES = 160;
const MAX_SURFACE_BYTES = 48 * 1024 * 1024;
const MAX_TERRAIN_MESHES = 768;
const MAX_TERRAIN_BYTES = 96 * 1024 * 1024;
// Deferred terrain meshing may take this much of a frame while the camera moves, and more of a
// frame that repeats the last camera, where a longer frame shows no motion to stutter.
const TERRAIN_BUILD_MILLIS = 6;
const SETTLED_BUILD_MILLIS = 10;
const ARCHIVE_BUILD_MILLIS = 4;
const RELIEF_CULL_PADDING = 32;
const NO_LIVE_TILES = new Map();
const ARCHIVE_SHADE = .88;
const MAX_SHAPE_BLOCKS = 1024;
const MAX_SHAPE_FACES = 8192;
const MAX_TERRAIN_FACES = 4096;
const MAX_CRAFT_DETAIL_TRIANGLES = 40000;
const MAX_INSTANCED_TRIANGLES = 49152;
const MODEL_VERTEX_SIZE = 5;
const MODEL_TRIANGLE_SIZE = 17;
const MODEL_MARGIN = 8;
const MAX_TEXTURE_LAYERS = 2048;
const TEXTURE_LEVELS = 5;
const IDENTITY = [0, 0, 0, 1];
const TILE_NEIGHBORS = [[-1, 0], [1, 0], [0, -1], [0, 1]];
const FACE_NEIGHBORS = [[0, 1, 0], [0, -1, 0], [-1, 0, 0], [1, 0, 0], [0, 0, -1], [0, 0, 1]];
const FACE_SHADE = [1.05, .46, .72, .56, .66, .82];
const QUAD_INDICES = [0, 1, 2, 0, 2, 3];
const TRAIL_COLOR = [.49, .95, .81];
const SHADOW_COLOR = [.025, .052, .061];
const NO_MATERIALS = new Int16Array();
const NO_MODELS = [];
const NEUTRAL_MODEL_COLOR = [136, 136, 136];
const TEXTURED_MODEL_COLOR = [1, 1, 1];
const WATER_KEY = "minecraft:water[level=0]";
const WATER_COLOR = [63 / 255, 118 / 255, 228 / 255];
const WATER_OPACITY = .62;
const VERTEX_SIZE = 11;
const STRIDE = VERTEX_SIZE * Float32Array.BYTES_PER_ELEMENT;

const VERTEX_SHADER = `#version 300 es
layout(location = 0) in vec3 a_position;
layout(location = 1) in vec4 a_color;
layout(location = 2) in vec4 a_material;
layout(location = 3) in vec3 a_instanceOffset;
uniform vec3 u_right;
uniform vec3 u_up;
uniform vec3 u_depth;
uniform vec3 u_translation;
uniform vec4 u_orientation;
out vec4 v_color;
out highp vec2 v_uv;
out float v_shade;
flat out highp int v_layer;
void main() {
    vec3 local = a_position + a_instanceOffset;
    vec3 crossTerm = 2.0 * cross(u_orientation.xyz, local);
    vec3 position = local + u_orientation.w * crossTerm
        + cross(u_orientation.xyz, crossTerm) + u_translation;
    gl_Position = vec4(dot(position, u_right), dot(position, u_up), dot(position, u_depth), 1.0);
    v_color = a_color;
    v_uv = a_material.xy;
    v_layer = int(a_material.z);
    v_shade = a_material.w;
}`;

const FRAGMENT_SHADER = `#version 300 es
precision mediump float;
uniform highp sampler2DArray u_textures;
uniform bool u_useTextures;
uniform float u_alpha;
in vec4 v_color;
in highp vec2 v_uv;
in float v_shade;
flat in highp int v_layer;
out vec4 outColor;
void main() {
    if (!u_useTextures || v_layer < 0) {
        outColor = vec4(v_color.rgb, v_color.a * u_alpha);
    } else {
        vec4 material = texture(u_textures, vec3(v_uv, float(v_layer)));
        if (material.a < 0.5) discard;
        outColor = vec4(material.rgb * v_shade, v_color.a * u_alpha);
    }
}`;

function axes(camera) {
    const east = Math.cos(camera.azimuth);
    const south = Math.sin(camera.azimuth);
    const rise = Math.sin(camera.tilt);
    const run = Math.cos(camera.tilt);
    return {
        right: [east, 0, south],
        down: [-south * rise, -run, east * rise],
        near: [-south * run, rise, east * run]
    };
}

function dot(axis, x, y, z) {
    return axis[0] * x + axis[1] * y + axis[2] * z;
}

function project(orientation, x, y, z, camera, view) {
    const dx = x - camera.x;
    const dy = y - camera.y;
    const dz = z - camera.z;
    return {
        x: view.width / 2 + camera.scale * dot(orientation.right, dx, dy, dz),
        y: view.height / 2 + camera.scale * dot(orientation.down, dx, dy, dz)
    };
}

/** Converts a parent-world point to CSS canvas pixels. */
export function project3D(x, y, z, camera, view) {
    return project(axes(camera), x, y, z, camera, view);
}

/** Intersects a CSS canvas point with a horizontal plane. */
export function unproject3D(sx, sy, y, camera, view) {
    const sine = Math.sin(camera.tilt);
    if (Math.abs(sine) < 1e-6 || camera.scale <= 0) return null;
    const right = (sx - view.width / 2) / camera.scale;
    const south = ((sy - view.height / 2) / camera.scale + (y - camera.y) * Math.cos(camera.tilt)) / sine;
    const cos = Math.cos(camera.azimuth);
    const sin = Math.sin(camera.azimuth);
    return { x: camera.x + right * cos - south * sin, y, z: camera.z + right * sin + south * cos };
}

function shader(gl, type, source) {
    const compiled = gl.createShader(type);
    gl.shaderSource(compiled, source);
    gl.compileShader(compiled);
    if (gl.getShaderParameter(compiled, gl.COMPILE_STATUS)) return compiled;
    const message = gl.getShaderInfoLog(compiled);
    gl.deleteShader(compiled);
    throw new Error("Could not compile map relief shader: " + message);
}

function reliefProgram(gl) {
    const vertex = shader(gl, gl.VERTEX_SHADER, VERTEX_SHADER);
    const fragment = shader(gl, gl.FRAGMENT_SHADER, FRAGMENT_SHADER);
    const program = gl.createProgram();
    gl.attachShader(program, vertex);
    gl.attachShader(program, fragment);
    gl.linkProgram(program);
    gl.deleteShader(vertex);
    gl.deleteShader(fragment);
    if (gl.getProgramParameter(program, gl.LINK_STATUS)) return program;
    const message = gl.getProgramInfoLog(program);
    gl.deleteProgram(program);
    throw new Error("Could not initialize map relief: " + message);
}

function clamp(value, minimum, maximum) {
    return Math.min(maximum, Math.max(minimum, value));
}

function color(red, green, blue, shade = 1) {
    return [clamp(red * shade / 255, 0, 1), clamp(green * shade / 255, 0, 1), clamp(blue * shade / 255, 0, 1)];
}

/**
 * A growable Float32Array of interleaved vertices. Meshing writes straight into it, and the GPU
 * upload takes a view of it, so building a mesh allocates no per-vertex arrays or objects.
 * `length` counts floats, like the plain arrays it replaces.
 */
class VertexWriter {
    constructor(capacity = 256 * VERTEX_SIZE) {
        this.data = new Float32Array(capacity);
        this.size = 0;
    }

    get length() {
        return this.size;
    }

    /** Truncation only: discards vertices written after `length`. */
    set length(length) {
        this.size = Math.max(0, Math.min(this.size, length));
    }

    reserve(count) {
        if (this.size + count <= this.data.length) return;
        let capacity = this.data.length * 2;
        while (capacity < this.size + count) capacity *= 2;
        const data = new Float32Array(capacity);
        data.set(this.data.subarray(0, this.size));
        this.data = data;
    }

    vertex(x, y, z, r, g, b, a, u, v, layer, shade) {
        if (this.size + VERTEX_SIZE > this.data.length) this.reserve(VERTEX_SIZE);
        const data = this.data;
        let i = this.size;
        data[i++] = x; data[i++] = y; data[i++] = z;
        data[i++] = r; data[i++] = g; data[i++] = b; data[i++] = a;
        data[i++] = u; data[i++] = v; data[i++] = layer; data[i++] = shade;
        this.size = i;
    }

    /** The written floats, as a view for upload. */
    array() {
        return this.data.subarray(0, this.size);
    }
}

function vertexArray(vertices) {
    return vertices instanceof VertexWriter ? vertices.array() : new Float32Array(vertices);
}

function quad(vertices, corners, light, alpha = 1, dark = light) {
    for (let k = 0; k < QUAD_INDICES.length; k++) {
        const index = QUAD_INDICES[k];
        const corner = corners[index];
        const tint = index < 2 ? dark : light;
        vertices.vertex(corner[0], corner[1], corner[2], tint[0], tint[1], tint[2], alpha, 0, 0, -1, 1);
    }
}

// For each side, the four corners as indices into [x0, y0, z0, x1, y1, z1].
const FACE_CORNERS = Int8Array.from([
    0, 4, 2, 0, 4, 5, 3, 4, 5, 3, 4, 2,
    0, 1, 2, 3, 1, 2, 3, 1, 5, 0, 1, 5,
    0, 1, 2, 0, 1, 5, 0, 4, 5, 0, 4, 2,
    3, 1, 5, 3, 1, 2, 3, 4, 2, 3, 4, 5,
    3, 1, 2, 0, 1, 2, 0, 4, 2, 3, 4, 2,
    0, 1, 5, 3, 1, 5, 3, 4, 5, 0, 4, 5
]);
const faceBounds = new Float64Array(6);

function face(vertices, x0, y0, z0, x1, y1, z1, side, light, dark = light, layer = -1, shade = 1,
    shadeBottom = shade, alpha = 1) {
    faceBounds[0] = x0; faceBounds[1] = y0; faceBounds[2] = z0;
    faceBounds[3] = x1; faceBounds[4] = y1; faceBounds[5] = z1;
    const base = side * 12;
    const across = side === 2 || side === 3;
    for (let k = 0; k < QUAD_INDICES.length; k++) {
        const index = QUAD_INDICES[k];
        const corner = base + index * 3;
        const x = faceBounds[FACE_CORNERS[corner]];
        const y = faceBounds[FACE_CORNERS[corner + 1]];
        const z = faceBounds[FACE_CORNERS[corner + 2]];
        const tint = index < 2 ? dark : light;
        if (layer < 0) {
            vertices.vertex(x, y, z, tint[0], tint[1], tint[2], alpha, 0, 0, -1, 1);
        } else {
            // Texture coordinates stay in block units from the face's starting corner.
            vertices.vertex(x, y, z, tint[0], tint[1], tint[2], alpha, across ? z - z0 : x - x0,
                side < 2 ? z - z0 : y1 - y, layer, index < 2 ? shadeBottom : shade);
        }
    }
}

function tileId(x, z) {
    return x + "/" + z;
}

function tileHeight(tile, x, z) {
    return tile?.heights[z * TILE_SIZE + x] ?? VOID_HEIGHT;
}

// Equal-height tops with identical appearance can share a quad. Texture UVs
// remain in block units, so the GPU repeats the original sprite across it.
function mergeTops(size, occupied, same, emit) {
    const covered = new Uint8Array(size * size);
    for (let z = 0, i = 0; z < size; z++) for (let x = 0; x < size; x++, i++) {
        if (covered[i] || !occupied(i)) continue;
        let right = x + 1, back = z + 1;
        while (right < size && !covered[z * size + right] && same(i, z * size + right)) right++;
        nextRow: while (back < size) {
            for (let column = x; column < right; column++) {
                const next = back * size + column;
                if (covered[next] || !same(i, next)) break nextRow;
            }
            back++;
        }
        for (let row = z; row < back; row++) covered.fill(1, row * size + x, row * size + right);
        emit(i, x, z, right, back);
    }
}

function sameColor(colors, a, b) {
    return colors[a * 3] === colors[b * 3] && colors[a * 3 + 1] === colors[b * 3 + 1]
        && colors[a * 3 + 2] === colors[b * 3 + 2];
}

function indexArchive(source, span, previous) {
    const tiles = new Map();
    const regions = new Map();
    for (const tile of (source instanceof Map ? source.values() : source ?? [])) {
        if (tile.heights?.length !== ARCHIVE_GRID ** 2 || tile.colors?.length !== ARCHIVE_GRID ** 2 * 3
            || !Number.isInteger(tile.x) || !Number.isInteger(tile.z)) continue;
        const id = tileId(tile.x, tile.z);
        if (tiles.has(id)) continue;
        const x = Math.floor(tile.x / (ARCHIVE_REGION_CHUNKS * span));
        const z = Math.floor(tile.z / (ARCHIVE_REGION_CHUNKS * span));
        const regionId = tileId(x, z);
        let entry = previous?.tiles.get(id);
        if (entry?.tile !== tile) {
            let minimum = Infinity, maximum = -Infinity;
            for (const height of tile.heights) {
                if (height === VOID_HEIGHT) continue;
                minimum = Math.min(minimum, height);
                maximum = Math.max(maximum, height);
            }
            if (!Number.isFinite(minimum)) continue;
            entry = { tile, id, regionId, minimum, maximum, samples: new Map([[ARCHIVE_GRID, tile]]) };
        }
        tiles.set(id, entry);
        let region = regions.get(regionId);
        if (!region) {
            region = { x, z, id: regionId, minimum: entry.minimum, maximum: entry.maximum, tiles: [] };
            regions.set(regionId, region);
        }
        region.minimum = Math.min(region.minimum, entry.minimum);
        region.maximum = Math.max(region.maximum, entry.maximum);
        region.tiles.push(entry);
        if (tiles.size >= MAX_ARCHIVE_TILES) break;
    }
    for (const [id, region] of regions) {
        const saved = previous?.regions.get(id);
        if (saved && region.tiles.length === saved.tiles.length
            && region.tiles.every((entry, i) => entry === saved.tiles[i])) regions.set(id, saved);
    }
    return { tiles, regions };
}

function sameSet(a, b) {
    if (a === b) return true;
    if (!a || !b || a.size !== b.size) return false;
    for (const entry of a) if (!b.has(entry)) return false;
    return true;
}

function archiveSamples(entry, grid) {
    const cached = entry.samples.get(grid);
    if (cached) return cached;
    const { tile } = entry;
    const stride = ARCHIVE_GRID / grid;
    const heights = new Int16Array(grid * grid).fill(VOID_HEIGHT);
    const colors = new Uint8Array(grid * grid * 3);
    for (let z = 0; z < grid; z++) for (let x = 0; x < grid; x++) {
        let total = 0, red = 0, green = 0, blue = 0, count = 0;
        for (let dz = 0; dz < stride; dz++) for (let dx = 0; dx < stride; dx++) {
            const index = (z * stride + dz) * ARCHIVE_GRID + x * stride + dx;
            if (tile.heights[index] === VOID_HEIGHT) continue;
            total += tile.heights[index];
            red += tile.colors[index * 3];
            green += tile.colors[index * 3 + 1];
            blue += tile.colors[index * 3 + 2];
            count++;
        }
        if (!count) continue;
        const index = z * grid + x;
        heights[index] = Math.round(total / count);
        colors[index * 3] = Math.round(red / count);
        colors[index * 3 + 1] = Math.round(green / count);
        colors[index * 3 + 2] = Math.round(blue / count);
    }
    const sampled = { heights, colors };
    entry.samples.set(grid, sampled);
    return sampled;
}

function archiveGrid(count, scale, span, previous = null) {
    let grid = previous ?? ARCHIVE_GRID;
    const pixels = scale * TILE_SIZE * span;
    // A small hysteresis band avoids rebuilding regions when the wheel or view edge straddles a tier.
    while (grid > 1 && (count * grid * grid > MAX_ARCHIVE_CELLS || pixels < grid * (previous ? .84 : 1))) grid /= 2;
    while (previous && grid < ARCHIVE_GRID && count * (grid * 2) ** 2 <= MAX_ARCHIVE_CELLS * .92
        && pixels >= grid * 2 * 1.16) grid *= 2;
    return grid;
}

function archiveVertices(regions, index, live, grid, originX, originZ, span) {
    const vertices = new VertexWriter();
    const size = TILE_SIZE * span / grid;
    for (const region of regions) for (const entry of region.tiles) {
        if (live.has(entry.id)) continue;
        const { heights, colors } = archiveSamples(entry, grid);
        const { x, z } = entry.tile;
        const neighbors = TILE_NEIGHBORS.map(([dx, dz]) => {
            const id = tileId(x + dx * span, z + dz * span);
            const adjacent = index.tiles.get(id);
            return adjacent && !live.has(id) ? archiveSamples(adjacent, grid).heights : null;
        });
        const x0 = x * TILE_SIZE - originX;
        const z0 = z * TILE_SIZE - originZ;
        mergeTops(grid, i => heights[i] !== VOID_HEIGHT,
            (a, b) => heights[a] === heights[b] && sameColor(colors, a, b),
            (i, left, back, right, front) => face(vertices, x0 + left * size, heights[i], z0 + back * size,
                x0 + right * size, heights[i], z0 + front * size, 0,
                color(colors[i * 3], colors[i * 3 + 1], colors[i * 3 + 2], ARCHIVE_SHADE)));
        for (let cell = 0; cell < heights.length; cell++) {
            const top = heights[cell];
            if (top === VOID_HEIGHT) continue;
            const ix = cell % grid;
            const iz = Math.floor(cell / grid);
            const left = x0 + ix * size;
            const back = z0 + iz * size;
            const red = colors[cell * 3], green = colors[cell * 3 + 1], blue = colors[cell * 3 + 2];
            for (let side = 0; side < TILE_NEIGHBORS.length; side++) {
                const [dx, dz] = TILE_NEIGHBORS[side];
                const nx = ix + dx, nz = iz + dz;
                const inside = nx >= 0 && nx < grid && nz >= 0 && nz < grid;
                const adjacent = (inside ? heights : neighbors[side])?.[((nz + grid) % grid) * grid + (nx + grid) % grid];
                // Keep the boundary shallow where terrain was not sampled or live detail takes over.
                const bottom = adjacent == null || adjacent === VOID_HEIGHT ? top - Math.min(size, ARCHIVE_GRID) : adjacent;
                if (bottom >= top) continue;
                face(vertices, left, bottom, back, left + size, top, back + size, side + 2,
                    color(red, green, blue, FACE_SHADE[side + 2] * ARCHIVE_SHADE));
            }
        }
    }
    return vertices;
}

function materialLayer(layers, paletteIndex, side) {
    return layers[paletteIndex * FACE_NEIGHBORS.length + side] ?? -1;
}

function surfaceSample(tile, step) {
    const cells = TILE_SIZE / step;
    const heights = new Int16Array(cells ** 2);
    const colors = new Uint8Array(heights.length * 3);
    const materialIndices = new Uint16Array(heights.length);
    for (let index = 0; index < heights.length; index++) {
        const left = (index % cells) * step;
        const back = Math.floor(index / cells) * step;
        let selected = back * TILE_SIZE + left;
        for (let z = back; z < back + step; z++) {
            for (let x = left; x < left + step; x++) {
                const source = z * TILE_SIZE + x;
                if (tile.heights[source] > tile.heights[selected]) selected = source;
            }
        }
        heights[index] = tile.heights[selected];
        colors.set(tile.colors.subarray(selected * 3, selected * 3 + 3), index * 3);
        materialIndices[index] = tile.materialIndices?.[selected] ?? 0;
    }
    return { heights, colors, materialIndices };
}

function surfaceVertices(tile, neighbors, layers, step = 1, vertices = new VertexWriter(), offsetX = 0, offsetZ = 0) {
    const cells = TILE_SIZE / step;
    const { heights, colors, materialIndices } = tile;
    mergeTops(cells, i => heights[i] !== VOID_HEIGHT,
        (a, b) => heights[a] === heights[b] && materialIndices?.[a] === materialIndices?.[b] && sameColor(colors, a, b),
        (i, left, back, right, front) => face(vertices, offsetX + left * step, heights[i], offsetZ + back * step,
            offsetX + right * step, heights[i], offsetZ + front * step, 0,
            color(colors[i * 3], colors[i * 3 + 1], colors[i * 3 + 2]),
            undefined, materialLayer(layers, materialIndices?.[i] ?? 0, 0)));
    for (let index = 0; index < tile.heights.length; index++) {
        const top = tile.heights[index];
        if (top === VOID_HEIGHT) continue;
        const ix = index % cells;
        const iz = Math.floor(index / cells);
        const x = offsetX + ix * step;
        const z = offsetZ + iz * step;
        const red = tile.colors[index * 3];
        const green = tile.colors[index * 3 + 1];
        const blue = tile.colors[index * 3 + 2];
        const material = tile.materialIndices?.[index] ?? 0;
        for (let side = 0; side < TILE_NEIGHBORS.length; side++) {
            const [dx, dz] = TILE_NEIGHBORS[side];
            const nx = ix + dx;
            const nz = iz + dz;
            const inside = nx >= 0 && nx < cells && nz >= 0 && nz < cells;
            const adjacent = (inside ? tile : neighbors[side])?.heights[((nz + cells) % cells) * cells + (nx + cells) % cells]
                ?? VOID_HEIGHT;
            if (adjacent >= top) continue;
            const faceSide = side + 2;
            const shade = FACE_SHADE[faceSide];
            const layer = materialLayer(layers, material, faceSide);
            // Older tiles only identify one block per column.
            face(vertices, x, top - 1, z, x + step, top, z + step, faceSide,
                color(red, green, blue, shade), undefined, layer, shade);
        }
    }
    return vertices;
}

function profileFace(vertices, colors, layers, material, side, x, bottom, z, top, right = x + 1, front = z + 1) {
    const shade = side === 0 ? 1 : FACE_SHADE[side];
    const offset = material * 3;
    face(vertices, x, bottom, z, right, top, front, side,
        color(colors[offset], colors[offset + 1], colors[offset + 2], shade),
        undefined, materialLayer(layers, material, side), shade);
}

function appendModel(vertices, model, x, y, z, rgb) {
    for (let start = 0; start < model.length; start += MODEL_TRIANGLE_SIZE) {
        const layer = model[start + 15];
        const shade = model[start + 16];
        const [r, g, b] = layer < 0 ? color(rgb[0], rgb[1], rgb[2], shade) : TEXTURED_MODEL_COLOR;
        for (let offset = start; offset < start + 15; offset += MODEL_VERTEX_SIZE) {
            vertices.vertex(x + model[offset], y + model[offset + 1], z + model[offset + 2], r, g, b, 1,
                model[offset + 3], model[offset + 4], layer, shade);
        }
    }
}

function transparentCell(material, models, water) {
    return material === 0 || !!models?.[material] || !!water?.[material];
}

function waterPalette(palette, models) {
    return palette?.map((key, index) => key === "minecraft:water" || key.startsWith("minecraft:water[")
        || !!models?.[index] && (/^minecraft:kelp(?:_plant)?(?:\[|$)/.test(key)
            || /(?:\[|,)waterlogged=true(?:,|\])/.test(key)));
}

function waterFace(vertices, side, x, bottom, z, top, stillWaterLayer) {
    const shade = side === 0 ? 1 : FACE_SHADE[side];
    const tint = WATER_COLOR.map(channel => channel * shade);
    face(vertices, x, bottom, z, x + 1, top, z + 1, side,
        tint, undefined, stillWaterLayer, shade, shade, WATER_OPACITY);
}

function isCutoutPlant(key) {
    return /^minecraft:(?:vine|(?:cave|twisting|weeping)_vines(?:_plant)?|(?:short|tall)_grass|(?:large_)?fern)(?:\[|$)/.test(key);
}

class ModelInstances {
    constructor(palette) {
        this.palette = palette;
        this.batches = new Map();
        this.triangles = 0;
    }

    uses(material) {
        const key = this.palette[material];
        return key?.startsWith("i_architecture:")
            || /^(?:minecraft|create|quark|copycats):(?:[a-z_]+_)?ladder(?:\[|$)/.test(key)
            || /^minecraft:(?:[a-z_]+_fence(?:_gate)?|kelp(?:_plant)?|(?:[a-z_]+_)?torch)(?:\[|$)/.test(key)
            || isCutoutPlant(key);
    }

    add(material, model, x, y, z, rgb) {
        if (!model.length) return true;
        this.triangles += model.length / MODEL_TRIANGLE_SIZE;
        if (this.triangles > MAX_INSTANCED_TRIANGLES) return false;
        let batch = this.batches.get(material);
        if (!batch) {
            batch = { model, rgb, offsets: [], cullBackFaces: isCutoutPlant(this.palette[material]) };
            this.batches.set(material, batch);
        }
        batch.offsets.push(x, y, z);
        return true;
    }
}

function profileVertices(tile, neighbors, layers, models = NO_MODELS, neighborModels = NO_MODELS, instances,
    stillWaterLayer = -1) {
    // A relief chunk commonly needs one to three thousand faces; start near that to avoid regrowth.
    const vertices = new VertexWriter(1024 * QUAD_INDICES.length * VERTEX_SIZE);
    const water = new VertexWriter(16 * QUAD_INDICES.length * VERTEX_SIZE);
    const limit = MAX_TERRAIN_FACES * QUAD_INDICES.length * VERTEX_SIZE;
    const { columns, tops, colors, palette } = tile.relief;
    const wet = waterPalette(palette, models);
    const neighborWater = neighbors.map((neighbor, side) => waterPalette(neighbor?.relief?.palette, neighborModels[side]));
    mergeTops(TILE_SIZE, i => {
        const material = columns[i]?.[0];
        return material && !models[material] && !wet[material];
    }, (a, b) => tops[a] === tops[b] && columns[a]?.[0] === columns[b]?.[0],
    (i, x, z, right, front) => profileFace(vertices, colors, layers, columns[i][0], 0, x, tops[i], z,
        tops[i] + 1, right, front));
    for (let index = 0; index < columns.length; index++) {
        const column = columns[index];
        if (!column?.length) continue;
        const top = tops[index];
        const x = index % TILE_SIZE;
        const z = Math.floor(index / TILE_SIZE);
        for (let depth = 0; depth < column.length; depth++) {
            const material = column[depth];
            if (material === 0) continue;
            const y = top - depth;
            const model = models[material];
            const above = column[depth - 1];
            const below = column[depth + 1];
            if (wet[material]) {
                if (depth === 0 || !wet[above] && transparentCell(above, models)) {
                    waterFace(water, 0, x, y, z, y + 1, stillWaterLayer);
                }
                if (!wet[below] && transparentCell(below, models)) {
                    waterFace(water, 1, x, y, z, y + 1, stillWaterLayer);
                }
            }
            if (model) {
                const offset = material * 3;
                const rgb = colors.subarray(offset, offset + 3);
                if (instances?.uses(material)) {
                    if (!instances.add(material, model, x, y, z, rgb)) return null;
                } else {
                    if (vertices.length + model.length / MODEL_TRIANGLE_SIZE * 3 * VERTEX_SIZE > limit) return null;
                    appendModel(vertices, model, x, y, z, rgb);
                }
                continue;
            }
            if (wet[material]) continue;
            if (depth > 0 && transparentCell(above, models, wet)) {
                profileFace(vertices, colors, layers, material, 0, x, y, z, y + 1);
            }
            if (transparentCell(below, models, wet)) {
                profileFace(vertices, colors, layers, material, 1, x, y, z, y + 1);
            }
        }
        for (let side = 0; side < TILE_NEIGHBORS.length; side++) {
            const [dx, dz] = TILE_NEIGHBORS[side];
            const nx = x + dx;
            const nz = z + dz;
            const inside = nx >= 0 && nx < TILE_SIZE && nz >= 0 && nz < TILE_SIZE;
            const adjacent = inside ? tile.relief : neighbors[side]?.relief;
            const adjacentModels = inside ? models : neighborModels[side];
            const adjacentWet = inside ? wet : neighborWater[side];
            const adjacentIndex = ((nz + TILE_SIZE) % TILE_SIZE) * TILE_SIZE + (nx + TILE_SIZE) % TILE_SIZE;
            const adjacentTop = adjacent?.tops[adjacentIndex];
            const adjacentColumn = adjacent?.columns[adjacentIndex];
            let startDepth = 0;
            let material = 0;
            for (let depth = 0; depth <= column.length; depth++) {
                const y = top - depth;
                const cell = column[depth] ?? 0;
                const other = adjacentColumn?.[adjacentTop - y];
                // A model can leave parts of adjoining block faces visible.
                // Only the top block gets an edge face alongside an unsampled column.
                const exposed = adjacent
                    ? y > adjacentTop || (wet[cell] ? !adjacentWet?.[other] && transparentCell(other, adjacentModels)
                        : transparentCell(other, adjacentModels, adjacentWet))
                    : depth === 0;
                const next = exposed && (wet[cell] || !models[cell]) ? cell : 0;
                if (next === material) continue;
                if (material !== 0) {
                    if (wet[material]) {
                        waterFace(water, side + 2, x, y + 1, z, top - startDepth + 1, stillWaterLayer);
                    } else {
                        profileFace(vertices, colors, layers, material, side + 2, x, y + 1, z, top - startDepth + 1);
                    }
                }
                startDepth = depth;
                material = next;
            }
        }
        if (vertices.length + water.length > limit) return null;
    }
    return { vertices, water, instances: instances?.batches.values() };
}

function terrainVertices(tile, neighbors, layers, models, neighborModels, stillWaterLayer) {
    if (!tile.relief) return surfaceVertices(tile, neighbors, layers);
    const instances = new ModelInstances(tile.relief.palette);
    const detailed = profileVertices(tile, neighbors, layers, models, neighborModels, instances, stillWaterLayer);
    if (detailed) return detailed;
    // Fall back for the whole tile so dense cavities or models do not leave missing columns.
    const cubes = models.length ? profileVertices(tile, neighbors, layers, NO_MODELS, NO_MODELS,
        undefined, stillWaterLayer) : null;
    return cubes ?? surfaceVertices(tile, neighbors, NO_MATERIALS);
}

function shapeVertices(rows) {
    const vertices = new VertexWriter();
    const blocks = rows.slice(0, MAX_SHAPE_BLOCKS).filter(row => Array.isArray(row)
        && row.length >= 6 && row.slice(0, 6).every(Number.isFinite));
    if (!blocks.length) return vertices;
    const [originX, originY, originZ] = blocks[0];
    const key = (x, y, z) => [x - originX, y - originY, z - originZ].map(n => Math.round(n * 1024)).join("/");
    const occupied = new Map(blocks.map(block => [key(...block), block]));
    for (const [x, y, z, red, green, blue] of occupied.values()) {
        for (const [side, [dx, dy, dz]] of FACE_NEIGHBORS.entries()) {
            if (occupied.has(key(x + dx, y + dy, z + dz))) continue;
            face(vertices, x, y, z, x + 1, y + 1, z + 1, side, color(red, green, blue, FACE_SHADE[side]));
        }
    }
    return vertices;
}

function modelVertices(rows, layers, details, models, palette) {
    const vertices = new VertexWriter();
    const replaced = new Set();
    const instances = new ModelInstances(palette);
    let instancesFit = true;
    for (const [x, y, z, material] of details ?? []) {
        const model = models[material];
        if (!model) continue;
        if (instances.uses(material)) {
            if (!instancesFit || !instances.add(material, model, x, y, z, NEUTRAL_MODEL_COLOR)) {
                instancesFit = false;
                continue;
            }
            replaced.add(material);
            continue;
        }
        if (vertices.length / (3 * VERTEX_SIZE) + model.length / MODEL_TRIANGLE_SIZE > MAX_CRAFT_DETAIL_TRIANGLES) {
            vertices.length = 0;
            replaced.clear();
            instances.batches.clear();
            break;
        }
        appendModel(vertices, model, x, y, z, NEUTRAL_MODEL_COLOR);
        replaced.add(material);
    }
    if (!instancesFit) {
        instances.batches.clear();
        for (const material of replaced) if (instances.uses(material)) replaced.delete(material);
    }
    for (const row of rows.slice(0, MAX_SHAPE_FACES)) {
        if (!Array.isArray(row) || row.length < 10 || !row.every(Number.isFinite)) continue;
        const [x, y, z, side, u, v, red, green, blue, material] = row;
        if (!Number.isInteger(side) || side < 0 || side >= FACE_NEIGHBORS.length || u < 1 || v < 1) continue;
        if (replaced.has(material)) continue;
        // The far bound of the normal axis offsets UP, EAST and SOUTH by one block.
        // The tangent axes span the greedy face's full dimensions and repeat its material.
        const [width, height, depth] = side < 2 ? [u, 1, v]
            : side < 4 ? [1, v, u] : [u, v, 1];
        const shade = FACE_SHADE[side];
        face(vertices, x, y, z, x + width, y + height, z + depth, side,
            color(red, green, blue, shade), undefined, materialLayer(layers, material, side), shade);
    }
    return { vertices, instances: instances.batches.values() };
}

function fallbackVertices() {
    const vertices = new VertexWriter();
    const pieces = [
        [-.92, -.78, -2.52, .92, -.28, 2.02, 56, 43, 48],
        [-1.36, -.28, -2.74, 1.36, .18, 2.14, 146, 89, 58],
        [-.74, -.28, 2.14, .74, .20, 2.88, 169, 113, 65],
        [-1.15, .18, -2.12, 1.15, .37, 1.81, 198, 147, 87],
        [-.78, .37, .66, .78, .78, 1.76, 63, 113, 109],
        [-.065, .18, -1.68, .065, 1.32, -1.53, 207, 149, 84],
        [-.065, .37, .6, .065, 1.32, .74, 207, 149, 84],
        [-1.0, 1.32, -2.68, 1.0, 1.57, 2.02, 175, 123, 72],
        [-1.48, 1.57, -2.2, 1.48, 2.45, 1.68, 191, 153, 100],
        [-1.13, 2.45, -2.39, 1.13, 2.73, 1.91, 219, 183, 126],
        [-.85, 1.62, 1.68, .85, 2.43, 2.41, 221, 178, 110],
        [-.78, 1.6, -2.85, .78, 2.33, -2.2, 169, 124, 78],
        [-.19, 1.67, -3.25, .19, 2.65, -2.66, 115, 148, 135],
        [-1.55, -.1, -.67, -1.35, .1, .35, 117, 202, 174],
        [1.35, -.1, -.67, 1.55, .1, .35, 117, 202, 174]
    ];
    for (const [x0, y0, z0, x1, y1, z1, r, g, b] of pieces) {
        for (let side = 0; side < FACE_NEIGHBORS.length; side++) {
            face(vertices, x0, y0, z0, x1, y1, z1, side, color(r, g, b, FACE_SHADE[side]));
        }
    }
    return vertices;
}

function rotation(value) {
    if (!value) return IDENTITY;
    const raw = [value.x, value.y, value.z, value.w];
    const length = Math.hypot(...raw);
    return length > 0 && Number.isFinite(length) ? raw.map(n => n / length) : IDENTITY;
}

function topAt(tiles, x, z) {
    const cx = Math.floor(x / TILE_SIZE);
    const cz = Math.floor(z / TILE_SIZE);
    return tileHeight(tiles.get(tileId(cx, cz)), x - cx * TILE_SIZE, z - cz * TILE_SIZE);
}

function finitePoint(point) {
    return point && Number.isFinite(point.x) && Number.isFinite(point.y) && Number.isFinite(point.z);
}

function position(point, camera) {
    return [point.x - camera.x, point.y - camera.y, point.z - camera.z];
}

function shipShadow(vertices, point, tiles, camera) {
    const ground = topAt(tiles, Math.floor(point.x), Math.floor(point.z));
    if (ground === VOID_HEIGHT || point.y <= ground) return;
    const elevation = point.y - ground;
    const spread = clamp(1.5 + elevation * .06, 1.5, 4.5);
    const darkness = clamp(.38 - elevation * .005, .13, .35);
    for (let z = Math.floor(point.z - spread); z <= Math.floor(point.z + spread); z++) {
        for (let x = Math.floor(point.x - spread); x <= Math.floor(point.x + spread); x++) {
            const height = topAt(tiles, x, z);
            const amount = 1 - Math.hypot((x + .5 - point.x) / spread, (z + .5 - point.z) / spread);
            if (height === VOID_HEIGHT || height >= point.y || amount <= 0) continue;
            const left = x - camera.x;
            const top = z - camera.z;
            const y = height - camera.y + .035;
            quad(vertices, [[left, y, top], [left, y, top + 1], [left + 1, y, top + 1], [left + 1, y, top]],
                SHADOW_COLOR, darkness * amount);
        }
    }
}

function strokeTrail(vertices, trail, orientation, camera, view) {
    for (let index = 1; index < trail.length; index++) {
        const before = trail[index - 1]?.position;
        const after = trail[index]?.position;
        if (trail[index]?.breakBefore || !finitePoint(before) || !finitePoint(after)) continue;
        const a = project(orientation, before.x, before.y, before.z, camera, view);
        const b = project(orientation, after.x, after.y, after.z, camera, view);
        const dx = b.x - a.x;
        const dy = b.y - a.y;
        const length = Math.hypot(dx, dy);
        if (length < .05) continue;
        const width = 1.3 / (length * camera.scale);
        const offset = orientation.right.map((r, axis) => width * (-dy * r + dx * orientation.down[axis]));
        const from = position(before, camera);
        const to = position(after, camera);
        const corners = [from.map((v, i) => v - offset[i]), to.map((v, i) => v - offset[i]),
            to.map((v, i) => v + offset[i]), from.map((v, i) => v + offset[i])];
        quad(vertices, corners, TRAIL_COLOR, .22 + .68 * (index / trail.length));
    }
}

function visibleTile(x, z, minimum, maximum, orientation, camera, view, margin = 0, size = TILE_SIZE) {
    const halfSize = size / 2;
    const halfHeight = (maximum - minimum) / 2;
    const dx = x + halfSize - camera.x;
    const dy = minimum + halfHeight - camera.y;
    const dz = z + halfSize - camera.z;
    const right = orientation.right;
    const down = orientation.down;
    const cx = dot(right, dx, dy, dz) * camera.scale + view.width / 2;
    const spread = halfSize + margin;
    const width = camera.scale * spread * (Math.abs(right[0]) + Math.abs(right[2]));
    if (cx + width < 0 || cx - width > view.width) return false;
    const cy = dot(down, dx, dy, dz) * camera.scale + view.height / 2;
    const height = camera.scale * (spread * (Math.abs(down[0]) + Math.abs(down[2]))
        + (halfHeight + margin) * Math.abs(down[1]));
    return cy + height >= 0 && cy - height <= view.height;
}

function projectedDistance(x, y, z, orientation, camera, view, focus) {
    const point = project(orientation, x, y, z, camera, view);
    return (point.x - (focus?.x ?? view.width / 2)) ** 2 + (point.y - (focus?.y ?? view.height / 2)) ** 2;
}

function sameSurfaceTile(a, b) {
    return a === b || !!a && !!b && a.x === b.x && a.z === b.z && a.heights === b.heights
        && a.colors === b.colors && a.materialIndices === b.materialIndices && a.palette === b.palette;
}

function hasProfile(tile) {
    // Map tiles expose parsed relief lazily. Leave it cold until a visible tile needs a mesh.
    return "reliefSource" in tile ? !!tile.reliefSource : !!tile.relief;
}

// Each draw records its region and region indices (or tile ids), so blendTerrain can fade it per chunk.
function drawSurfaceChunks(opaque, covered, mesh, region, translation, indices = null, useTextures = true) {
    if (indices === null) {
        opaque.push({ mesh, translation, useTextures, region, indices: null });
        for (const id of region.ids) covered.add(id);
        return;
    }
    // Consecutive chunks share a single draw. Completed relief only replaces the matching chunks.
    let run = null;
    for (const index of indices) {
        covered.add(region.ids[index]);
        const [first, count] = mesh.ranges[index];
        if (!count) continue;
        if (run && run.first + run.count === first) {
            run.count += count;
            run.indices.push(index);
        } else {
            run = { mesh, translation, first, count, useTextures, region, indices: [index] };
            opaque.push(run);
        }
    }
}

/**
 * Splits terrain draws into opaque ones and ones still blending with the coarser terrain below:
 * chunks that arrived within the fade, and chunks at the edge of detailed coverage (`seams`,
 * terrain-detail.js). Returns the opaque and translucent draws, and the covered chunks that hide
 * the overview: those drawn opaque.
 */
function blendTerrain(terrain, alphaOf) {
    const solid = [];
    const translucent = [];
    const hidden = new Set(terrain.covered);
    const blend = (entry, alpha, ids) => {
        if (alpha >= 1) solid.push(entry);
        else {
            translucent.push({ ...entry, alpha });
            for (const id of ids) hidden.delete(id);
        }
    };
    for (const entry of terrain.opaque) {
        if (entry.ids) {
            blend(entry, Math.min(...entry.ids.map(alphaOf)), entry.ids);
            continue;
        }
        const { mesh, region } = entry;
        const indices = entry.indices ?? region.ids.map((_, index) => index);
        if (indices.every(index => alphaOf(region.ids[index]) >= 1)) {
            solid.push(entry);
            continue;
        }
        if (!mesh.ranges) {
            const ids = indices.map(index => region.ids[index]);
            blend(entry, Math.min(...ids.map(alphaOf)), ids);
            continue;
        }
        // Per chunk, merging neighbours that share an opacity into one draw.
        let run = null;
        for (const index of indices) {
            const id = region.ids[index];
            const alpha = alphaOf(id);
            if (alpha < 1) hidden.delete(id);
            const [first, count] = mesh.ranges[index];
            if (!count) continue;
            if (run?.alpha === alpha && run.first + run.count === first) run.count += count;
            else {
                run = { mesh, translation: entry.translation, first, count, useTextures: entry.useTextures, alpha };
                (alpha < 1 ? translucent : solid).push(run);
            }
        }
    }
    return { solid, translucent, hidden };
}

/** WebGL2 orthographic renderer. Public points use the same projection as the depth-tested scene. */
export class ReliefRenderer {
    constructor(canvas) {
        const gl = canvas.getContext("webgl2", { alpha: false, depth: true, antialias: true });
        if (!gl) throw new Error("WebGL2 is unavailable");
        this.canvas = canvas;
        this.gl = gl;
        this.program = reliefProgram(gl);
        this.uniforms = Object.fromEntries(["right", "up", "depth", "translation", "orientation", "textures", "useTextures",
            "alpha"].map(name => [name, gl.getUniformLocation(this.program, "u_" + name)]));
        // When each detailed chunk arrived, and the blend at the edge of detailed coverage.
        this.tileArrivals = new Arrivals();
        this.seams = { tiles: null, archive: null, preview: null, opacity: new Map() };
        // Per frame: the fade clock, and an offset that draws the overview slightly farther away.
        this.fade = { now: 0, millis: 0 };
        this.depthBias = null;
        this.translucent = gl.createBuffer();
        if (!this.translucent) throw new Error("Could not allocate map relief buffers");
        this.translucentVao = this.createVertexArray(this.translucent);
        this.terrain = new Map();
        this.terrainBytes = 0;
        this.drawGeneration = 0;
        this.ranges = new WeakMap();
        this.wideSurfaces = new Map();
        this.surfaceRegions = new Map();
        this.surfaceBatches = new Map();
        this.surfaceBytes = 0;
        this.modelPalettes = new WeakMap();
        this.locationTiles = null;
        this.tileSource = null;
        this.shapes = new Map();
        this.archive = {};
        this.archivePreview = {};
        this.fallback = this.createMesh(fallbackVertices());
        this.materialTable = undefined;
        this.texture = null;
        this.textureCapacity = 0;
        this.textureLimit = Math.min(MAX_TEXTURE_LAYERS, gl.getParameter(gl.MAX_ARRAY_TEXTURE_LAYERS));
        this.layerImages = [];
    }

    createMesh(data, positions = null) {
        const gl = this.gl;
        const vertices = data.vertices ?? data;
        const mesh = { buffer: null, vao: null, count: vertices.length / VERTEX_SIZE, batches: [], drawGeneration: 0,
            bytes: vertices.length * Float32Array.BYTES_PER_ELEMENT };
        try {
            if (mesh.count) {
                mesh.buffer = gl.createBuffer();
                if (!mesh.buffer) throw new Error("Could not allocate map relief geometry");
                gl.bindBuffer(gl.ARRAY_BUFFER, mesh.buffer);
                gl.bufferData(gl.ARRAY_BUFFER, vertexArray(vertices), gl.STATIC_DRAW);
                mesh.vao = this.createVertexArray(mesh.buffer, positions);
            }
            if (data.water?.length) {
                mesh.water = this.createMesh(data.water);
                mesh.bytes += mesh.water.bytes;
            }
            for (const { model, rgb, offsets, cullBackFaces } of data.instances ?? []) {
                const positions = gl.createBuffer();
                if (!positions) throw new Error("Could not allocate map relief instances");
                const batch = { positions, instances: offsets.length / 3, cullBackFaces, mesh: null };
                mesh.batches.push(batch);
                gl.bindBuffer(gl.ARRAY_BUFFER, positions);
                gl.bufferData(gl.ARRAY_BUFFER, new Float32Array(offsets), gl.STATIC_DRAW);
                const modelVertices = new VertexWriter();
                appendModel(modelVertices, model, 0, 0, 0, rgb);
                batch.mesh = this.createMesh(modelVertices, positions);
                mesh.bytes += batch.mesh.bytes + offsets.length * Float32Array.BYTES_PER_ELEMENT;
            }
        } catch (error) {
            this.deleteMesh(mesh);
            throw error;
        }
        return mesh;
    }

    deleteMesh(mesh) {
        const gl = this.gl;
        gl.deleteVertexArray(mesh.vao);
        gl.deleteBuffer(mesh.buffer);
        if (mesh.water) this.deleteMesh(mesh.water);
        for (const batch of mesh.batches) {
            gl.deleteBuffer(batch.positions);
            if (batch.mesh) this.deleteMesh(batch.mesh);
        }
    }

    createVertexArray(buffer, positions = null) {
        const gl = this.gl;
        const vao = gl.createVertexArray();
        if (!vao) throw new Error("Could not allocate map relief vertex state");
        gl.bindVertexArray(vao);
        gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
        gl.enableVertexAttribArray(0);
        gl.enableVertexAttribArray(1);
        gl.enableVertexAttribArray(2);
        gl.vertexAttribPointer(0, 3, gl.FLOAT, false, STRIDE, 0);
        gl.vertexAttribPointer(1, 4, gl.FLOAT, false, STRIDE, 3 * Float32Array.BYTES_PER_ELEMENT);
        gl.vertexAttribPointer(2, 4, gl.FLOAT, false, STRIDE, 7 * Float32Array.BYTES_PER_ELEMENT);
        if (positions) {
            gl.bindBuffer(gl.ARRAY_BUFFER, positions);
            gl.enableVertexAttribArray(3);
            gl.vertexAttribDivisor(3, 1);
            gl.vertexAttribPointer(3, 3, gl.FLOAT, false, 0, 0);
        }
        return vao;
    }

    /** Draws `mesh`. An `alpha` below 1 blends it over what is already drawn; the caller enables blending. */
    draw(mesh, translation, orientation = IDENTITY, first = 0, count = mesh.count, useTextures = true, alpha = 1) {
        if (!count && !mesh.batches?.length) return;
        const gl = this.gl;
        if (this.drawWithTextures !== useTextures) {
            gl.uniform1i(this.uniforms.useTextures, useTextures ? 1 : 0);
            this.drawWithTextures = useTextures;
        }
        if (this.drawAlpha !== alpha) {
            gl.uniform1f(this.uniforms.alpha, alpha);
            this.drawAlpha = alpha;
        }
        const bias = this.depthBias;
        gl.uniform3fv(this.uniforms.translation, bias
            ? [translation[0] + bias[0], translation[1] + bias[1], translation[2] + bias[2]] : translation);
        if (orientation !== this.drawOrientation) {
            gl.uniform4fv(this.uniforms.orientation, orientation);
            this.drawOrientation = orientation;
        }
        if (count) {
            gl.bindVertexArray(mesh.vao);
            gl.drawArrays(gl.TRIANGLES, first, count);
        }
        if (mesh.batches?.length) {
            for (const batch of mesh.batches) {
                gl.bindVertexArray(batch.mesh.vao);
                // Opposite plant faces can share a plane with different cutout masks.
                if (batch.cullBackFaces) gl.enable(gl.CULL_FACE);
                gl.drawArraysInstanced(gl.TRIANGLES, 0, batch.mesh.count, batch.instances);
                if (batch.cullBackFaces) gl.disable(gl.CULL_FACE);
            }
        }
    }

    drawTranslucent(vertices) {
        if (!vertices.length) return;
        const gl = this.gl;
        gl.bindBuffer(gl.ARRAY_BUFFER, this.translucent);
        gl.bufferData(gl.ARRAY_BUFFER, vertexArray(vertices), gl.STREAM_DRAW);
        this.draw({ vao: this.translucentVao, count: vertices.length / VERTEX_SIZE }, [0, 0, 0]);
    }

    uploadMaterials(table) {
        const gl = this.gl;
        const images = table?.textures ?? [];
        const count = Math.min(images.length, this.textureLimit);
        if (!this.texture || count > this.textureCapacity) {
            const capacity = Math.min(2 ** Math.ceil(Math.log2(Math.max(count, 1))), this.textureLimit);
            const texture = gl.createTexture();
            if (!texture) throw new Error("Could not allocate relief material textures");
            gl.deleteTexture(this.texture);
            this.texture = texture;
            this.textureCapacity = capacity;
            this.layerImages = [];
            gl.bindTexture(gl.TEXTURE_2D_ARRAY, texture);
            gl.texStorage3D(gl.TEXTURE_2D_ARRAY, TEXTURE_LEVELS, gl.RGBA8, TILE_SIZE, TILE_SIZE, capacity);
            gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_MAG_FILTER, gl.NEAREST);
            gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_MIN_FILTER, gl.NEAREST_MIPMAP_LINEAR);
            gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_WRAP_S, gl.REPEAT);
            gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_WRAP_T, gl.REPEAT);
        }
        let changed = false;
        for (let index = 0; index < count; index++) {
            const image = images[index];
            const valid = image instanceof Uint8Array && image.length === TILE_SIZE * TILE_SIZE * 4;
            if (valid && image !== this.layerImages[index]) {
                gl.texSubImage3D(gl.TEXTURE_2D_ARRAY, 0, 0, 0, index, TILE_SIZE, TILE_SIZE, 1,
                    gl.RGBA, gl.UNSIGNED_BYTE, image);
                changed = true;
            }
            this.layerImages[index] = valid ? image : null;
        }
        this.layerImages.length = count;
        this.materialVersion = { textures: this.layerImages.slice() };
        this.compatibleBanks = new WeakMap();
        if (changed) gl.generateMipmap(gl.TEXTURE_2D_ARRAY);
        this.materialTable = table;
        this.waterLayer = this.stillWaterLayer();
    }

    canUseTextureLayers(bank) {
        if (bank === this.materialVersion || !bank) return true;
        let compatible = this.compatibleBanks.get(bank);
        if (compatible === undefined) {
            compatible = bank.textures.every((image, layer) => !image || image === this.layerImages[layer]);
            this.compatibleBanks.set(bank, compatible);
        }
        return compatible;
    }

    layersForPalette(palette) {
        if (!palette?.length || !this.materialTable) return NO_MATERIALS;
        const mapping = new Int16Array(palette.length * FACE_NEIGHBORS.length).fill(-1);
        for (let index = 0; index < palette.length; index++) {
            if (!palette[index]) continue;
            const faces = this.materialTable.materials.get(palette[index]);
            if (!faces) continue;
            for (let side = 0; side < FACE_NEIGHBORS.length; side++) {
                const layer = faces[side];
                if (Number.isInteger(layer) && this.layerImages[layer]) {
                    mapping[index * FACE_NEIGHBORS.length + side] = layer;
                }
            }
        }
        return mapping;
    }

    stillWaterLayer() {
        const materials = this.materialTable?.materials;
        if (!materials) return -1;
        const source = materials.get(WATER_KEY)?.[0];
        if (this.layerImages[source]) return source;
        for (const [key, faces] of materials) {
            if ((key === "minecraft:water" || key.startsWith("minecraft:water[")) && this.layerImages[faces[0]]) {
                return faces[0];
            }
        }
        return -1;
    }

    modelsForPalette(palette) {
        const source = this.materialTable?.models;
        if (!palette?.length || !source?.size) return NO_MODELS;
        const saved = this.modelPalettes.get(palette);
        if (source === saved?.source) return saved.values;
        const models = palette.map(key => source.get(key));
        let values = models.some(Boolean) ? models : NO_MODELS;
        if (values.length === saved?.values.length && values.every((value, index) => value === saved.values[index])) {
            values = saved.values;
        }
        this.modelPalettes.set(palette, { source, values });
        return values;
    }

    cachedMesh(cache, key, palette, build, neighbors = null, models = NO_MODELS, deadline = Infinity) {
        const entry = cache.get(key);
        const sameEdges = entry && (!neighbors || neighbors.every((tile, side) => tile === entry.neighbors[side]));
        const sameModels = entry && models.length === entry.models.length
            && models.every((value, index) => value === entry.models[index]);
        if (sameEdges && sameModels && entry.table === this.materialVersion && entry.palette === palette) return entry.mesh;
        const layers = this.layersForPalette(palette);
        // Asset refreshes replace the whole texture table. A mesh only changes if its layer IDs do.
        if (sameEdges && sameModels && layers.length === entry.layers.length
            && layers.every((layer, i) => layer === entry.layers[i])) {
            entry.table = this.materialVersion;
            entry.palette = palette;
            return entry.mesh;
        }
        if (performance.now() >= deadline) return null;
        const mesh = this.createMesh(build(layers));
        if (cache === this.terrain) this.terrainBytes += mesh.bytes - (entry?.mesh.bytes ?? 0);
        if (entry) this.deleteMesh(entry.mesh);
        cache.set(key, { mesh, neighbors, layers, models, table: this.materialVersion, palette });
        return mesh;
    }

    range(tile, surface) {
        if (!surface && tile.relief) return { minimum: tile.relief.lowest, maximum: tile.relief.highest };
        if (Number.isFinite(tile.lowest)) return { minimum: tile.lowest - 1, maximum: tile.highest };
        if (!this.ranges.has(tile)) {
            let minimum = Infinity;
            let maximum = -Infinity;
            for (const height of tile.heights) {
                if (height === VOID_HEIGHT) continue;
                minimum = Math.min(minimum, height - 1);
                maximum = Math.max(maximum, height);
            }
            this.ranges.set(tile, { minimum, maximum });
        }
        return this.ranges.get(tile);
    }

    /**
     * Renders a frame. `refine` is called while terrain is still being built. New detail fades in
     * over `fadeMillis` milliseconds (0 shows it at once), calling `animate` for the next frame. Detail
     * blends into the overview where `savedDetail`, the chunk ids with saved detail, goes on beyond it.
     */
    render({ tiles, archiveTiles, archivePreview, archivePreviewSize = 1, ships = [], trail = [],
        camera, view, materials = null, surfaceStep = 1, fullRelief = surfaceStep === 1, refine = null, focus = null,
        settled = false, fadeMillis = 0, animate = null, savedDetail = null }) {
        if (view.width <= 0 || view.height <= 0 || camera.scale <= 0) return;
        const gl = this.gl;
        if (gl.isContextLost()) throw new Error("WebGL2 context was lost");
        const width = Math.max(1, Math.round(view.width * view.pixelRatio));
        const height = Math.max(1, Math.round(view.height * view.pixelRatio));
        if (this.canvas.width !== width) this.canvas.width = width;
        if (this.canvas.height !== height) this.canvas.height = height;
        gl.viewport(0, 0, width, height);
        gl.clearColor(.058, .094, .116, 1);
        gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);
        gl.enable(gl.DEPTH_TEST);
        gl.depthFunc(gl.LEQUAL);
        gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
        gl.useProgram(this.program);
        this.drawOrientation = null;
        this.drawWithTextures = null;
        this.drawAlpha = null;
        this.drawGeneration++;
        const now = performance.now();
        this.fade = { now, millis: fadeMillis };
        gl.activeTexture(gl.TEXTURE0);
        gl.bindTexture(gl.TEXTURE_2D_ARRAY, this.texture);
        if (materials !== this.materialTable) this.uploadMaterials(materials);
        gl.uniform1i(this.uniforms.textures, 0);
        const orientation = axes(camera);
        const depth = Math.max(4096, 3 * Math.max(view.width, view.height) / camera.scale);
        gl.uniform3fv(this.uniforms.right, orientation.right.map(value => value * 2 * camera.scale / view.width));
        gl.uniform3fv(this.uniforms.up, orientation.down.map(value => value * -2 * camera.scale / view.height));
        gl.uniform3fv(this.uniforms.depth, orientation.near.map(value => -value / depth));

        const byLocation = this.indexTerrain(tiles);
        this.tileArrivals.update(byLocation.keys(), now, byLocation);
        const terrain = this.prepareTerrain(byLocation, orientation, camera, view, surfaceStep, fullRelief, refine, focus,
            settled ? SETTLED_BUILD_MILLIS : TERRAIN_BUILD_MILLIS);
        // Detail still fading in, or at the edge of its coverage, blends over the overview kept under it.
        const seams = this.seamOpacity(byLocation, archiveTiles, archivePreview, archivePreviewSize, savedDetail);
        const blended = blendTerrain(terrain, id => Math.min(this.tileArrivals.alpha(id, now, fadeMillis), seams.get(id) ?? 1));
        const archiveWork = refine ? { deadline: performance.now() + ARCHIVE_BUILD_MILLIS, deferred: false } : null;
        if (this.drawArchive(this.archivePreview, archivePreview, NO_LIVE_TILES, orientation, camera, view,
            archivePreviewSize, archiveWork)) {
            // A coarse preview estimates the height of a wide area. Closer terrain owns its depth.
            gl.clear(gl.DEPTH_BUFFER_BIT);
        }
        // The overview's cells average their columns' heights. Drawn a few blocks farther from the
        // camera, without moving on screen, they stay behind detail that blends over them.
        this.depthBias = orientation.near.map(value => -value * ARCHIVE_DEPTH_BIAS);
        this.drawArchive(this.archive, archiveTiles, blended.hidden, orientation, camera, view, 1, archiveWork, focus);
        this.depthBias = null;
        for (const { mesh, translation, first, count, useTextures } of blended.solid) {
            mesh.drawGeneration = this.drawGeneration;
            this.draw(mesh, translation, IDENTITY, first, count, useTextures);
        }
        this.drawShips(ships, camera);

        gl.enable(gl.BLEND);
        gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
        for (const { mesh, translation, first, count, useTextures, alpha } of blended.translucent) {
            mesh.drawGeneration = this.drawGeneration;
            this.draw(mesh, translation, IDENTITY, first, count, useTextures, alpha);
        }
        gl.depthMask(false);
        for (const { mesh, translation, ids } of terrain.water) {
            this.draw(mesh, translation, IDENTITY, 0, mesh.count, true, this.tileArrivals.alpha(ids[0], now, fadeMillis));
        }
        const shadows = new VertexWriter();
        for (const ship of ships) {
            if (finitePoint(ship.position)) shipShadow(shadows, ship.position, byLocation, camera);
        }
        this.drawTranslucent(shadows);
        const tracks = new VertexWriter();
        strokeTrail(tracks, trail, orientation, camera, view);
        this.drawTranslucent(tracks);
        gl.depthMask(true);
        gl.disable(gl.BLEND);
        this.trimTerrain();
        if (terrain.deferred || archiveWork?.deferred) refine?.();
        if (this.tileArrivals.fading(now, fadeMillis) || this.archive.arrivals?.fading(now, fadeMillis)) animate?.();
    }

    /** Blend weights at the edge of detailed coverage, recomputed when the terrain or overview changes. */
    seamOpacity(tiles, archiveTiles, preview, previewSize, saved) {
        const cached = this.seams;
        if (cached.tiles === tiles && cached.archive === archiveTiles && cached.preview === preview
            && cached.saved === saved) return cached.opacity;
        // Only where saved detail goes on beyond what is drawn: the edge of the drawn detail, not of the data.
        const coarse = (x, z) => !!saved?.has(tileId(x, z)) && (!!archiveTiles?.has(tileId(x, z))
            || !!preview?.has(tileId(Math.floor(x / previewSize) * previewSize, Math.floor(z / previewSize) * previewSize)));
        this.seams = { tiles, archive: archiveTiles, preview, saved, opacity: seamOpacity(tiles, coarse) };
        return this.seams.opacity;
    }

    indexTerrain(source) {
        if (source === this.tileSource && this.locationTiles) return this.locationTiles;
        const indexed = new Map();
        for (const tile of source instanceof Map ? source.values() : source) {
            if (tile.heights?.length === 256 && tile.colors?.length === 768) indexed.set(tileId(tile.x, tile.z), tile);
        }
        this.tileSource = source;
        this.locationTiles = indexed;
        return indexed;
    }

    trimTerrain() {
        if (this.terrain.size <= MAX_TERRAIN_MESHES && this.terrainBytes <= MAX_TERRAIN_BYTES) return;
        const offscreen = [...this.terrain].filter(([, entry]) => entry.mesh.drawGeneration !== this.drawGeneration);
        offscreen.sort((a, b) => a[1].mesh.drawGeneration - b[1].mesh.drawGeneration);
        for (const [tile, { mesh }] of offscreen) {
            if (this.terrain.size <= MAX_TERRAIN_MESHES && this.terrainBytes <= MAX_TERRAIN_BYTES) break;
            this.terrainBytes -= mesh.bytes;
            this.deleteMesh(mesh);
            this.terrain.delete(tile);
        }
    }

    clearArchiveMesh(layer) {
        if (!layer.mesh) return;
        this.deleteMesh(layer.mesh.mesh);
        layer.mesh = null;
    }

    clearArchiveBatches(layer) {
        if (!layer.batches) return;
        for (const entry of layer.batches.values()) this.deleteMesh(entry.mesh);
        layer.batches.clear();
        layer.bytes = 0;
    }

    drawArchive(layer, source, live, orientation, camera, view, span, work = null, focus = null) {
        if (source !== layer.source || span !== layer.span) {
            const previous = span === layer.span ? layer.index : null;
            if (!previous) layer.grid = null;
            layer.source = source;
            layer.span = span;
            layer.index = source ? indexArchive(source, span, previous) : null;
            // Newly loaded regions fade in over the coarser level drawn before them.
            layer.arrivals ??= new Arrivals();
            layer.arrivals.update(layer.index?.regions.keys() ?? [], this.fade.now, null);
        }
        const index = layer.index;
        if (!index?.tiles.size) {
            this.clearArchiveMesh(layer);
            this.clearArchiveBatches(layer);
            return false;
        }

        const regionSize = ARCHIVE_REGION_CHUNKS * TILE_SIZE * span;
        const regions = [];
        let count = 0;
        for (const region of index.regions.values()) {
            if (!visibleTile(region.x * regionSize, region.z * regionSize, region.minimum, region.maximum,
                orientation, camera, view, ARCHIVE_MARGIN, regionSize)) continue;
            regions.push(region);
            for (const tile of region.tiles) if (!live.has(tile.id)) count++;
        }
        if (!count) return false;
        const grid = layer.grid = archiveGrid(count, camera.scale, span, layer.grid);
        if (span === 1 && regions.length <= MAX_ARCHIVE_BATCHES) {
            this.clearArchiveMesh(layer);
            if (work) {
                const distance = region => projectedDistance((region.x + .5) * regionSize,
                    (region.minimum + region.maximum) / 2, (region.z + .5) * regionSize, orientation, camera, view, focus);
                regions.sort((a, b) => distance(a) - distance(b));
            }
            this.drawArchiveBatches(layer, regions, live, grid, camera, regionSize, work);
            return true;
        }
        this.clearArchiveBatches(layer);
        // Keep the very wide preview in a single draw, even when isolated regions
        // have only one sample each.
        const hidden = new Set();
        for (const id of live.keys()) if (index.tiles.has(id)) hidden.add(id);
        const saved = layer.mesh;
        if (!saved || saved.grid !== grid || regions.length !== saved.regions.length
            || regions.some((region, i) => region !== saved.regions[i])
            || !sameSet(hidden, saved.hidden)
            || index.regions.size !== regions.length && index !== saved.index) {
            this.clearArchiveMesh(layer);
            // Relative coordinates keep the batch aligned with neighboring live chunks at large world coordinates.
            const x = Math.floor(camera.x / TILE_SIZE) * TILE_SIZE;
            const z = Math.floor(camera.z / TILE_SIZE) * TILE_SIZE;
            const mesh = this.createMesh(archiveVertices(regions, index, hidden, grid, x, z, span));
            layer.mesh = { grid, regions, hidden, x, z, mesh, index };
        }
        const { mesh, x, z } = layer.mesh;
        this.draw(mesh, [x - camera.x, -camera.y, z - camera.z]);
        return !!mesh;
    }

    drawArchiveBatches(layer, regions, live, grid, camera, regionSize, work) {
        if (!layer.batches) {
            layer.batches = new Map();
            layer.bytes = 0;
        }
        const { index, batches } = layer;
        const hiddenByRegion = new Map();
        for (const id of live.keys()) {
            const regionId = index.tiles.get(id)?.regionId;
            if (!regionId) continue;
            if (!hiddenByRegion.has(regionId)) hiddenByRegion.set(regionId, new Set());
            hiddenByRegion.get(regionId).add(id);
        }
        for (const region of regions) {
            const neighbors = TILE_NEIGHBORS.map(([x, z]) => index.regions.get(tileId(region.x + x, region.z + z)));
            const hidden = [region, ...neighbors].map(neighbor => hiddenByRegion.get(neighbor?.id));
            const x = region.x * regionSize;
            const z = region.z * regionSize;
            let entry = batches.get(region.id);
            if (!entry || entry.grid !== grid || entry.region !== region
                || !neighbors.every((candidate, i) => candidate === entry.neighbors[i])
                || !hidden.every((candidate, i) => sameSet(candidate, entry.hidden[i]))) {
                if (work && performance.now() >= work.deadline) {
                    work.deferred = true;
                    // Keep an already-drawn region until its next resolution is ready, provided it
                    // still avoids all chunks drawn by the finer terrain layer.
                    if (entry?.region === region && sameSet(hidden[0], entry.hidden[0])) {
                        batches.delete(region.id);
                        batches.set(region.id, entry);
                        this.drawArchiveRegion(layer, region, entry.mesh, [x - camera.x, -camera.y, z - camera.z]);
                    }
                    continue;
                }
                if (entry) {
                    layer.bytes -= entry.mesh.count * STRIDE;
                    this.deleteMesh(entry.mesh);
                }
                const mesh = this.createMesh(archiveVertices([region], index, live, grid, x, z, 1));
                layer.bytes += mesh.count * STRIDE;
                entry = { mesh, grid, region, neighbors, hidden };
            }
            batches.delete(region.id);
            batches.set(region.id, entry);
            this.drawArchiveRegion(layer, region, entry.mesh, [x - camera.x, -camera.y, z - camera.z]);
        }
        while (batches.size > MAX_ARCHIVE_BATCHES || layer.bytes > MAX_ARCHIVE_BYTES) {
            const [id, entry] = batches.entries().next().value;
            layer.bytes -= entry.mesh.count * STRIDE;
            this.deleteMesh(entry.mesh);
            batches.delete(id);
        }
    }

    /** Draws one overview region, blended over the coarser preview while it fades in. */
    drawArchiveRegion(layer, region, mesh, translation) {
        const alpha = layer.arrivals?.alpha(region.id, this.fade.now, this.fade.millis) ?? 1;
        const gl = this.gl;
        if (alpha < 1) gl.enable(gl.BLEND);
        this.draw(mesh, translation, IDENTITY, 0, mesh.count, true, alpha);
        if (alpha < 1) gl.disable(gl.BLEND);
    }

    wideSurface(tile, step) {
        if (!tile || step === 1) return tile;
        let matching = this.wideSurfaces.get(step);
        if (!matching) {
            matching = new WeakMap();
            this.wideSurfaces.set(step, matching);
        }
        if (!matching.has(tile)) matching.set(tile, surfaceSample(tile, step));
        return matching.get(tile);
    }

    indexSurfaceRegions(tiles) {
        if (tiles === this.surfaceSource) return this.surfaceRegions;
        const regions = new Map();
        for (const tile of tiles.values()) {
            let { minimum, maximum } = this.range(tile, true);
            if (!Number.isFinite(maximum)) ({ minimum, maximum } = this.range(tile, false));
            if (!Number.isFinite(maximum)) continue;
            const x = Math.floor(tile.x / SURFACE_REGION_CHUNKS) * SURFACE_REGION_CHUNKS;
            const z = Math.floor(tile.z / SURFACE_REGION_CHUNKS) * SURFACE_REGION_CHUNKS;
            const id = tileId(x, z);
            let region = regions.get(id);
            if (!region) {
                region = { x, z, minimum, maximum, tiles: [], edges: [] };
                regions.set(id, region);
            }
            region.minimum = Math.min(region.minimum, minimum);
            region.maximum = Math.max(region.maximum, maximum);
            region.tiles.push(tile);
        }
        for (const [id, region] of regions) {
            region.tiles.sort((a, b) => a.z - b.z || a.x - b.x);
            region.edges = region.tiles.flatMap(tile => TILE_NEIGHBORS.map(([dx, dz]) =>
                tiles.get(tileId(tile.x + dx, tile.z + dz))));
            const previous = this.surfaceRegions.get(id);
            const sameSize = region.tiles.length === previous?.tiles.length;
            if (sameSize && region.tiles.every((tile, index) => tile === previous.tiles[index])
                && region.edges.every((tile, index) => tile === previous.edges[index])) regions.set(id, previous);
            else {
                // A full page may replace a surface page while leaving the sampled tops unchanged.
                // Keep the GPU proxy in place until those tiles have their relief meshes.
                region.surfaceKey = sameSize && region.tiles.every((tile, index) => sameSurfaceTile(tile, previous.tiles[index]))
                    && region.edges.every((tile, index) => sameSurfaceTile(tile, previous.edges[index]))
                    ? previous.surfaceKey : {};
                region.ids = region.tiles.map(tile => tileId(tile.x, tile.z));
            }
        }
        this.surfaceSource = tiles;
        this.surfaceRegions = regions;
        return regions;
    }

    surfaceBatch(id, region, step, deadline) {
        const key = step + "/" + id;
        const previous = this.surfaceBatches.get(key);
        const sameSurface = previous?.surfaceKey === region.surfaceKey;
        if (sameSurface && previous.table === this.materialVersion) {
            previous.region = region;
            this.surfaceBatches.delete(key);
            this.surfaceBatches.set(key, previous);
            return previous.mesh;
        }
        if (!sameSurface && performance.now() >= deadline) return null;
        const layers = region.tiles.map(tile => this.layersForPalette(tile.palette));
        if (sameSurface && layers.every((mapping, index) => {
            const saved = previous.layers[index];
            return mapping.length === saved.length && mapping.every((layer, i) => layer === saved[i]);
        })) {
            previous.region = region;
            previous.table = this.materialVersion;
            this.surfaceBatches.delete(key);
            this.surfaceBatches.set(key, previous);
            return previous.mesh;
        }
        if (performance.now() >= deadline) return null;
        if (previous) {
            this.removeSurfaceBatch(previous);
            this.surfaceBatches.delete(key);
        }
        const vertices = new VertexWriter(4096 * VERTEX_SIZE);
        const ranges = [];
        for (let index = 0; index < region.tiles.length; index++) {
            const tile = region.tiles[index];
            const samples = TILE_NEIGHBORS.map((_, side) =>
                this.wideSurface(region.edges[index * TILE_NEIGHBORS.length + side], step));
            const first = vertices.length / VERTEX_SIZE;
            surfaceVertices(this.wideSurface(tile, step), samples, layers[index], step, vertices,
                (tile.x - region.x) * TILE_SIZE, (tile.z - region.z) * TILE_SIZE);
            ranges.push([first, vertices.length / VERTEX_SIZE - first]);
        }
        const mesh = this.createMesh(vertices);
        mesh.ranges = ranges;
        this.surfaceBytes += mesh.count * STRIDE;
        this.surfaceBatches.set(key, { mesh, region, surfaceKey: region.surfaceKey, table: this.materialVersion, layers });
        return mesh;
    }

    retainedSurface(id, region) {
        let fallback = null;
        for (const step of [1, 2, 4]) {
            const entry = this.surfaceBatches.get(step + "/" + id);
            if (!entry || entry.surfaceKey !== region.surfaceKey) continue;
            if (this.canUseTextureLayers(entry.table)) return entry;
            fallback ??= entry;
        }
        return fallback;
    }

    removeSurfaceBatch(entry) {
        this.surfaceBytes -= entry.mesh.count * STRIDE;
        this.deleteMesh(entry.mesh);
    }

    trimSurfaceBatches(active) {
        if (this.surfaceBatches.size <= MAX_SURFACE_BATCHES && this.surfaceBytes <= MAX_SURFACE_BYTES) return;
        const visible = new Set(active.map(({ mesh }) => mesh));
        for (const [key, entry] of this.surfaceBatches) {
            if (this.surfaceBatches.size <= MAX_SURFACE_BATCHES && this.surfaceBytes <= MAX_SURFACE_BYTES) break;
            if (visible.has(entry.mesh)) continue;
            this.removeSurfaceBatch(entry);
            this.surfaceBatches.delete(key);
        }
    }

    prepareTerrain(tiles, orientation, camera, view, step, fullRelief, refine, focus, buildMillis = TERRAIN_BUILD_MILLIS) {
        const opaque = [];
        const water = [];
        const covered = new Set();
        let deferred = false;
        const surface = !fullRelief;
        const padding = surface ? 0 : RELIEF_CULL_PADDING + MODEL_MARGIN;
        const regionSize = SURFACE_REGION_CHUNKS * TILE_SIZE;
        const regions = [];
        for (const [id, region] of this.indexSurfaceRegions(tiles)) {
            const x = region.x * TILE_SIZE;
            const z = region.z * TILE_SIZE;
            if (visibleTile(x, z, region.minimum, region.maximum, orientation, camera, view, padding, regionSize)) {
                const distance = refine ? projectedDistance(x + regionSize / 2, (region.minimum + region.maximum) / 2,
                    z + regionSize / 2, orientation, camera, view, focus) : 0;
                const inView = visibleTile(x, z, region.minimum, region.maximum, orientation, camera, view, 0, regionSize);
                regions.push({ id, region, distance, inView, translation: [x - camera.x, -camera.y, z - camera.z] });
            }
        }
        if (refine) regions.sort((a, b) => Number(b.inView) - Number(a.inView) || a.distance - b.distance);
        const deadline = refine ? performance.now() + buildMillis : Infinity;
        for (const { id, region, translation } of regions) {
            if (surface) {
                const mesh = this.surfaceBatch(id, region, step, deadline);
                if (!mesh) deferred = true;
                const retained = mesh ? null : this.retainedSurface(id, region);
                const ready = mesh ?? retained?.mesh;
                // Old layer numbers may now address different textures. The same geometry still provides map colors.
                if (ready) drawSurfaceChunks(opaque, covered, ready, region, translation, null,
                    this.canUseTextureLayers(retained?.table));
                else for (const [index, tile] of region.tiles.entries()) {
                    const cached = this.terrain.get(tile);
                    if (!cached || !this.canUseTextureLayers(cached.table)) continue;
                    const offset = [tile.x * TILE_SIZE - camera.x, -camera.y, tile.z * TILE_SIZE - camera.z];
                    opaque.push({ mesh: cached.mesh, translation: offset, ids: [region.ids[index]] });
                    if (cached.mesh.water) water.push({ mesh: cached.mesh.water, translation: offset, ids: [region.ids[index]] });
                    covered.add(region.ids[index]);
                }
                continue;
            }
            const detailed = [];
            const surfaceOnly = [];
            for (let index = 0; index < region.tiles.length; index++) {
                const tile = region.tiles[index];
                const x = tile.x * TILE_SIZE;
                const z = tile.z * TILE_SIZE;
                const ready = this.terrain.has(tile);
                let range = this.range(tile, !ready);
                if (!Number.isFinite(range.maximum)) range = this.range(tile, false);
                if (!Number.isFinite(range.maximum)) continue;
                if (!visibleTile(x, z, range.minimum - (ready ? 0 : RELIEF_CULL_PADDING), range.maximum,
                    orientation, camera, view, MODEL_MARGIN)) continue;
                // The padded surface range only rejects cheaply. Build by the same exact range the mesh is
                // drawn by; otherwise a mesh at the view's edge goes undrawn, is trimmed over the memory
                // budget and is built again on the next frame, without end.
                if (!ready && hasProfile(tile)) {
                    const exact = this.range(tile, false);
                    if (Number.isFinite(exact.maximum)) {
                        range = exact;
                        if (!visibleTile(x, z, range.minimum, range.maximum, orientation, camera, view, MODEL_MARGIN)) continue;
                    }
                }
                if (!hasProfile(tile)) {
                    surfaceOnly.push(index);
                    continue;
                }
                const distance = refine ? projectedDistance(x + TILE_SIZE / 2, (range.minimum + range.maximum) / 2,
                    z + TILE_SIZE / 2, orientation, camera, view, focus) : 0;
                const inView = visibleTile(x, z, range.minimum, range.maximum, orientation, camera, view);
                detailed.push({ index, x, z, distance, inView });
            }
            if (refine) detailed.sort((a, b) => Number(b.inView) - Number(a.inView) || a.distance - b.distance);
            const stillCold = refine && detailed.some(({ index }) => {
                const cached = this.terrain.get(region.tiles[index]);
                return !cached || cached.table !== this.materialVersion;
            });
            const resident = this.retainedSurface(id, region);
            const batched = surfaceOnly.length ? this.surfaceBatch(id, region, step, deadline) : null;
            if (surfaceOnly.length && !batched) deferred = true;
            const proxy = batched ?? resident?.mesh ?? (stillCold ? this.surfaceBatch(id, region, 4, deadline) : null);
            const pending = [];
            for (const { index, x, z } of detailed) {
                const tile = region.tiles[index];
                const neighbors = region.edges.slice(index * TILE_NEIGHBORS.length, (index + 1) * TILE_NEIGHBORS.length);
                let mesh = this.fullTerrainMesh(tile, neighbors, deadline);
                if (!mesh) {
                    deferred = true;
                    // A changed neighbor only affects the old mesh's edges. Keep its terrain while rebuilding those faces.
                    const cached = this.terrain.get(tile);
                    if (cached && this.canUseTextureLayers(cached.table)) mesh = cached.mesh;
                }
                if (!mesh) {
                    pending.push(index);
                    continue;
                }
                const offset = [x - camera.x, -camera.y, z - camera.z];
                opaque.push({ mesh, translation: offset, ids: [region.ids[index]] });
                if (mesh.water) water.push({ mesh: mesh.water, translation: offset, ids: [region.ids[index]] });
                covered.add(region.ids[index]);
            }
            if (proxy && (surfaceOnly.length || pending.length)) {
                drawSurfaceChunks(opaque, covered, proxy, region, translation, surfaceOnly.concat(pending).sort((a, b) => a - b),
                    !!batched || this.canUseTextureLayers(resident?.table));
            }
        }
        this.trimSurfaceBatches(opaque);
        return { opaque, water, covered, deferred };
    }

    fullTerrainMesh(tile, neighbors, deadline) {
        const entry = this.terrain.get(tile);
        const sameEdges = entry && neighbors.every((neighbor, index) => neighbor === entry.neighbors[index]);
        if (sameEdges && entry.table === this.materialVersion) return entry.mesh;
        if (!sameEdges && performance.now() >= deadline) return null;
        const stillWaterLayer = this.waterLayer ?? -1;
        const models = this.modelsForPalette(tile.relief?.palette);
        const neighborModels = neighbors.map(neighbor => this.modelsForPalette(neighbor?.relief?.palette));
        return this.cachedMesh(this.terrain, tile, tile.relief?.palette ?? tile.palette,
            layers => terrainVertices(tile, neighbors, layers, models, neighborModels, stillWaterLayer),
            neighbors, [models, ...neighborModels, stillWaterLayer], deadline);
    }

    drawShips(ships, camera) {
        const active = new Set();
        for (const ship of ships) {
            if (!finitePoint(ship.position)) continue;
            let mesh = this.fallback;
            const faces = ship.faces?.length ? ship.faces : null;
            const details = ship.details?.length ? ship.details : null;
            const geometry = faces ?? details ?? ship.blocks;
            if (geometry?.length) {
                active.add(geometry);
                const models = details ? this.modelsForPalette(ship.palette) : NO_MODELS;
                const silhouette = faces || details
                    ? this.cachedMesh(this.shapes, geometry, ship.palette,
                        layers => modelVertices(faces ?? [], layers, details, models, ship.palette), null, [details, models])
                    : this.cachedMesh(this.shapes, geometry, null, () => shapeVertices(geometry));
                if (silhouette.count || silhouette.batches.length
                    || details?.some(([, , , material]) => models[material]?.length === 0)) mesh = silhouette;
            }
            this.draw(mesh, position(ship.position, camera), rotation(ship.orientation));
        }
        for (const [geometry, entry] of this.shapes) {
            if (active.has(geometry)) continue;
            this.deleteMesh(entry.mesh);
            this.shapes.delete(geometry);
        }
    }

    dispose() {
        const gl = this.gl;
        for (const { mesh } of this.terrain.values()) this.deleteMesh(mesh);
        for (const { mesh } of this.shapes.values()) this.deleteMesh(mesh);
        this.terrain.clear();
        this.terrainBytes = 0;
        this.shapes.clear();
        for (const entry of this.surfaceBatches.values()) this.removeSurfaceBatch(entry);
        this.surfaceBatches.clear();
        this.clearArchiveMesh(this.archive);
        this.clearArchiveMesh(this.archivePreview);
        this.clearArchiveBatches(this.archive);
        this.clearArchiveBatches(this.archivePreview);
        this.archive = {};
        this.archivePreview = {};
        this.deleteMesh(this.fallback);
        gl.deleteBuffer(this.translucent);
        gl.deleteTexture(this.texture);
        gl.deleteVertexArray(this.translucentVao);
        gl.deleteProgram(this.program);
    }
}
