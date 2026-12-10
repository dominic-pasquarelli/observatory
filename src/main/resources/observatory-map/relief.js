import {
    ARCHIVE_GRID, FACE_NEIGHBORS, NO_MATERIALS, NO_MODELS, QUAD_INDICES, TILE_NEIGHBORS, TILE_SIZE, VERTEX_SIZE, VOID_HEIGHT,
    VertexWriter, archiveCells, archiveJob, archiveVertices, clamp, fallbackVertices, meshData,
    modelVertices, shapeVertices, surfaceJob, surfaceRegionVertices, surfaceSample, terrainJob, terrainVertices, tileId
} from "./relief-mesh.js";
import { MeshJobs } from "./relief-jobs.js";
import { Reveals, detailHoldMillis, fadeAlpha, seamOpacity, seamWidth } from "./terrain-detail.js";

// Blocks by which the overview is drawn farther from the camera, so detail blending over it wins.
const ARCHIVE_DEPTH_BIAS = 16;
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
// Without mesh workers, deferred terrain meshing may take this much of a frame while the camera
// moves, and more of a frame that repeats the last camera, where a longer frame shows no motion to stutter.
const TERRAIN_BUILD_MILLIS = 6;
const SETTLED_BUILD_MILLIS = 10;
const ARCHIVE_BUILD_MILLIS = 4;
// Worker jobs that fill gaps in the view go before those that refine terrain already covered.
const COVERAGE_PRIORITY = 0;
const REFINEMENT_PRIORITY = 1;
const RELIEF_CULL_PADDING = 32;
const NO_LIVE_TILES = new Map();
const MODEL_MARGIN = 8;
const MAX_TEXTURE_LAYERS = 2048;
const TEXTURE_LEVELS = 5;
const IDENTITY = [0, 0, 0, 1];
const TRAIL_COLOR = [.49, .95, .81];
const SHADOW_COLOR = [.025, .052, .061];
const WATER_KEY = "minecraft:water[level=0]";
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

function vertexArray(vertices) {
    return vertices instanceof VertexWriter ? vertices.array() : vertices instanceof Float32Array ? vertices
        : new Float32Array(vertices);
}

function sameList(a, b) {
    return a === b || !!a && !!b && a.length === b.length && a.every((value, index) => value === b[index]);
}

function quad(vertices, corners, light, alpha = 1, dark = light) {
    for (let k = 0; k < QUAD_INDICES.length; k++) {
        const index = QUAD_INDICES[k];
        const corner = corners[index];
        const tint = index < 2 ? dark : light;
        vertices.vertex(corner[0], corner[1], corner[2], tint[0], tint[1], tint[2], alpha, 0, 0, -1, 1);
    }
}

