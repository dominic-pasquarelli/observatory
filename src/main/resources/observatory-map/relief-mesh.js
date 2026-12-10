/**
 * Pure relief mesh builders, shared by the page (relief.js) and the mesh worker (relief-worker.js).
 *
 * Inputs are decoded tile data (protocol.js) and per-palette texture layer indices; outputs are
 * interleaved Float32Array vertices (VERTEX_SIZE floats each). Nothing here touches the DOM, WebGL,
 * timers or the material table, so the same functions run in a page, a Worker or Node, and a mesh
 * built in a worker is identical, float for float, to one built on the page.
 */

export const TILE_SIZE = 16;
export const VOID_HEIGHT = -32768;
export const ARCHIVE_GRID = 4;
const ARCHIVE_SHADE = .88;
const MAX_SHAPE_BLOCKS = 1024;
const MAX_SHAPE_FACES = 8192;
const MAX_TERRAIN_FACES = 4096;
const MAX_CRAFT_DETAIL_TRIANGLES = 40000;
const MAX_INSTANCED_TRIANGLES = 49152;
const MODEL_VERTEX_SIZE = 5;
const MODEL_TRIANGLE_SIZE = 17;
export const TILE_NEIGHBORS = [[-1, 0], [1, 0], [0, -1], [0, 1]];
export const FACE_NEIGHBORS = [[0, 1, 0], [0, -1, 0], [-1, 0, 0], [1, 0, 0], [0, 0, -1], [0, 0, 1]];
const FACE_SHADE = [1.05, .46, .72, .56, .66, .82];
export const QUAD_INDICES = [0, 1, 2, 0, 2, 3];
export const NO_MATERIALS = new Int16Array();
export const NO_MODELS = [];
const NEUTRAL_MODEL_COLOR = [136, 136, 136];
const TEXTURED_MODEL_COLOR = [1, 1, 1];
const WATER_COLOR = [63 / 255, 118 / 255, 228 / 255];
const WATER_OPACITY = .62;
// Water grows more opaque with depth: a block-deep shallow keeps WATER_OPACITY, and each further
// WATER_DEPTH_FALLOFF blocks lets through about a third as much of the floor.
const WATER_DEPTH_FALLOFF = 4;
export const VERTEX_SIZE = 11;

export function clamp(value, minimum, maximum) {
    return Math.min(maximum, Math.max(minimum, value));
}

export function color(red, green, blue, shade = 1) {
    return [clamp(red * shade / 255, 0, 1), clamp(green * shade / 255, 0, 1), clamp(blue * shade / 255, 0, 1)];
}

/**
 * A growable Float32Array of interleaved vertices. Meshing writes straight into it, and the GPU
 * upload takes a view of it, so building a mesh allocates no per-vertex arrays or objects.
 * `length` counts floats, like the plain arrays it replaces.
 */
