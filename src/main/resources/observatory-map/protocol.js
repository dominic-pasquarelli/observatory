/**
 * Pure decoders and validators for the version-one map protocol (docs/WORLD_MAP.md).
 *
 * Nothing here touches the DOM, timers or the network, so the same functions run in a page,
 * a Worker or Node. Each reader bounds its input, rejects malformed data, and reuses the
 * previous decoded value when the encoded source is unchanged so renderer caches keyed on
 * object identity survive repeated polls.
 */

export const tileColumns = 16 * 16;
export const missingHeight = -32768;
export const maximumChunkCoordinate = 1875000;
export const detailRadius = 16;
export const detailPageSide = 8;
export const maximumDetailTiles = 128;
export const maximumDetailIndexTiles = 32768;
export const maximumArchiveTiles = 8192;
export const archiveGrid = 4;
export const archiveRegion = 16;
export const archivePageSize = 32;
export const maximumShips = 96;
export const maximumTrail = 300;
export const diagnosticsRadius = 64;
export const triangleComponents = 17;
export const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

const maximumReliefDepth = 32;
const maximumReliefMaterials = 512;
const profileHeaderBytes = 3;
const profileRunBytes = 3;
const maximumModels = 8;
const maximumModelBlocks = 1024;
const maximumModelFaces = 8192;
const maximumModelDetails = 1024;
const maximumModelMaterials = 1024;
const maximumTextures = 256;
const maximumMaterialStates = 4096;
const maximumRetainedTextures = 1024;
const maximumTelemetrySpeed = 2048;
const maximumBlockModelTriangles = 2400;
const maximumMaterialTriangles = 24000;
const triangleBytes = triangleComponents * Float32Array.BYTES_PER_ELEMENT;
const maximumWorldCoordinate = 30_000_001;
const decodedProfiles = new WeakMap();

/** Decodes Base64 into at least `minimum` and at most `maximum` bytes, or returns null. */
export function binary(encoded, minimum, maximum = minimum) {
  if (typeof encoded !== "string" || encoded.length < Math.ceil(minimum / 3) * 4
      || encoded.length > Math.ceil(maximum / 3) * 4) return null;
  try {
    if (Uint8Array.fromBase64) {
      const bytes = Uint8Array.fromBase64(encoded);
      return bytes.length >= minimum && bytes.length <= maximum ? bytes : null;
    }
    const raw = atob(encoded);
    if (raw.length < minimum || raw.length > maximum) return null;
    const bytes = new Uint8Array(raw.length);
    for (let index = 0; index < raw.length; index++) bytes[index] = raw.charCodeAt(index);
    return bytes;
  } catch {
    return null;
  }
}

export function materialKey(value) {
  return typeof value === "string" && value.length > 0 && value.length <= 512;
}

export function readPalette(source, limit) {
  if (!Array.isArray(source) || source.length > limit) return [];
  return source.map(key => materialKey(key) ? key : "");
}

export function sameList(first, second) {
  return first?.length === second.length && second.every((value, index) => first[index] === value);
}

export function sameEntries(previous, next) {
  if (previous?.size !== next.size) return false;
  for (const [id, value] of next) if (previous.get(id) !== value) return false;
  return true;
}

function sameGeometry(previous, next) {
  return previous?.length === next.length && next.every((tuple, index) => sameList(previous[index], tuple));
}

function sameReliefSource(first, second) {
  if (!first || !second) return first === second;
  return first.rgb === second.rgb && first.columns === second.columns
    && Array.isArray(second.palette) && sameList(first.palette, second.palette);
}

function tileReliefSource(source) {
  return Array.isArray(source?.palette) && source.palette[0] === "" && source.palette.length <= maximumReliefMaterials
    && typeof source.rgb === "string" && source.rgb.length <= maximumReliefMaterials * 4
    && typeof source.columns === "string"
    && source.columns.length <= Math.ceil(tileColumns * (profileHeaderBytes + maximumReliefDepth * profileRunBytes) / 3) * 4
    ? source : null;
}

export function finitePosition(position) {
  return Number.isFinite(position?.x) && Number.isFinite(position.y) && Number.isFinite(position.z)
    && Math.abs(position.x) <= maximumWorldCoordinate && Math.abs(position.z) <= maximumWorldCoordinate
    && Math.abs(position.y) <= 32767;
}

export function orientationOf(value) {
  if (!value || ![value.x, value.y, value.z, value.w].every(Number.isFinite)) return null;
  const length = Math.hypot(value.x, value.y, value.z, value.w);
  return length > .01 && length < 2 ? value : null;
}