function tileHeight(tile, x, z) {
    return tile?.heights[z * TILE_SIZE + x] ?? VOID_HEIGHT;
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

/** The mesh job key of an overview (`archive`) or preview region batch. */
function archiveJobKey(layer, archive, region) {
    return (layer === archive ? "archive/" : "preview/") + region.id;
}

/** Whether an archive region batch was built from the inputs `signature` describes. */
function sameArchiveBatch(entry, { grid, revision, region, neighbors, hidden }) {
    return entry.grid === grid && entry.revision === revision && entry.region === region
        && sameList(neighbors, entry.neighbors) && hidden.every((candidate, i) => sameSet(candidate, entry.hidden[i]));
}

/**
 * Overview samples per chunk side for a view showing `count` overview chunks: the finest of 4, 2
 * or 1 whose cells stay at least a pixel wide and fit within `budget` cells in total.
 */
export function archiveGrid(count, scale, span, previous = null, budget = MAX_ARCHIVE_CELLS) {
    let grid = previous ?? ARCHIVE_GRID;
    const pixels = scale * TILE_SIZE * span;
    // A small hysteresis band avoids rebuilding regions when the wheel or view edge straddles a tier.
    while (grid > 1 && (count * grid * grid > budget || pixels < grid * (previous ? .84 : 1))) grid /= 2;
    while (previous && grid < ARCHIVE_GRID && count * (grid * 2) ** 2 <= budget * .92
        && pixels >= grid * 2 * 1.16) grid *= 2;
    return grid;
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
        // When each detailed chunk replaced the overview on screen, and the blend at the edge of
        // detailed coverage. The previous frame's view tells what was on screen.
        this.reveals = new Reveals();
        this.previousFrame = null;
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
        // Chunks whose relief profile this renderer has decoded (protocol.js keeps the decoded profile).
        this.decoded = new WeakSet();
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
        // Terrain meshes are built by module workers where they start, otherwise on the page. A
        // worker reports each finished mesh through the latest pass's `refine` callback.
        this.refineMeshes = null;
        this.background = false;
        this.jobs = new MeshJobs({ notify: () => this.refineMeshes?.() });
    }

    /**
     * Uploads `meshData` output, or a bare vertex writer or array. `readyAt` records when the mesh
     * became drawable (performance.now()), for example to fade in terrain that has just arrived.
     */
    createMesh(data, positions = null) {
        const gl = this.gl;
        const vertices = data.vertices ?? data;
        const mesh = { buffer: null, vao: null, count: vertices.length / VERTEX_SIZE, batches: [], drawGeneration: 0,
            bytes: vertices.length * Float32Array.BYTES_PER_ELEMENT, readyAt: performance.now() };
        if (data.ranges) mesh.ranges = data.ranges;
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
            for (const { vertices: modelVertices, offsets, cullBackFaces } of data.instances ?? []) {
                const positions = gl.createBuffer();
                if (!positions) throw new Error("Could not allocate map relief instances");
                const batch = { positions, instances: offsets.length / 3, cullBackFaces, mesh: null };
                mesh.batches.push(batch);
                gl.bindBuffer(gl.ARRAY_BUFFER, positions);
                gl.bufferData(gl.ARRAY_BUFFER, offsets, gl.STATIC_DRAW);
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

    /**
     * The mesh cached for `key` while its inputs are unchanged. Otherwise `build(layers)` returns
     * `meshData` for a new one. During a background pass with a `job(layers)`, a mesh worker builds
     * it instead: this returns null until the mesh is ready and stored. Without one, this builds on
     * the page, or returns null once `deadline` has passed.
     */
    cachedMesh(cache, key, palette, build, neighbors = null, models = NO_MODELS, deadline = Infinity, job = null,
        priority = REFINEMENT_PRIORITY) {
        const entry = cache.get(key);
        const sameEdges = entry && (!neighbors || sameList(neighbors, entry.neighbors));
        const sameModels = entry && sameList(models, entry.models);
        if (sameEdges && sameModels && entry.table === this.materialVersion && entry.palette === palette) return entry.mesh;
        const background = this.background && !!job;
        const pending = background ? this.jobs.find(key) : null;
        const samePending = pending && (!neighbors || sameList(neighbors, pending.signature.neighbors))
            && sameList(models, pending.signature.models);
        // The same request is still building.
        if (samePending && pending.signature.table === this.materialVersion && pending.signature.palette === palette) {
            this.jobs.want(pending, priority);
            return null;
        }
        const layers = this.layersForPalette(palette);
        // Asset refreshes replace the whole texture table. A mesh only changes if its layer IDs do.
        if (sameEdges && sameModels && sameList(layers, entry.layers)) {
            entry.table = this.materialVersion;
            entry.palette = palette;
            return entry.mesh;
        }
        const signature = { neighbors, layers, models, table: this.materialVersion, palette };
        if (background) {
            if (samePending && sameList(layers, pending.signature.layers)) {
                Object.assign(pending.signature, { table: this.materialVersion, palette });
                this.jobs.want(pending, priority);
            } else {
                this.jobs.request(key, signature, priority, () => job(layers),
                    data => this.storeMesh(cache, key, this.createMesh(data), signature));
            }
            return null;
        }
        if (performance.now() >= deadline) return null;
        return this.storeMesh(cache, key, this.createMesh(build(layers)), signature);
    }

    storeMesh(cache, key, mesh, signature) {
        const entry = cache.get(key);
        if (cache === this.terrain) this.terrainBytes += mesh.bytes - (entry?.mesh.bytes ?? 0);
        if (entry) this.deleteMesh(entry.mesh);
        cache.set(key, { mesh, ...signature, readyAt: mesh.readyAt });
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
    /**
     * Draws a frame. `palette` (terrain-detail.js `TextureColors`) gives the overview texture-matched
     * colours, and `archiveCells` bounds the overview cells drawn at once. After the call, `coverage`
     * tells how much of the visible overview is drawn and how much still waits for its current resolution.
     */
    render({ tiles, archiveTiles, archivePreview, archivePreviewSize = 1, ships = [], trail = [],
        camera, view, materials = null, surfaceStep = 1, fullRelief = surfaceStep === 1, refine = null, focus = null,
        settled = false, fadeMillis = 0, animate = null, savedDetail = null, palette = null,
        archiveCells: cellBudget = MAX_ARCHIVE_CELLS }) {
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

        // A pass that can be refined later asks the mesh workers for what it misses; one without
        // `refine` builds everything it draws on the page.
        this.refineMeshes = refine;
        this.background = !!refine && this.jobs.available;
        if (this.background) this.jobs.begin();
        const byLocation = this.indexTerrain(tiles);
        const terrain = this.prepareTerrain(byLocation, orientation, camera, view, surfaceStep, fullRelief, refine, focus,
            settled ? SETTLED_BUILD_MILLIS : TERRAIN_BUILD_MILLIS, fadeMillis);
        // A worker mesh can be ready frames after its data, so a chunk fades from when it is first drawn.
        this.reveals.update(terrain.covered, id => this.wasVisible(id, byLocation), now);
        // Detail still fading in, or at the edge of its coverage, blends over the overview kept under it.
        const seams = this.seamOpacity(byLocation, archiveTiles, archivePreview, archivePreviewSize, savedDetail,
            seamWidth(camera.scale));
        const blended = blendTerrain(terrain, id => Math.min(this.reveals.alpha(id, now, fadeMillis), seams.get(id) ?? 1));
        const archiveWork = refine ? { deadline: performance.now() + ARCHIVE_BUILD_MILLIS, deferred: false } : null;
        this.palette = palette;
        this.cellBudget = cellBudget;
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
        this.coverage = { ...(this.archive.coverage ?? { regions: 0, missing: 0, stale: 0 }), terrain: !terrain.deferred,
            at: now };
        if (this.background) this.jobs.end();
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
        // Full relief fading in over the surface it replaces.
        for (const { mesh, translation, alpha } of terrain.crossfade) this.draw(mesh, translation, IDENTITY, 0, mesh.count, true, alpha);
        gl.depthMask(false);
        for (const { mesh, translation, ids, alpha = 1 } of terrain.water) {
            this.draw(mesh, translation, IDENTITY, 0, mesh.count, true, alpha * this.reveals.alpha(ids[0], now, fadeMillis));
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
        // Page meshing continues in the next frame. Workers call refine() again as their meshes
        // arrive, so waiting for them needs no frames: refine(false) only reports that terrain is building.
        if (terrain.deferred || archiveWork?.deferred) refine?.(!(this.background && this.jobs.pending));
        // A fade needs frames of its own while it runs, and none once it has finished.
        const archiveFading = this.archive.reveals?.fading(now, fadeMillis);
        if (this.reveals.fading(now, fadeMillis) || archiveFading || terrain.fading) animate?.();
        this.previousFrame = { orientation, camera: { ...camera }, view: { ...view } };
    }

    /** Whether chunk `id` was on screen in the previous frame. */
    wasVisible(id, tiles) {
        const previous = this.previousFrame;
        if (!previous) return false;
        const slash = id.indexOf("/");
        const x = Number(id.slice(0, slash)) * TILE_SIZE, z = Number(id.slice(slash + 1)) * TILE_SIZE;
        const tile = tiles.get(id);
        const range = tile ? this.range(tile, true) : null;
        const minimum = Number.isFinite(range?.minimum) ? range.minimum : previous.camera.y - 32;
        const maximum = Number.isFinite(range?.maximum) ? range.maximum : previous.camera.y + 32;
        return visibleTile(x, z, minimum, maximum, previous.orientation, previous.camera, previous.view);
    }

    /** Blend weights at the edge of detailed coverage, recomputed when the terrain or overview changes. */
    seamOpacity(tiles, archiveTiles, preview, previewSize, saved, width) {
        const cached = this.seams;
        if (cached.tiles === tiles && cached.archive === archiveTiles && cached.preview === preview
            && cached.saved === saved && cached.width === width) return cached.opacity;
        // Only where saved detail goes on beyond what is drawn: the edge of the drawn detail, not of the data.
        const coarse = (x, z) => !!saved?.has(tileId(x, z)) && (!!archiveTiles?.has(tileId(x, z))
            || !!preview?.has(tileId(Math.floor(x / previewSize) * previewSize, Math.floor(z / previewSize) * previewSize)));
        this.seams = { tiles, archive: archiveTiles, preview, saved, width, opacity: seamOpacity(tiles, coarse, width) };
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
        layer.drawnKeys.clear();
        layer.bytes = 0;
        layer.shown = layer.target = null;
    }

    drawArchive(layer, source, live, orientation, camera, view, span, work = null, focus = null) {
        if (source !== layer.source || span !== layer.span) {
            const previous = span === layer.span ? layer.index : null;
            if (!previous) layer.grid = null;
            layer.source = source;
            layer.span = span;
            layer.index = source ? indexArchive(source, span, previous) : null;
        }
        const index = layer.index;
        if (!index?.tiles.size) {
            this.clearArchiveMesh(layer);
            this.clearArchiveBatches(layer);
            layer.coverage = null;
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
        if (!count) {
            layer.coverage = null;
            return false;
        }
        const grid = layer.grid = archiveGrid(count, camera.scale, span, layer.grid, this.cellBudget);
        const palette = this.palette;
        if (span === 1 && regions.length <= MAX_ARCHIVE_BATCHES) {
            this.clearArchiveMesh(layer);
            if (work) {
                const distances = new Map(regions.map(region => [region, projectedDistance((region.x + .5) * regionSize,
                    (region.minimum + region.maximum) / 2, (region.z + .5) * regionSize, orientation, camera, view, focus)]));
                regions.sort((a, b) => distances.get(a) - distances.get(b));
            }
            this.drawArchiveBatches(layer, regions, live, grid, camera, regionSize, work, palette);
            return true;
        }
        this.clearArchiveBatches(layer);
        layer.coverage = { regions: regions.length, missing: 0, stale: 0 };
        // Keep the very wide preview in a single draw, even when isolated regions
        // have only one sample each.
        const hidden = new Set();
        for (const id of live.keys()) if (index.tiles.has(id)) hidden.add(id);
        const saved = layer.mesh;
        if (!saved || saved.grid !== grid || saved.palette !== palette || regions.length !== saved.regions.length
            || regions.some((region, i) => region !== saved.regions[i])
            || !sameSet(hidden, saved.hidden)
            || index.regions.size !== regions.length && index !== saved.index) {
            this.clearArchiveMesh(layer);
            // Relative coordinates keep the batch aligned with neighboring live chunks at large world coordinates.
            const x = Math.floor(camera.x / TILE_SIZE) * TILE_SIZE;
            const z = Math.floor(camera.z / TILE_SIZE) * TILE_SIZE;
            const mesh = this.createMesh(archiveVertices(regions, index, hidden, grid, x, z, span, palette));
            layer.mesh = { grid, palette, regions, hidden, x, z, mesh, index };
        }
        const { mesh, x, z } = layer.mesh;
        this.draw(mesh, [x - camera.x, -camera.y, z - camera.z]);
        return !!mesh;
    }

    /**
     * Draws the visible overview regions as batches built at `grid` with `palette`: one generation.
     * A new generation (a zoom changes the grid, or the palette changes) replaces the one on screen
     * only once every visible region has it, so the view never shows regions at two resolutions or
     * in two palettes side by side. Until then each region keeps its batch from the generation on
     * screen, or the newer one where it has no other. `layer.coverage` reports the regions drawn
     * without any batch (`missing`) and those still waiting for the new generation (`stale`).
     */
    drawArchiveBatches(layer, regions, live, grid, camera, regionSize, work, palette = null) {
        // Overview regions fade in over the coarse preview when they are first drawn in view.
        layer.reveals ??= new Reveals();
        layer.reveals.begin();
        layer.regionSize = regionSize;
        if (!layer.batches) {
            layer.batches = new Map();
            layer.drawnKeys = new Map();
            layer.bytes = 0;
        }
        const { index, batches, drawnKeys } = layer;
        // A palette published while the view still swaps to an earlier one waits until that swap
        // completes, so a stream of newly learned colours cannot keep restarting it. A zoom that
        // changes the grid replaces the swap at once.
        const swapping = layer.target && layer.target.generation !== layer.shown;
        if (swapping && layer.target.grid === grid) palette = layer.target.palette;
        const revision = palette?.revision ?? 0;
        const generation = grid + "/" + revision;
        layer.target = { grid, palette, generation };
        const hiddenByRegion = new Map();
        for (const id of live.keys()) {
            const regionId = index.tiles.get(id)?.regionId;
            if (!regionId) continue;
            if (!hiddenByRegion.has(regionId)) hiddenByRegion.set(regionId, new Set());
            hiddenByRegion.get(regionId).add(id);
        }
        const plans = [];
        let complete = true;
        // Nearest first within each rank: regions with nothing to draw, then those still showing an
        // older generation, then batches of this generation that only need the detail beside them updated.
        const rank = region => batches.has(generation + "|" + region.id) ? 2
            : batches.has(layer.shown + "|" + region.id) || batches.has(drawnKeys.get(region.id)) ? 1 : 0;
        const ranks = new Map(regions.map(region => [region, rank(region)]));
        for (const region of [...regions].sort((a, b) => ranks.get(a) - ranks.get(b))) {
            const neighbors = TILE_NEIGHBORS.map(([x, z]) => index.regions.get(tileId(region.x + x, region.z + z)));
            const hidden = [region, ...neighbors].map(neighbor => hiddenByRegion.get(neighbor?.id));
            const x = region.x * regionSize;
            const z = region.z * regionSize;
            const key = generation + "|" + region.id;
            let entry = batches.get(key);
            const signature = { key, grid, revision, region, neighbors, hidden };
            if (!entry || !sameArchiveBatch(entry, signature)) {
                // A region batch is small, so the nearest ones build on the page within the frame's
                // budget even with workers, rather than queue behind detail meshing; the rest go to
                // the workers. A batch of this generation built before the region's tiles or
                // neighbours changed still shows it at the right resolution while its replacement is built.
                const pending = this.background ? this.jobs.find(archiveJobKey(layer, this.archive, region)) : null;
                const building = !!pending?.id && sameArchiveBatch(pending.signature, signature);
                if (building || work && performance.now() >= work.deadline) {
                    if (work) work.deferred = true;
                    if (this.background) this.requestArchiveBatch(layer, index, live, x, z, signature, palette,
                        entry ? REFINEMENT_PRIORITY : COVERAGE_PRIORITY);
                } else {
                    entry = this.storeArchiveBatch(layer, this.createMesh(archiveVertices([region], index, live, grid,
                        x, z, 1, palette)), signature);
                }
            }
            if (!entry) complete = false;
            plans.push({ region, x, z, entry });
        }
        if (complete || !layer.shown) layer.shown = generation;
        const shown = layer.shown;
        let missing = 0, stale = 0;
        for (const { region, x, z, entry } of plans) {
            const previous = shown === generation ? null : batches.get(shown + "|" + region.id);
            // A region new to the view since the shown generation keeps the last batch it drew
            // (from a swap a zoom replaced) rather than leave a hole.
            const drawn = previous ?? entry ?? batches.get(drawnKeys.get(region.id));
            if (entry) entry.wanted = this.drawGeneration;
            if (!drawn) {
                missing++;
                continue;
            }
            if (drawn !== entry || entry && !sameArchiveBatch(entry, { grid, revision, region,
                neighbors: entry.neighbors, hidden: entry.hidden })) stale++;
            drawn.wanted = this.drawGeneration;
            drawnKeys.set(region.id, drawn.key);
            batches.delete(drawn.key);
            batches.set(drawn.key, drawn);
            this.drawArchiveRegion(layer, region, drawn.mesh, [x - camera.x, -camera.y, z - camera.z]);
        }
        layer.reveals.end();
        layer.coverage = { regions: plans.length, missing, stale };
        // Evict least recently drawn batches, never one this frame drew or is waiting to swap in.
        for (const [key, entry] of batches) {
            if (batches.size <= MAX_ARCHIVE_BATCHES && layer.bytes <= MAX_ARCHIVE_BYTES) break;
            if (entry.wanted === this.drawGeneration) continue;
            layer.bytes -= entry.mesh.count * STRIDE;
            this.deleteMesh(entry.mesh);
            batches.delete(key);
        }
    }

    /** Draws one overview region, blended over the coarser preview while it fades in. */
    drawArchiveRegion(layer, region, mesh, translation) {
        const { now, millis } = this.fade;
        const size = layer.regionSize, previous = this.previousFrame;
        layer.reveals.show(region.id, () => !!previous && visibleTile(region.x * size, region.z * size, region.minimum,
            region.maximum, previous.orientation, previous.camera, previous.view, 0, size), now);
        const alpha = layer.reveals.alpha(region.id, now, millis);
        const gl = this.gl;
        if (alpha < 1) gl.enable(gl.BLEND);
        this.draw(mesh, translation, IDENTITY, 0, mesh.count, true, alpha);
        if (alpha < 1) gl.disable(gl.BLEND);
    }

    requestArchiveBatch(layer, index, live, x, z, signature, palette = null, priority = COVERAGE_PRIORITY) {
        const { grid, region } = signature;
        const key = archiveJobKey(layer, this.archive, region);
        const pending = this.jobs.find(key);
        if (pending && sameArchiveBatch(pending.signature, signature)) {
            this.jobs.want(pending, priority);
            return;
        }
        this.jobs.request(key, signature, priority,
            () => archiveJob(archiveCells([region], index, live, grid, 1, palette), grid, x, z, 1),
            data => this.storeArchiveBatch(layer, this.createMesh(data), signature));
    }

    /** Stores a region batch under its generation and region (`signature.key`), replacing any there. */
    storeArchiveBatch(layer, mesh, signature) {
        const id = signature.key;
        const entry = layer.batches.get(id);
        if (entry) {
            layer.bytes -= entry.mesh.count * STRIDE;
            this.deleteMesh(entry.mesh);
            layer.batches.delete(id);
        }
        layer.bytes += mesh.count * STRIDE;
        const stored = { mesh, ...signature, readyAt: mesh.readyAt, wanted: this.drawGeneration };
        layer.batches.set(id, stored);
        return stored;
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
        const pending = this.background ? this.jobs.find("surface/" + key) : null;
        const samePending = pending?.signature.surfaceKey === region.surfaceKey;
        // The same request is still building.
        if (samePending && pending.signature.table === this.materialVersion) {
            this.jobs.want(pending, COVERAGE_PRIORITY);
            return null;
        }
        if (!sameSurface && !this.background && performance.now() >= deadline) return null;
        const layers = region.tiles.map(tile => this.layersForPalette(tile.palette));
        if (sameSurface && layers.every((mapping, index) => sameList(mapping, previous.layers[index]))) {
            previous.region = region;
            previous.table = this.materialVersion;
            this.surfaceBatches.delete(key);
            this.surfaceBatches.set(key, previous);
            return previous.mesh;
        }
        const signature = { surfaceKey: region.surfaceKey, table: this.materialVersion, layers, region };
        if (this.background) {
            if (samePending && layers.every((mapping, index) => sameList(mapping, pending.signature.layers[index]))) {
                pending.signature.table = this.materialVersion;
                this.jobs.want(pending, COVERAGE_PRIORITY);
            } else {
                this.jobs.request("surface/" + key, signature, COVERAGE_PRIORITY, () => {
                    const { samples, edges, offsets } = this.surfaceInputs(region, step);
                    return surfaceJob(samples, edges, layers, step, offsets);
                }, data => this.storeSurfaceBatch(key, this.createMesh(data), signature));
            }
            return null;
        }
        if (performance.now() >= deadline) return null;
        const { samples, edges, offsets } = this.surfaceInputs(region, step);
        const { vertices, ranges } = surfaceRegionVertices(samples, edges, layers, step, offsets);
        return this.storeSurfaceBatch(key, this.createMesh(meshData(vertices, ranges)), signature);
    }

    /** A surface region's tiles and their neighbors, sampled every `step` blocks, with each tile's offset in the region. */
    surfaceInputs(region, step) {
        return {
            samples: region.tiles.map(tile => this.wideSurface(tile, step)),
            edges: region.edges.map(tile => this.wideSurface(tile, step)),
            offsets: region.tiles.flatMap(tile => [(tile.x - region.x) * TILE_SIZE, (tile.z - region.z) * TILE_SIZE])
        };
    }

    storeSurfaceBatch(key, mesh, { surfaceKey, table, layers, region }) {
        const previous = this.surfaceBatches.get(key);
        if (previous) {
            this.removeSurfaceBatch(previous);
            this.surfaceBatches.delete(key);
        }
        this.surfaceBytes += mesh.count * STRIDE;
        this.surfaceBatches.set(key, { mesh, region, surfaceKey, table, layers, readyAt: mesh.readyAt });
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

    prepareTerrain(tiles, orientation, camera, view, step, fullRelief, refine, focus, buildMillis = TERRAIN_BUILD_MILLIS,
        fade = 0) {
        const opaque = [];
        const water = [];
        const crossfade = [];
        const covered = new Set();
        let deferred = false;
        const surface = !fullRelief;
        // Full relief replaces the surface view all at once: until each chunk in view has its relief
        // mesh, or for at most `detailHoldMillis`, every chunk keeps its surface; then the relief fades in over it.
        const now = performance.now();
        if (surface) this.reliefSwap = null;
        else this.reliefSwap ??= { since: now, at: null };
        const swap = this.reliefSwap;
        const swapping = !!swap && (swap.at === null || now - swap.at < fade);
        const plans = [];
        let waiting = 0;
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
            const undecoded = [];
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
                    // With mesh workers, decoding a profile is the costliest step left on the page, so it
                    // keeps to the frame budget; the chunk shows its surface until then.
                    if (this.background && !this.decoded.has(tile) && performance.now() >= deadline) {
                        deferred = true;
                        undecoded.push(index);
                        continue;
                    }
                    this.decoded.add(tile);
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
            const stillCold = refine && (undecoded.length > 0 || detailed.some(({ index }) => {
                const cached = this.terrain.get(region.tiles[index]);
                return !cached || cached.table !== this.materialVersion;
            }));
            const resident = this.retainedSurface(id, region);
            const batched = surfaceOnly.length ? this.surfaceBatch(id, region, step, deadline) : null;
            if (surfaceOnly.length && !batched) deferred = true;
            const proxy = batched ?? resident?.mesh
                ?? (stillCold || swapping ? this.surfaceBatch(id, region, 4, deadline) : null);
            const pending = [];
            const relief = [];
            waiting += undecoded.length;
            for (const { index, x, z, inView } of detailed) {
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
                    if (inView) waiting++;
                    continue;
                }
                relief.push({ mesh, translation: [x - camera.x, -camera.y, z - camera.z], ids: [region.ids[index]], index });
            }
            plans.push({ region, translation, proxy, relief, surfaceOnly: surfaceOnly.concat(pending, undecoded),
                useTextures: !!batched || this.canUseTextureLayers(resident?.table) });
        }
        if (swap && swap.at === null && (!waiting || now - swap.since >= detailHoldMillis)) swap.at = now;
        const holding = !!swap && swap.at === null;
        const alpha = swap?.at === null ? 0 : fade > 0 && swap ? fadeAlpha(swap.at, now, fade) : 1;
        for (const { region, translation, proxy, relief, surfaceOnly, useTextures } of plans) {
            // While held or fading in, a region with a surface draws all of its chunks from it.
            const under = !!proxy && alpha < 1;
            for (const entry of relief) {
                if (under) {
                    // Kept from the memory trim while the surface stands in for it.
                    entry.mesh.drawGeneration = this.drawGeneration;
                    if (holding) continue;
                    crossfade.push({ ...entry, alpha });
                    if (entry.mesh.water) water.push({ mesh: entry.mesh.water, translation: entry.translation, ids: entry.ids, alpha });
                    continue;
                }
                opaque.push(entry);
                if (entry.mesh.water) water.push({ mesh: entry.mesh.water, translation: entry.translation, ids: entry.ids });
                covered.add(entry.ids[0]);
            }
            const indices = under ? surfaceOnly.concat(relief.map(entry => entry.index)) : surfaceOnly;
            if (proxy && indices.length) drawSurfaceChunks(opaque, covered, proxy, region, translation,
                indices.sort((a, b) => a - b), useTextures);
        }
        this.trimSurfaceBatches(opaque);
        return { opaque, water, covered, deferred, crossfade, fading: !holding && alpha < 1 };
    }

    fullTerrainMesh(tile, neighbors, deadline) {
        const entry = this.terrain.get(tile);
        const sameEdges = entry && neighbors.every((neighbor, index) => neighbor === entry.neighbors[index]);
        if (sameEdges && entry.table === this.materialVersion) return entry.mesh;
        // A job from the same neighbours and material table is still building.
        const pending = this.background ? this.jobs.find(tile) : null;
        if (pending && sameList(neighbors, pending.signature.neighbors) && pending.signature.table === this.materialVersion) {
            this.jobs.want(pending, REFINEMENT_PRIORITY);
            return null;
        }
        // Asking for a mesh still decodes the neighbours' profiles on the page, so new requests
        // keep to the frame budget too.
        if (!sameEdges && performance.now() >= deadline) return null;
        const stillWaterLayer = this.waterLayer ?? -1;
        const models = this.modelsForPalette(tile.relief?.palette);
        const neighborModels = neighbors.map(neighbor => this.modelsForPalette(neighbor?.relief?.palette));
        for (const neighbor of neighbors) if (neighbor) this.decoded.add(neighbor);
        return this.cachedMesh(this.terrain, tile, tile.relief?.palette ?? tile.palette,
            layers => meshData(terrainVertices(tile, neighbors, layers, models, neighborModels, stillWaterLayer)),
            neighbors, [models, ...neighborModels, stillWaterLayer], deadline,
            layers => terrainJob(tile, neighbors, layers, models, neighborModels, stillWaterLayer));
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
                        layers => meshData(modelVertices(faces ?? [], layers, details, models, ship.palette)), null,
                        [details, models])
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
        this.jobs.stop();
        this.refineMeshes = null;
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