export class VertexWriter {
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

export function face(vertices, x0, y0, z0, x1, y1, z1, side, light, dark = light, layer = -1, shade = 1,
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

export function tileId(x, z) {
    return x + "/" + z;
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

/**
 * An archive entry's samples at `grid` per chunk side: averaged heights and colours. With a
 * texture palette (terrain-detail.js `TextureColors`), `colors` are texture-matched top colours
 * and `sides` the matching side colours; without one, `colors` are the map colours and `sides` is
 * null. Samples are cached on the entry for the palette they were made with.
 */
export function archiveSamples(entry, grid, palette = null) {
    const revision = palette?.revision ?? 0;
    if (entry.revision !== revision) {
        entry.revision = revision;
        entry.samples = new Map();
    }
    const cached = entry.samples.get(grid);
    if (cached) return cached;
    const { tile } = entry;
    let source = null;
    if (palette) {
        source = entry.samples.get("recolored");
        if (!source) {
            source = palette.recolor(tile.colors);
            entry.samples.set("recolored", source);
        }
    } else if (grid === ARCHIVE_GRID) {
        entry.samples.set(grid, tile);
        return tile;
    }
    const stride = ARCHIVE_GRID / grid;
    const heights = new Int16Array(grid * grid).fill(VOID_HEIGHT);
    const colors = new Uint8Array(grid * grid * 3);
    const sides = source ? new Uint8Array(grid * grid * 3) : null;
    const tops = source ? source.tops : tile.colors;
    for (let z = 0; z < grid; z++) for (let x = 0; x < grid; x++) {
        let total = 0, count = 0;
        const top = [0, 0, 0], side = [0, 0, 0];
        for (let dz = 0; dz < stride; dz++) for (let dx = 0; dx < stride; dx++) {
            const index = (z * stride + dz) * ARCHIVE_GRID + x * stride + dx;
            if (tile.heights[index] === VOID_HEIGHT) continue;
            total += tile.heights[index];
            for (let channel = 0; channel < 3; channel++) {
                top[channel] += tops[index * 3 + channel];
                if (sides) side[channel] += source.sides[index * 3 + channel];
            }
            count++;
        }
        if (!count) continue;
        const index = z * grid + x;
        heights[index] = Math.round(total / count);
        for (let channel = 0; channel < 3; channel++) {
            colors[index * 3 + channel] = Math.round(top[channel] / count);
            if (sides) sides[index * 3 + channel] = Math.round(side[channel] / count);
        }
    }
    const sampled = { heights, colors, sides };
    entry.samples.set(grid, sampled);
    return sampled;
}

/**
 * The archive tiles of `regions` that live terrain does not draw, each with its samples at `grid`
 * and the sampled heights of its four neighbors (null where absent or drawn live).
 */
export function archiveCells(regions, index, live, grid, span, palette = null) {
    const cells = [];
    for (const region of regions) for (const entry of region.tiles) {
        if (live.has(entry.id)) continue;
        const { heights, colors, sides } = archiveSamples(entry, grid, palette);
        const { x, z } = entry.tile;
        const neighbors = TILE_NEIGHBORS.map(([dx, dz]) => {
            const id = tileId(x + dx * span, z + dz * span);
            const adjacent = index.tiles.get(id);
            return adjacent && !live.has(id) ? archiveSamples(adjacent, grid, palette).heights : null;
        });
        cells.push({ x, z, heights, colors, sides, neighbors });
    }
    return cells;
}

/**
 * Meshes `archiveCells` output relative to the block origin (originX, originZ). Cells with
 * texture-matched colours (`sides` set) are lit like textured detail; map colours are darkened.
 */
export function archiveCellVertices(cells, grid, originX, originZ, span) {
    const vertices = new VertexWriter();
    const size = TILE_SIZE * span / grid;
    for (const { x, z, heights, colors, sides: sideColors, neighbors } of cells) {
        const x0 = x * TILE_SIZE - originX;
        const z0 = z * TILE_SIZE - originZ;
        const shade = sideColors ? 1 : ARCHIVE_SHADE;
        const walls = sideColors ?? colors;
        mergeTops(grid, i => heights[i] !== VOID_HEIGHT,
            (a, b) => heights[a] === heights[b] && sameColor(colors, a, b),
            (i, left, back, right, front) => face(vertices, x0 + left * size, heights[i], z0 + back * size,
                x0 + right * size, heights[i], z0 + front * size, 0,
                color(colors[i * 3], colors[i * 3 + 1], colors[i * 3 + 2], shade)));
        for (let cell = 0; cell < heights.length; cell++) {
            const top = heights[cell];
            if (top === VOID_HEIGHT) continue;
            const ix = cell % grid;
            const iz = Math.floor(cell / grid);
            const left = x0 + ix * size;
            const back = z0 + iz * size;
            const red = walls[cell * 3], green = walls[cell * 3 + 1], blue = walls[cell * 3 + 2];
            for (let side = 0; side < TILE_NEIGHBORS.length; side++) {
                const [dx, dz] = TILE_NEIGHBORS[side];
                const nx = ix + dx, nz = iz + dz;
                const inside = nx >= 0 && nx < grid && nz >= 0 && nz < grid;
                const adjacent = (inside ? heights : neighbors[side])?.[((nz + grid) % grid) * grid + (nx + grid) % grid];
                // Keep the boundary shallow where terrain was not sampled or live detail takes over.
                const bottom = adjacent == null || adjacent === VOID_HEIGHT ? top - Math.min(size, ARCHIVE_GRID) : adjacent;
                if (bottom >= top) continue;
                face(vertices, left, bottom, back, left + size, top, back + size, side + 2,
                    color(red, green, blue, FACE_SHADE[side + 2] * shade));
            }
        }
    }
    return vertices;
}

export function archiveVertices(regions, index, live, grid, originX, originZ, span, palette = null) {
    return archiveCellVertices(archiveCells(regions, index, live, grid, span, palette), grid, originX, originZ, span);
}

export function materialLayer(layers, paletteIndex, side) {
    return layers[paletteIndex * FACE_NEIGHBORS.length + side] ?? -1;
}

export function surfaceSample(tile, step) {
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

export function surfaceVertices(tile, neighbors, layers, step = 1, vertices = new VertexWriter(), offsetX = 0, offsetZ = 0) {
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

export function appendModel(vertices, model, x, y, z, rgb) {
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

/**
 * The opacity of a water surface over `depth` blocks of water. Shallow water shows the floor;
 * deep water reads as water, as it does on the block surfaces and the overview, which have no floor.
 */
export function waterOpacity(depth) {
    return 1 - (1 - WATER_OPACITY) * Math.exp(-Math.max(0, depth - 1) / WATER_DEPTH_FALLOFF);
}

function waterFace(vertices, side, x, bottom, z, top, stillWaterLayer, alpha = WATER_OPACITY) {
    const shade = side === 0 ? 1 : FACE_SHADE[side];
    const tint = WATER_COLOR.map(channel => channel * shade);
    face(vertices, x, bottom, z, x + 1, top, z + 1, side,
        tint, undefined, stillWaterLayer, shade, shade, alpha);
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
                    // A profile that ends in water is at least as deep as it reaches.
                    let floor = depth;
                    while (floor + 1 < column.length && wet[column[floor + 1]]) floor++;
                    waterFace(water, 0, x, y, z, y + 1, stillWaterLayer, waterOpacity(floor - depth + 1));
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

export function terrainVertices(tile, neighbors, layers, models, neighborModels, stillWaterLayer) {
    if (!tile.relief) return surfaceVertices(tile, neighbors, layers);
    const instances = new ModelInstances(tile.relief.palette);
    const detailed = profileVertices(tile, neighbors, layers, models, neighborModels, instances, stillWaterLayer);
    if (detailed) return detailed;
    // Fall back for the whole tile so dense cavities or models do not leave missing columns.
    const cubes = models.length ? profileVertices(tile, neighbors, layers, NO_MODELS, NO_MODELS,
        undefined, stillWaterLayer) : null;
    return cubes ?? surfaceVertices(tile, neighbors, NO_MATERIALS);
}

export function shapeVertices(rows) {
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

export function modelVertices(rows, layers, details, models, palette) {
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

export function fallbackVertices() {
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

/**
 * Meshes a surface region's sampled tiles into one buffer, each tile offset (block units) within
 * the region. `edges` holds four sampled neighbors per tile. Returns the vertices and, per tile,
 * its `[first, count]` vertex range so completed relief can replace single chunks of the batch.
 */
export function surfaceRegionVertices(samples, edges, layers, step, offsets) {
    const vertices = new VertexWriter(4096 * VERTEX_SIZE);
    const ranges = [];
    for (let index = 0; index < samples.length; index++) {
        const neighbors = edges.slice(index * TILE_NEIGHBORS.length, (index + 1) * TILE_NEIGHBORS.length);
        const first = vertices.length / VERTEX_SIZE;
        surfaceVertices(samples[index], neighbors, layers[index], step, vertices, offsets[index * 2], offsets[index * 2 + 1]);
        ranges.push([first, vertices.length / VERTEX_SIZE - first]);
    }
    return { vertices, ranges };
}

/**
 * A builder's result as GPU-ready typed arrays: `vertices`, `water` (or null), instanced model
 * batches `{ vertices, offsets, cullBackFaces }` and, for a surface batch, per-chunk `ranges`.
 */
export function meshData(built, ranges = null) {
    const vertices = built.vertices ?? built;
    const instances = [];
    for (const { model, rgb, offsets, cullBackFaces } of built.instances ?? []) {
        const modelVertices = new VertexWriter();
        appendModel(modelVertices, model, 0, 0, 0, rgb);
        instances.push({ vertices: modelVertices.array(), offsets: new Float32Array(offsets), cullBackFaces });
    }
    return { vertices: vertices.array(), water: built.water?.length ? built.water.array() : null, instances, ranges };
}

/** The buffers of `meshData` output, to transfer rather than copy. */
export function meshTransfers(data) {
    const buffers = new Set([data.vertices.buffer]);
    if (data.water) buffers.add(data.water.buffer);
    for (const batch of data.instances) buffers.add(batch.vertices.buffer).add(batch.offsets.buffer);
    return [...buffers];
}

// Worker jobs carry only the typed arrays a builder reads, never decoded tile objects: those hold
// lazy getters and encoded sources that would be decoded or copied in full by postMessage.
const packedProfiles = new WeakMap();
const modelFlags = new WeakMap();
const surfaceInputs = new WeakMap();

/** A relief profile with its column runs end to end in one array. Shared by every job it is part of. */
function packProfile(relief) {
    let packed = packedProfiles.get(relief);
    if (packed) return packed;
    const { palette, colors, tops, columns } = relief;
    const depths = new Uint8Array(columns.length);
    let total = 0;
    for (let index = 0; index < columns.length; index++) total += depths[index] = columns[index]?.length ?? 0;
    const cells = new Uint16Array(total);
    for (let index = 0, offset = 0; index < columns.length; offset += depths[index++]) {
        if (depths[index]) cells.set(columns[index], offset);
    }
    packed = { palette, colors, tops, depths, cells };
    packedProfiles.set(relief, packed);
    return packed;
}

function unpackProfile({ palette, colors, tops, depths, cells }) {
    const columns = new Array(depths.length).fill(null);
    for (let index = 0, offset = 0; index < depths.length; offset += depths[index++]) {
        if (depths[index]) columns[index] = cells.subarray(offset, offset + depths[index]);
    }
    return { palette, colors, tops, columns };
}

function terrainTile(tile) {
    const relief = tile.relief;
    return { heights: tile.heights, colors: tile.colors, materialIndices: tile.materialIndices,
        relief: relief ? packProfile(relief) : null };
}

function unpackTerrainTile(packed) {
    return { ...packed, relief: packed.relief && unpackProfile(packed.relief) };
}

const packedEdges = new WeakMap();

/**
 * The column indices of a neighbouring chunk that border the chunk being meshed, for each side in
 * TILE_NEIGHBORS order. The builders read nothing else of a neighbour but its palette.
 */
const EDGE_INDICES = TILE_NEIGHBORS.map(([dx, dz]) => Int16Array.from({ length: TILE_SIZE }, (_, along) => {
    // A neighbour to the west (dx = -1) faces with its east column, and so on.
    const x = dx < 0 ? TILE_SIZE - 1 : dx > 0 ? 0 : along;
    const z = dz < 0 ? TILE_SIZE - 1 : dz > 0 ? 0 : along;
    return z * TILE_SIZE + x;
}));

/** The strip of a neighbouring chunk that faces the chunk on `side`, packed once per chunk and side. */
function neighborEdge(tile, side) {
    if (!tile) return null;
    let sides = packedEdges.get(tile);
    if (!sides) packedEdges.set(tile, sides = []);
    if (sides[side]) return sides[side];
    const indices = EDGE_INDICES[side];
    const heights = new Int16Array(TILE_SIZE);
    for (let along = 0; along < TILE_SIZE; along++) heights[along] = tile.heights[indices[along]];
    const relief = tile.relief;
    let edge = null;
    if (relief) {
        const tops = new Int16Array(TILE_SIZE), depths = new Uint8Array(TILE_SIZE);
        let total = 0;
        for (let along = 0; along < TILE_SIZE; along++) {
            tops[along] = relief.tops[indices[along]];
            total += depths[along] = relief.columns[indices[along]]?.length ?? 0;
        }
        const cells = new Uint16Array(total);
        for (let along = 0, offset = 0; along < TILE_SIZE; along++) {
            const column = relief.columns[indices[along]];
            for (let depth = 0; depth < depths[along]; depth++) cells[offset++] = column[depth];
        }
        edge = { palette: relief.palette, tops, depths, cells };
    }
    return sides[side] = { side, heights, relief: edge };
}

/** A neighbour with only its facing strip filled in, the rest empty: enough for the builders, which read no further. */
function unpackNeighbor(packed) {
    if (!packed) return null;
    const indices = EDGE_INDICES[packed.side];
    const heights = new Int16Array(TILE_SIZE * TILE_SIZE).fill(VOID_HEIGHT);
    indices.forEach((index, along) => { heights[index] = packed.heights[along]; });
    if (!packed.relief) return { heights, relief: null };
    const { palette, tops: edgeTops, depths, cells } = packed.relief;
    const tops = new Int16Array(TILE_SIZE * TILE_SIZE);
    const columns = new Array(TILE_SIZE * TILE_SIZE).fill(null);
    for (let along = 0, offset = 0; along < indices.length; offset += depths[along++]) {
        tops[indices[along]] = edgeTops[along];
        if (depths[along]) columns[indices[along]] = cells.subarray(offset, offset + depths[along]);
    }
    return { heights, relief: { palette, tops, columns } };
}

/** Neighbor models only matter by presence: whether a cell lets an adjoining face show. */
function presentModels(models) {
    if (!models.length) return null;
    let flags = modelFlags.get(models);
    if (!flags) {
        flags = Uint8Array.from(models, model => model ? 1 : 0);
        modelFlags.set(models, flags);
    }
    return flags;
}

function surfaceInput(sample) {
    if (!sample) return null;
    let input = surfaceInputs.get(sample);
    if (!input) {
        input = { heights: sample.heights, colors: sample.colors, materialIndices: sample.materialIndices };
        surfaceInputs.set(sample, input);
    }
    return input;
}

/** A worker job for `terrainVertices` with the same arguments. */
export function terrainJob(tile, neighbors, layers, models, neighborModels, stillWaterLayer) {
    return { kind: "terrain", tile: terrainTile(tile), neighbors: neighbors.map(neighborEdge),
        layers, models, neighborModels: neighborModels.map(presentModels), stillWaterLayer };
}

/** A worker job for `surfaceRegionVertices` with the same arguments. */
export function surfaceJob(samples, edges, layers, step, offsets) {
    return { kind: "surface", samples: samples.map(surfaceInput), edges: edges.map(surfaceInput), layers, step, offsets };
}

/** A worker job for `archiveCellVertices` with the same arguments. */
export function archiveJob(cells, grid, originX, originZ, span) {
    return { kind: "archive", cells, grid, originX, originZ, span };
}

function buildJob(job) {
    switch (job.kind) {
        case "terrain":
            return meshData(terrainVertices(unpackTerrainTile(job.tile), job.neighbors.map(unpackNeighbor), job.layers,
                job.models, job.neighborModels.map(flags => flags ?? NO_MODELS), job.stillWaterLayer));
        case "surface": {
            const { vertices, ranges } = surfaceRegionVertices(job.samples, job.edges, job.layers, job.step, job.offsets);
            return meshData(vertices, ranges);
        }
        case "archive":
            return meshData(archiveCellVertices(job.cells, job.grid, job.originX, job.originZ, job.span));
        default:
            throw new Error("Unknown relief mesh job: " + job.kind);
    }
}

/** A writer's array in a buffer of its own size, so a transfer hands the page no unused capacity to collect. */
function fitted(array) {
    return array && array.byteLength < array.buffer.byteLength ? array.slice() : array;
}

/** Builds a job (after structured cloning) into `meshData` output with exactly sized buffers. */
export function runMeshJob(job) {
    const data = buildJob(job);
    return { ...data, vertices: fitted(data.vertices), water: fitted(data.water),
        instances: data.instances.map(batch => ({ ...batch, vertices: fitted(batch.vertices) })) };
}