/** Decodes a tile's vertical relief profile: per column, the top Y and material runs downward. */
export function readRelief(source) {
  if (source?.palette?.[0] !== "") return null;
  const palette = readPalette(source.palette, maximumReliefMaterials);
  if (!palette.length) return null;
  const colors = binary(source.rgb, palette.length * 3);
  const bytes = binary(source.columns, tileColumns * profileHeaderBytes,
    tileColumns * (profileHeaderBytes + maximumReliefDepth * profileRunBytes));
  if (!colors || !bytes) return null;

  const tops = new Int16Array(tileColumns);
  const columns = new Array(tileColumns).fill(null);
  const cells = new Uint16Array(maximumReliefDepth);
  const raw = new DataView(bytes.buffer);
  let offset = 0, lowest = Infinity, highest = -Infinity;
  for (let column = 0; column < tileColumns; column++) {
    if (offset + profileHeaderBytes > bytes.length) return null;
    const top = raw.getInt16(offset, true);
    const runs = raw.getUint8(offset + 2);
    offset += profileHeaderBytes;
    if ((runs === 0) !== (top === missingHeight) || runs > maximumReliefDepth
        || offset + runs * profileRunBytes > bytes.length) return null;
    tops[column] = top;
    let depth = 0;
    for (let run = 0; run < runs; run++) {
      const length = raw.getUint8(offset);
      const material = raw.getUint16(offset + 1, true);
      offset += profileRunBytes;
      const end = depth + length;
      if (!length || end > maximumReliefDepth || material >= palette.length) return null;
      cells.fill(material, depth, end);
      if (material) {
        lowest = Math.min(lowest, top - end + 1);
        highest = Math.max(highest, top - depth + 1);
      }
      depth = end;
    }
    if (depth) columns[column] = cells.slice(0, depth);
  }
  return offset === bytes.length ? { palette, colors, tops, columns, lowest, highest } : null;
}

/** Decodes one 4 × 4 overview cell grid, reusing `saved` when its encoded data is unchanged. */
export function readArchiveTile(item, saved) {
  if (saved?.rgb === item.rgb && saved.height === item.height) return saved;
  const count = archiveGrid ** 2;
  const colors = binary(item.rgb, count * 3);
  const bytes = binary(item.height, count * 2);
  if (!colors || !bytes) return null;
  const raw = new DataView(bytes.buffer);
  const heights = new Int16Array(count);
  let lowest = Infinity, highest = -Infinity;
  for (let index = 0; index < count; index++) {
    const y = raw.getInt16(index * 2, true);
    heights[index] = y;
    if (y === missingHeight) continue;
    lowest = Math.min(lowest, y);
    highest = Math.max(highest, y);
  }
  return Number.isFinite(lowest) ? { x: item.x, z: item.z, rgb: item.rgb, height: item.height,
    colors, heights, lowest, highest } : null;
}

function expandArchiveBounds(bounds, tile) {
  bounds.minX = Math.min(bounds.minX, tile.x);
  bounds.minZ = Math.min(bounds.minZ, tile.z);
  bounds.maxX = Math.max(bounds.maxX, tile.x);
  bounds.maxZ = Math.max(bounds.maxZ, tile.z);
}

function emptyArchive() {
  return { tiles: new Map(), regions: new Map(), minX: Infinity, minZ: Infinity,
    maxX: -Infinity, maxZ: -Infinity, lowest: Infinity, highest: -Infinity };
}

function includeArchiveTile(archive, key, tile) {
  archive.tiles.set(key, tile);
  const x = Math.floor(tile.x / archiveRegion), z = Math.floor(tile.z / archiveRegion);
  const regionKey = x + "/" + z;
  if (!archive.regions.has(regionKey)) {
    archive.regions.set(regionKey, { tiles: [], minX: tile.x, minZ: tile.z, maxX: tile.x, maxZ: tile.z });
  }
  const region = archive.regions.get(regionKey);
  region.tiles.push(tile);
  expandArchiveBounds(region, tile);
  expandArchiveBounds(archive, tile);
  archive.lowest = Math.min(archive.lowest, tile.lowest);
  archive.highest = Math.max(archive.highest, tile.highest);
}

/** Reads the legacy `/api/v1/atlas` response into an archive per dimension. */
export function readArchive(data, previous) {
  if (data?.schemaVersion !== 1 || !Array.isArray(data.dimensions)) return null;
  const dimensions = new Map();
  let remaining = maximumArchiveTiles;
  for (const entry of data.dimensions.slice(0, maximumArchiveTiles)) {
    if (remaining === 0) break;
    if (typeof entry?.id !== "string" || !entry.id || entry.id.length > 256 || dimensions.has(entry.id)
        || !Array.isArray(entry.tiles)) continue;
    const saved = previous.get(entry.id);
    const archive = emptyArchive();
    for (const item of entry.tiles.slice(0, remaining)) {
      remaining--;
      if (!Number.isSafeInteger(item?.x) || !Number.isSafeInteger(item.z) || typeof item.rgb !== "string"
          || Math.abs(item.x) > maximumChunkCoordinate || Math.abs(item.z) > maximumChunkCoordinate) continue;
      const key = item.x + "/" + item.z;
      if (archive.tiles.has(key)) continue;
      const tile = readArchiveTile(item, saved?.tiles.get(key));
      if (tile) includeArchiveTile(archive, key, tile);
    }
    if (archive.tiles.size === 0) continue;
    for (const [key, region] of archive.regions) {
      const reused = saved?.regions.get(key);
      if (sameList(reused?.tiles, region.tiles)) archive.regions.set(key, reused);
    }
    dimensions.set(entry.id, archive);
  }
  return dimensions;
}

/** Reads `/api/v1/atlas-index` for one dimension: explored bounds plus coarse previews. */
export function readAtlasIndex(data, dimension, previous, etag) {
  if (data?.schemaVersion !== 1 || data.dimension !== dimension || data.regionSize !== archivePageSize
      || !Number.isSafeInteger(data.count) || data.count < 0 || !Array.isArray(data.regions)
      || data.regions.length > maximumArchiveTiles) return null;
  const { minX, minZ, maxX, maxZ, previewSize, count } = data;
  if (count === 0) return { dimension, count, etag };
  if (![minX, minZ, maxX, maxZ].every(value => Number.isSafeInteger(value) && Math.abs(value) <= maximumChunkCoordinate)
      || minX > maxX || minZ > maxZ || count > (maxX - minX + 1) * (maxZ - minZ + 1)
      || !Number.isSafeInteger(Math.log2(previewSize / archivePageSize))
      || previewSize < archivePageSize || previewSize > 8388608) return null;
  const previews = new Map();
  let lowest = Infinity, highest = -Infinity;
  for (const item of data.regions) {
    if (!Number.isSafeInteger(item?.x) || !Number.isSafeInteger(item.z) || item.x % previewSize || item.z % previewSize
        || item.x > maxX || item.z > maxZ || item.x + previewSize <= minX || item.z + previewSize <= minZ) continue;
    const id = item.x + "/" + item.z;
    const tile = readArchiveTile(item, previous?.previewSize === previewSize ? previous.previews.get(id) : null);
    if (!tile) continue;
    previews.set(id, tile);
    lowest = Math.min(lowest, tile.lowest);
    highest = Math.max(highest, tile.highest);
  }
  return previews.size ? { dimension, count, etag, minX, minZ, maxX, maxZ, lowest, highest,
    previewSize, previews, tiles: new Map(), regions: new Map() } : null;
}

/** Reads one `/api/v1/atlas-region` page and keeps only tiles inside the requested region. */
export function readAtlasPage(data, scope, previous, etag) {
  if (data?.schemaVersion !== 1 || !Array.isArray(data.dimensions) || data.dimensions.length > 1) return null;
  const entry = data.dimensions[0];
  if (entry && (entry.id !== scope.dimension || !Array.isArray(entry.tiles)
      || entry.tiles.length > archivePageSize ** 2)) return null;
  const archive = emptyArchive();
  for (const item of entry?.tiles ?? []) {
    if (!Number.isSafeInteger(item?.x) || !Number.isSafeInteger(item.z) || item.x < scope.x || item.z < scope.z
        || item.x >= scope.x + archivePageSize || item.z >= scope.z + archivePageSize
        || Math.abs(item.x) > maximumChunkCoordinate || Math.abs(item.z) > maximumChunkCoordinate) continue;
    const id = item.x + "/" + item.z;
    if (archive.tiles.has(id)) continue;
    const tile = readArchiveTile(item, previous?.tiles?.get(id));
    if (tile) includeArchiveTile(archive, id, tile);
  }
  for (const [id, region] of archive.regions) {
    const saved = previous?.regions?.get(id);
    if (sameList(saved?.tiles, region.tiles)) archive.regions.set(id, saved);
  }
  // An unchanged page keeps its identity, with the new validator, so renderer caches survive a refresh.
  if (sameEntries(previous?.tiles, archive.tiles)) {
    previous.etag = etag;
    return previous;
  }
  return { ...scope, ...archive, etag };
}

/** Decodes one detailed chunk. Relief profiles decode lazily on first use and are shared by source. */
export function readTile(item, saved) {
  const palette = Array.isArray(item.palette) && sameList(saved?.palette, item.palette) ? saved.palette : readPalette(item.palette, 257);
  const savedMaterials = saved && saved.materials === item.materials && sameList(saved.palette, palette);
  const incomingRelief = tileReliefSource(item.relief);
  const savedRelief = sameReliefSource(saved?.reliefSource, incomingRelief);
  const reliefSource = savedRelief ? saved.reliefSource : incomingRelief;
  if (saved?.rgb === item.rgb && saved.height === item.height && savedMaterials && savedRelief) return saved;
  const colors = saved?.rgb === item.rgb ? saved.colors : binary(item.rgb, 768);
  if (!colors) return null;
  let heights = saved?.heights ?? null, lowest = saved?.lowest ?? Infinity, highest = saved?.highest ?? -Infinity;
  if (!saved || saved.height !== item.height) {
    const bytes = binary(item.height, 512);
    heights = null;
    lowest = Infinity;
    highest = -Infinity;
    if (bytes) {
      const raw = new DataView(bytes.buffer);
      heights = new Int16Array(256);
      for (let index = 0; index < heights.length; index++) {
        const y = raw.getInt16(index * 2, true);
        heights[index] = y;
        if (y === missingHeight) continue;
        lowest = Math.min(lowest, y);
        highest = Math.max(highest, y);
      }
    }
  }
  let materialIndices = saved?.materialIndices ?? null;
  if (!savedMaterials) {
    materialIndices = null;
    const materialBytes = palette.length > 1 ? binary(item.materials, 512) : null;
    if (materialBytes) {
      palette[0] = "";
      const raw = new DataView(materialBytes.buffer);
      materialIndices = new Uint16Array(256);
      for (let index = 0; index < materialIndices.length; index++) {
        const material = raw.getUint16(index * 2, true);
        if (material < palette.length) materialIndices[index] = material;
      }
    }
  }
  return {
    x: item.x, z: item.z, rgb: item.rgb, height: item.height, materials: item.materials,
    palette, materialIndices, colors, heights,
    get relief() {
      if (!reliefSource) return null;
      let decoded = decodedProfiles.get(reliefSource);
      if (decoded === undefined) {
        decoded = readRelief(reliefSource);
        decodedProfiles.set(reliefSource, decoded);
      }
      return decoded;
    },
    reliefSource, lowest, highest
  };
}

/**
 * Reads up to `limit` chunk tiles. A `scope` with `size` keeps tiles inside that aligned page;
 * one without `size` keeps tiles within the legacy detail radius of its centre chunk.
 * Returns `previous` itself when every decoded tile is unchanged.
 */
export function readTiles(source, limit, previous, scope = null) {
  const tiles = new Map();
  for (const item of source.slice(0, limit)) {
    if (!Number.isSafeInteger(item?.x) || !Number.isSafeInteger(item.z) || typeof item.rgb !== "string"
        || Math.abs(item.x) > maximumChunkCoordinate || Math.abs(item.z) > maximumChunkCoordinate) continue;
    if (scope && (scope.size ? item.x < scope.x || item.z < scope.z
      || item.x >= scope.x + scope.size || item.z >= scope.z + scope.size
      : Math.abs(item.x - scope.x) > detailRadius || Math.abs(item.z - scope.z) > detailRadius)) continue;
    const id = item.x + "/" + item.z;
    const tile = readTile(item, previous?.get(id));
    if (tile) tiles.set(id, tile);
  }
  return sameEntries(previous, tiles) ? previous : tiles;
}

function validFace(face, paletteLength) {
  if (!Array.isArray(face) || face.length !== 10) return false;
  return face.every((value, index) => {
    if (index < 3) return Number.isFinite(value) && Math.abs(value) <= maximumWorldCoordinate;
    if (!Number.isInteger(value)) return false;
    if (index === 3) return value >= 0 && value < 6;
    if (index < 6) return value >= 1 && value <= 4096;
    if (index < 9) return value >= 0 && value <= 255;
    return value >= 0 && value < paletteLength;
  });
}

function validDetail(detail, palette) {
  if (!Array.isArray(detail) || detail.length !== 4) return false;
  const [x, y, z, index] = detail;
  return [x, y, z].every(value => Number.isFinite(value) && Math.abs(value) <= maximumWorldCoordinate)
    && Number.isInteger(index) && index >= 0 && !!palette[index];
}

/** Reads captured airship geometry keyed by marker id (`sable:<uuid>`). */
export function readModels(source, previous) {
  const models = new Map();
  for (const item of (Array.isArray(source) ? source : []).slice(0, maximumModels)) {
    if (typeof item?.id !== "string" || !uuid.test(item.id)) continue;
    const palette = readPalette(item.palette, maximumModelMaterials);
    const faces = Array.isArray(item.faces) && item.faces.length <= maximumModelFaces
      && item.faces.every(face => validFace(face, palette.length)) ? item.faces : [];
    const details = Array.isArray(item.details) && item.details.length <= maximumModelDetails
      && item.details.every(detail => validDetail(detail, palette)) ? item.details : [];
    const blocks = (Array.isArray(item.blocks) ? item.blocks : []).slice(0, maximumModelBlocks).filter(block => Array.isArray(block)
      && block.length === 6 && block.every((value, axis) => axis < 3
        ? Number.isFinite(value) && Math.abs(value) <= 4096
        : Number.isInteger(value) && value >= 0 && value <= 255));
    if (!faces.length && !blocks.length && !details.length) continue;
    const id = "sable:" + item.id;
    const saved = previous?.get(id);
    models.set(id, {
      blocks: sameGeometry(saved?.blocks, blocks) ? saved.blocks : blocks,
      faces: sameGeometry(saved?.faces, faces) ? saved.faces : faces,
      details: sameGeometry(saved?.details, details) ? saved.details : details,
      palette: sameList(saved?.palette, palette) ? saved.palette : palette
    });
  }
  return models;
}

/** Collects the block-state keys and height range used by a set of tiles. */
export function terrainMetadata(tiles) {
  const materialKeys = new Set();
  let lowest = Infinity, highest = -Infinity;
  for (const tile of tiles.values()) {
    const palette = tile.reliefSource?.palette ?? (tile.materialIndices ? tile.palette : []);
    for (const key of palette) if (materialKey(key)) materialKeys.add(key);
    lowest = Math.min(lowest, tile.lowest);
    highest = Math.max(highest, tile.highest);
  }
  return { materialKeys, lowest, highest };
}

export function readMarkers(source) {
  const markers = new Map();
  for (const marker of source.slice(0, 128 + maximumShips)) {
    if (typeof marker?.id !== "string" || typeof marker.label !== "string"
        || !["player", "aeronautics"].includes(marker.kind)
        || !Number.isFinite(marker.x) || !Number.isFinite(marker.y) || !Number.isFinite(marker.z)) continue;
    markers.set(marker.kind + "/" + marker.id, marker);
  }
  return markers;
}

/**
 * Reads one dimension of a map frame. `part` names the frame part that was fetched
 * (`all`, `markers`, `terrain` or `models`); the other parts carry over from `previous`.
 */
export function readDimension(source, previous, part = "all") {
  const tiles = part === "all" || part === "terrain" ? readTiles(source.tiles, 384, previous?.tiles) : previous?.tiles ?? new Map();
  const models = part === "all" || part === "models" ? readModels(source.airshipModels, previous?.models) : previous?.models ?? new Map();
  const markers = part === "all" || part === "markers" ? readMarkers(source.markers) : previous.markers;
  const center = part === "all" || part === "markers"
    ? (Number.isFinite(source.center?.x) && Number.isFinite(source.center.z) ? source.center : { x: 0, z: 0 })
    : previous.center;
  const terrain = tiles === previous?.tiles ? previous.terrain : terrainMetadata(tiles);
  let materialKeys = previous?.materialKeys;
  if (tiles !== previous?.tiles || models !== previous?.models) {
    materialKeys = models.size ? new Set(terrain.materialKeys) : terrain.materialKeys;
    for (const model of models.values()) if (model.faces.length || model.details.length) {
      for (const key of model.palette) if (key) materialKeys.add(key);
    }
  }
  return { center, tiles, markers, models, terrain, materialKeys, lowest: terrain.lowest, highest: terrain.highest };
}

export function validMapFrame(data) {
  return data?.schemaVersion === 1 && Array.isArray(data.dimensions) && Number.isFinite(data.sampledAt);
}

/** Reads `/api/v1/diagnostics` for `scope`. Throws when the response does not answer that scope. */
export function readDiagnostics(data, scope) {
  if (data?.schemaVersion !== 1 || !Number.isFinite(data.sampledAt) || data.dimension !== scope.dimension
      || data.x !== scope.x || data.z !== scope.z || data.radius !== diagnosticsRadius
      || !Array.isArray(data.mobs) || !Array.isArray(data.structures)) throw new Error("Unsupported diagnostics response");
  const mobs = new Map();
  for (const mob of data.mobs.slice(0, 64)) {
    if (!uuid.test(mob?.id ?? "") || !finitePosition(mob.position) || typeof mob.name !== "string"
        || typeof mob.type !== "string" || !Array.isArray(mob.path)) continue;
    const path = mob.path.slice(0, 128);
    if (!path.every(finitePosition)) continue;
    const { x, y, z } = mob.position;
    mobs.set("mob/" + mob.id, {
      kind: "mob", id: mob.id, x, y, z, label: mob.name.slice(0, 128), type: mob.type.slice(0, 128), path,
      pathIndex: Number.isSafeInteger(mob.pathIndex) ? Math.max(0, Math.min(mob.pathIndex, path.length)) : 0,
      target: finitePosition(mob.target) ? mob.target : null, partialPath: mob.partialPath === true,
      pathTruncated: mob.pathTruncated === true
    });
  }
  const structures = new Map();
  for (const structure of data.structures.slice(0, 96)) {
    if (typeof structure?.kind !== "string" || structure.kind.length > 256 || !structure.bounds) continue;
    const { minX, minY, minZ, maxX, maxY, maxZ } = structure.bounds;
    if (!finitePosition({ x: minX, y: minY, z: minZ }) || !finitePosition({ x: maxX, y: maxY, z: maxZ })
        || minX > maxX || minY > maxY || minZ > maxZ) continue;
    const id = ["structure", structure.kind, minX, minY, minZ, maxX, maxY, maxZ].join("/");
    structures.set(id, { kind: structure.kind, bounds: { minX, minY, minZ, maxX, maxY, maxZ } });
  }
  return { scope: scope.key, dimension: data.dimension, x: data.x, z: data.z, radius: data.radius,
    sampledAt: data.sampledAt, mobs, structures, mobsTruncated: data.mobsTruncated === true,
    structuresComplete: data.structuresComplete === true,
    structureNote: typeof data.structureNote === "string" ? data.structureNote.slice(0, 256) : "" };
}

/** Decodes one block model: triangles of three `[x, y, z, u, v]` vertices, a texture layer and a shade. */
export function readBlockModel(encoded, textures, triangleLimit) {
  if (encoded === "") return new Float32Array();
  const bytes = binary(encoded, triangleBytes, triangleLimit * triangleBytes);
  if (!bytes || bytes.length % triangleBytes !== 0) return null;
  const triangles = new Float32Array(bytes.length / Float32Array.BYTES_PER_ELEMENT);
  const raw = new DataView(bytes.buffer);
  for (let start = 0; start < triangles.length; start += triangleComponents) {
    for (let vertex = start; vertex < start + 15; vertex++) {
      const value = raw.getFloat32(vertex * Float32Array.BYTES_PER_ELEMENT, true);
      if (!Number.isFinite(value) || Math.abs(value) > 8) return null;
      triangles[vertex] = value;
    }
    const layer = raw.getFloat32((start + 15) * Float32Array.BYTES_PER_ELEMENT, true);
    const shade = raw.getFloat32((start + 16) * Float32Array.BYTES_PER_ELEMENT, true);
    if (!Number.isInteger(layer) || layer < -1 || layer >= textures
        || !Number.isFinite(shade) || shade < 0 || shade > Math.fround(1.2)) return null;
    triangles[start + 15] = layer;
    triangles[start + 16] = shade;
  }
  return triangles;
}

/**
 * Merges a `/api/v1/materials` body (text) into the cumulative table `previous`.
 *
 * Layer numbers in a response are local to that bank: the server numbers textures per request.
 * The table keeps one stable layer per distinct image for the life of the tab, so meshes, models
 * and rasters built against earlier layers stay valid when another region's bank arrives. When
 * the images would exceed `limit` layers, the table starts again from this response alone.
 *
 * Returns `{ table, eviction }`, or null for an unusable response. `table` is `previous` itself
 * when nothing changed. `eviction` reports that earlier entries were dropped, so their keys
 * need to be requested again.
 */
export function readMaterialTable(source, previous, limit = maximumRetainedTextures) {
  const data = JSON.parse(source);
  if (data?.schemaVersion !== 1 || !Array.isArray(data.textures) || data.textures.length > maximumTextures
      || !data.materials || typeof data.materials !== "object" || Array.isArray(data.materials)) return null;
  const entries = Object.entries(data.materials);
  if (entries.length > maximumMaterialStates) return null;
  limit = Math.min(maximumRetainedTextures, limit);
  const reset = new Set([...(previous?.textureSources ?? []), ...data.textures]).size > limit;
  const base = reset ? null : previous;
  const textureSources = [...(base?.textureSources ?? [])];
  const textures = [...(base?.textures ?? [])];
  const indices = new Map(textureSources.map((image, index) => [image, index]));
  const remap = [];
  for (const image of data.textures) {
    let layer = indices.get(image);
    if (layer === undefined) {
      const pixels = binary(image, 16 * 16 * 4);
      if (!pixels || textures.length >= limit) return null;
      layer = textures.length;
      indices.set(image, layer);
      textureSources.push(image);
      textures.push(pixels);
    }
    remap.push(layer);
  }
  const materials = new Map(base?.materials);
  for (const [key, faces] of entries) {
    if (!materialKey(key) || !Array.isArray(faces) || faces.length !== 6
        || !faces.every(face => Number.isInteger(face) && face >= -1 && face < remap.length)
        || !faces.some(face => face >= 0)) continue;
    const mapped = faces.map(face => remap[face] ?? -1);
    const saved = materials.get(key);
    // Re-inserting keeps the most recently confirmed entries last, ahead of eviction.
    materials.delete(key);
    materials.set(key, sameList(saved, mapped) ? saved : mapped);
  }
  let eviction = false;
  while (materials.size > maximumMaterialStates) {
    materials.delete(materials.keys().next().value);
    eviction = true;
  }
  const models = new Map(base?.models);
  if (data.models && typeof data.models === "object" && !Array.isArray(data.models)) {
    let remaining = maximumMaterialTriangles;
    for (const [key, encoded] of Object.entries(data.models).slice(0, maximumMaterialStates)) {
      if (!materialKey(key)) continue;
      const triangles = readBlockModel(encoded, remap.length, Math.min(maximumBlockModelTriangles, remaining));
      if (!triangles) continue;
      for (let index = 15; index < triangles.length; index += triangleComponents) {
        triangles[index] = remap[triangles[index]] ?? -1;
      }
      const saved = models.get(key);
      models.delete(key);
      models.set(key, sameList(saved, triangles) ? saved : triangles);
      remaining -= triangles.length / triangleComponents;
    }
  }
  let modelVertices = 0;
  for (const model of models.values()) modelVertices += model.length;
  for (const [key, model] of models) {
    if (modelVertices <= maximumMaterialTriangles * triangleComponents * 4 && models.size <= maximumMaterialStates) break;
    modelVertices -= model.length;
    models.delete(key);
    eviction = true;
  }
  const table = base && base.textures.length === textures.length
      && sameEntries(base.materials, materials) && sameEntries(base.models, models)
    ? base : { materials, textures, textureSources, models };
  return { table, eviction: reset || eviction };
}

/**
 * Reads `/api/v1/airships`. Returns `{ sampledAt, ships }` keyed by marker id, or null. Each ship
 * carries a `velocity` in blocks per second: the reported `linearVelocity`, otherwise one derived
 * from the same craft in the `previous` frame, otherwise null.
 */
export function readTelemetry(data, previous = null) {
  if (data?.schemaVersion !== 1 || !Number.isFinite(data.sampledAt)
      || !Array.isArray(data.airships) || data.availability !== "available") return null;
  const ships = new Map();
  const elapsed = (data.sampledAt - previous?.sampledAt) / 1000;
  for (const ship of data.airships.slice(0, maximumShips)) {
    if (typeof ship?.id !== "string" || !uuid.test(ship.id) || typeof ship.dimension !== "string"
        || !finitePosition(ship.position)) continue;
    const id = "sable:" + ship.id;
    const prior = previous?.ships.get(id);
    ships.set(id, {
      dimension: ship.dimension, position: ship.position, orientation: orientationOf(ship.orientation),
      yaw: Number.isFinite(ship.headingDegrees) ? ship.headingDegrees : null,
      velocity: telemetryVelocity(ship.linearVelocity, ship.position,
        prior?.dimension === ship.dimension ? prior.position : null, elapsed)
    });
  }
  return { sampledAt: data.sampledAt, ships };
}

/**
 * A craft's velocity in blocks per second: `reported` when it is plausible, otherwise the change
 * from `prior` over `elapsed` seconds between consecutive samples, otherwise null.
 */
export function telemetryVelocity(reported, position, prior, elapsed) {
  if (reported && Number.isFinite(reported.x) && Number.isFinite(reported.y) && Number.isFinite(reported.z)
      && Math.hypot(reported.x, reported.y, reported.z) <= maximumTelemetrySpeed) {
    return { x: reported.x, y: reported.y, z: reported.z };
  }
  if (!prior || !(elapsed >= .05 && elapsed <= .6)) return null;
  const delta = { x: position.x - prior.x, y: position.y - prior.y, z: position.z - prior.z };
  if (Math.hypot(delta.x, delta.y, delta.z) > 32) return null;
  return { x: delta.x / elapsed, y: delta.y / elapsed, z: delta.z / elapsed };
}

/**
 * Reads `/api/v1/airships/<id>/trajectory`. Returns the most recent samples with a break before
 * each discontinuity, plus the newest sample time, or null when the response is for another craft.
 */
export function readTrajectory(data, id, dimension) {
  if (data?.schemaVersion !== 1 || data.id !== id || data.dimension !== dimension
      || !Array.isArray(data.samples)) return null;
  const samples = [];
  let previousTime = -Infinity;
  let gap = true;
  for (const entry of data.samples.slice(-maximumTrail)) {
    if (!finitePosition(entry?.position) || !Number.isFinite(entry.sampledAt) || entry.sampledAt <= previousTime) {
      gap = true;
      continue;
    }
    samples.push({ position: entry.position, breakBefore: gap || entry.breakBefore === true });
    previousTime = entry.sampledAt;
    gap = false;
  }
  return { samples, sampledAt: previousTime };
}

/**
 * The age, in milliseconds, of a sample taken at `sampledAt` when the server sent its HTTP `Date`
 * header. Both times come from the server clock, so browser clock skew does not matter. Returns 0
 * when the header is missing. The header has one-second resolution, so this can be up to a second low.
 */
export function serverAge(date, sampledAt) {
  const sent = Date.parse(date ?? "");
  return Number.isFinite(sent) && Number.isFinite(sampledAt) ? Math.max(0, sent - sampledAt) : 0;
}

/** Describes a saved-detail request: an aligned page with `size`, or a legacy centred query. */
export function detailPage(dimension, x, z, size) {
  return { dimension, x, z, size, query: "?" + new URLSearchParams(size ? { dimension, x, z, size } : { dimension, x, z }) };
}

/**
 * Groups saved chunk coordinates from `/api/v1/detail-index` into aligned 8 × 8 pages. Each page
 * also records the chunk bounds it actually holds (`minX` to `maxX`, `minZ` to `maxZ`), so a
 * partly saved page is only planned where it has terrain.
 */
export function indexedPages(dimension, pairs) {
  const pages = new Map();
  for (const pair of pairs) {
    if (!Array.isArray(pair) || pair.length !== 2 || pair.some(value => !Number.isSafeInteger(value)
      || Math.abs(value) > maximumChunkCoordinate)) continue;
    const [x, z] = pair;
    const originX = Math.floor(x / detailPageSide) * detailPageSide;
    const originZ = Math.floor(z / detailPageSide) * detailPageSide;
    const id = originX + "/" + originZ;
    if (!pages.has(id)) {
      pages.set(id, { ...detailPage(dimension, originX, originZ, detailPageSide),
        minX: x, minZ: z, maxX: x, maxZ: z, chunks: [] });
    }
    const page = pages.get(id);
    page.minX = Math.min(page.minX, x);
    page.minZ = Math.min(page.minZ, z);
    page.maxX = Math.max(page.maxX, x);
    page.maxZ = Math.max(page.maxZ, z);
    page.chunks.push(x + "/" + z);
  }
  return [...pages.values()];
}

/** Validates a `/api/v1/detail-index` response for `dimension`. */
export function validDetailIndex(data, dimension) {
  return data?.schemaVersion === 1 && data.dimension === dimension
    && Array.isArray(data.tiles) && data.tiles.length <= maximumDetailIndexTiles;
}

/** Validates a `/api/v1/detail` response against the page or centred query that requested it. */
export function validDetailPage(data, scope) {
  return data?.schemaVersion === 1 && data.dimension === scope.dimension && data.x === scope.x && data.z === scope.z
    && Array.isArray(data.tiles) && data.tiles.length <= (scope.size ? scope.size ** 2 : maximumDetailTiles);
}
