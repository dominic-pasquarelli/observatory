package dev.observatory.map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.observatory.map.ModelTriangle.Vertex;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;

/** Resolves representative block-face sprites from ordinary resource-pack model definitions. */
final class BlockTextureResolver {
    private static final int MAX_JSON_BYTES = 512 * 1024;
    private static final int MAX_MODEL_DEPTH = 16;
    private static final int MAX_MODELS_PER_STATE = 16;
    private static final int MAX_MODELS = 1024;
    private static final int MAX_MODEL_TRIANGLES = 2400;

    private final ResourceSource resources;
    private final LinkedHashMap<ResourceLocation, Model> models = new LinkedHashMap<>();

    BlockTextureResolver(ResourceSource resources) {
        this.resources = resources;
    }

    Sprite[] blockFaces(String stateKey) {
        var faces = new Sprite[Face.values().length];
        int start = stateKey.indexOf('[');
        var block = location(start < 0 ? stateKey : stateKey.substring(0, start));
        if (block == null) return faces;
        if (block.getNamespace().equals("minecraft")) {
            if (block.getPath().equals("water")) return fluidFaces("water_still", 0x3f76e4);
            if (block.getPath().equals("lava")) return fluidFaces("lava_still", 0xffffff);
        }

        Map<String, String> properties = parseProperties(stateKey, start);
        var uses = blockModels(block, properties);

        double[] coverage = new double[faces.length];
        for (var use : uses) {
            Model model = model(use.id(), MAX_MODEL_DEPTH);
            if (model == null) continue;
            for (Face face : Face.values()) {
                ElementFace element = model.faces().get(face);
                int side = face.rotate(use.x(), use.y()).ordinal();
                if (element == null || element.area() <= coverage[side]) continue;
                var asset = texture(model.textures(), element.texture());
                if (asset != null) {
                    faces[side] = new Sprite(asset, element.tinted() ? tint(block) : 0xffffff);
                    coverage[side] = element.area();
                }
            }
            var fallback = faceFallback(model.textures());
            for (int side = 0; side < faces.length; side++) {
                if (faces[side] == null) faces[side] = fallback;
            }
        }

        // Modern custom model loaders may supply their own geometry. Try the conventional
        // named sprite for any face whose model did not provide a texture.
        var conventional = new Sprite(resource(block, "block/", ""), 0xffffff);
        for (int side = 0; side < faces.length; side++) {
            if (faces[side] == null) faces[side] = conventional;
        }
        return faces;
    }

    List<ModelTriangle> modelTriangles(String stateKey) {
        int start = stateKey.indexOf('[');
        var block = location(start < 0 ? stateKey : stateKey.substring(0, start));
        if (block == null) return List.of();
        var properties = parseProperties(stateKey, start);
        var uses = MechanicalBlockModels.modelsForPreview(block, properties, blockModels(block, properties));
        var result = new ArrayList<ModelTriangle>();
        for (var use : uses) {
            var resolved = model(use.id(), MAX_MODEL_DEPTH);
            var geometry = geometry(use.id());
            if (resolved == null || geometry == null) continue;
            var triangles = new ArrayList<ModelTriangle>();
            if (geometry.has("loader")) {
                if ("neoforge:obj".equals(string(geometry.get("loader")))) {
                    triangles.addAll(MechanicalBlockModels.obj(resources, geometry, resolved.textures(), use));
                }
            } else {
                var elements = array(geometry.get("elements"));
                for (var element : elements) {
                    addElement(triangles, object(element), resolved.textures(), block, use);
                    if (triangles.size() + result.size() > MAX_MODEL_TRIANGLES) return List.of();
                }
            }
            if (triangles.size() + result.size() > MAX_MODEL_TRIANGLES) return List.of();
            for (var triangle : triangles) {
                result.add(MechanicalBlockModels.adjust(use, block, properties, triangle));
            }
        }
        return List.copyOf(result);
    }

    private List<ModelUse> blockModels(ResourceLocation block, Map<String, String> properties) {
        var uses = variants(json(resource(block, "blockstates/", ".json")), properties);
        return uses.isEmpty() ? List.of(new ModelUse(resource(block, "block/", ""), 0, 0)) : uses;
    }

    private JsonObject geometry(ResourceLocation id) {
        for (int depth = 0; id != null && depth < MAX_MODEL_DEPTH; depth++) {
            var source = json(resource(id, "models/", ".json"));
            if (source == null || source.has("loader") || array(source.get("elements")) != null) return source;
            id = location(string(source.get("parent")));
        }
        return null;
    }

    private static void addElement(List<ModelTriangle> result, JsonObject definition, Map<String, String> textures,
            ResourceLocation block, ModelUse use) {
        if (definition == null) return;
        var from = coordinates(definition.get("from"), 3);
        var to = coordinates(definition.get("to"), 3);
        var faces = object(definition.get("faces"));
        if (from == null || to == null || faces == null) return;

        var bounds = new Bounds(from[0], from[1], from[2], to[0], to[1], to[2]);
        var rotation = ElementRotation.read(object(definition.get("rotation")));
        boolean shaded = !"false".equals(string(definition.get("shade")));
        for (Face face : GEOMETRY_FACE_ORDER) {
            var exposed = object(faces.get(face.name().toLowerCase(Locale.ROOT)));
            if (exposed == null) continue;
            var asset = texture(textures, string(exposed.get("texture")));
            if (asset == null) continue;
            double[] uv = coordinates(exposed.get("uv"), 4);
            if (uv == null) uv = face.defaultUv(bounds);
            var sprite = new Sprite(asset, number(exposed.get("tintindex")) >= 0 && exposed.has("tintindex")
                    ? tint(block) : 0xffffff);
            int uvTurns = quarterTurns(exposed.get("rotation"));
            var points = face.corners(bounds);
            for (int corner = 0; corner < 4; corner++) {
                var point = rotation.apply(points[corner]);
                int index = (corner + uvTurns) % 4;
                points[corner] = new Vertex(point.x(), point.y(), point.z(),
                        uv[index < 2 ? 0 : 2] / 16, uv[index == 0 || index == 3 ? 1 : 3] / 16)
                        .rotate(use.x(), use.y());
            }
            var a = points[0];
            var c = points[2];
            double shade = shaded ? ModelTriangle.shade(a, points[1], c) : 1;
            result.add(new ModelTriangle(a, points[1], c, sprite, shade));
            result.add(new ModelTriangle(a, c, points[3], sprite, shade));
        }
    }

    private static double[] coordinates(JsonElement value, int size) {
        var array = array(value);
        if (array == null || array.size() != size) return null;
        double[] vector = new double[size];
        for (int index = 0; index < size; index++) {
            var coordinate = array.get(index);
            if (!coordinate.isJsonPrimitive() || !coordinate.getAsJsonPrimitive().isNumber()) return null;
            double component = coordinate.getAsDouble();
            if (!Double.isFinite(component) || Math.abs(component) > 64) return null;
            vector[index] = component;
        }
        return vector;
    }

    private static Sprite[] fluidFaces(String name, int tint) {
        var sprite = new Sprite(ResourceLocation.withDefaultNamespace("block/" + name), tint);
        return new Sprite[]{sprite, sprite, sprite, sprite, sprite, sprite};
    }

    private static int tint(ResourceLocation block) {
        if (!block.getNamespace().equals("minecraft")) return 0xffffff;
        return switch (block.getPath()) {
            case "grass_block", "short_grass", "tall_grass", "fern", "large_fern", "sugar_cane" -> 0x91bd59;
            case "lily_pad" -> 0x208030;
            case "spruce_leaves" -> 0x619961;
            case "birch_leaves" -> 0x80a755;
            case "oak_leaves", "jungle_leaves", "acacia_leaves", "dark_oak_leaves", "mangrove_leaves", "vine" -> 0x77ab2f;
            default -> 0xffffff;
        };
    }

    private static Map<String, String> parseProperties(String key, int start) {
        var properties = new HashMap<String, String>();
        if (start >= 0 && key.endsWith("]")) {
            for (String term : key.substring(start + 1, key.length() - 1).split(",")) {
                int equals = term.indexOf('=');
                if (equals > 0) properties.put(term.substring(0, equals), term.substring(equals + 1));
            }
        }
        return properties;
    }

    private static List<ModelUse> variants(JsonObject states, Map<String, String> properties) {
        var result = new ArrayList<ModelUse>();
        if (states == null) return result;
        var variants = object(states.get("variants"));
        if (variants != null) {
            ModelUse match = null;
            for (var entry : variants.entrySet()) {
                if (entry.getKey().isEmpty() || !variantMatches(entry.getKey(), properties)) continue;
                match = modelUse(entry.getValue());
                if (match != null) break;
            }
            if (match == null) match = modelUse(variants.get(""));
            if (match != null) result.add(match);
        }
        var multipart = array(states.get("multipart"));
        if (multipart != null) {
            for (JsonElement value : multipart) {
                if (result.size() >= MAX_MODELS_PER_STATE) break;
                var part = object(value);
                if (part == null || !conditionMatches(part.get("when"), properties, 0)) continue;
                var use = modelUse(part.get("apply"));
                if (use != null) result.add(use);
            }
        }
        return result;
    }

    private static boolean variantMatches(String variant, Map<String, String> properties) {
        for (String term : variant.split(",")) {
            int equals = term.indexOf('=');
            if (equals < 1 || !term.substring(equals + 1).equals(properties.get(term.substring(0, equals)))) {
                return false;
            }
        }
        return true;
    }

    private static boolean conditionMatches(JsonElement condition, Map<String, String> properties, int depth) {
        if (condition == null) return true;
        if (!condition.isJsonObject() || depth >= MAX_MODEL_DEPTH) return false;
        for (var entry : condition.getAsJsonObject().entrySet()) {
            String key = entry.getKey();
            var value = entry.getValue();
            if (key.equals("OR") || key.equals("AND")) {
                var children = array(value);
                if (children == null) return false;
                boolean matched = key.equals("AND")
                        ? children.asList().stream().allMatch(child -> conditionMatches(child, properties, depth + 1))
                        : children.asList().stream().anyMatch(child -> conditionMatches(child, properties, depth + 1));
                if (!matched) return false;
            } else {
                var expected = string(value);
                var actual = properties.get(key);
                if (expected == null || actual == null) return false;
                boolean negate = expected.startsWith("!");
                if (negate) expected = expected.substring(1);
                if (List.of(expected.split("\\|")).contains(actual) == negate) return false;
            }
        }
        return true;
    }

    private static ModelUse modelUse(JsonElement value) {
        var alternatives = array(value);
        if (alternatives != null) {
            for (var alternative : alternatives) {
                var use = modelObject(alternative);
                if (use != null) return use;
            }
            return null;
        }
        return modelObject(value);
    }

    private static ModelUse modelObject(JsonElement value) {
        var model = object(value);
        if (model == null) return null;
        var id = location(string(model.get("model")));
        return id == null ? null : new ModelUse(id, quarterTurns(model.get("x")), quarterTurns(model.get("y")));
    }

    private static int quarterTurns(JsonElement rotation) {
        if (rotation != null && rotation.isJsonPrimitive() && rotation.getAsJsonPrimitive().isNumber()) {
            return Math.floorMod(rotation.getAsInt() / 90, 4);
        }
        return 0;
    }

    private Model model(ResourceLocation id, int remaining) {
        if (remaining <= 0) return null;
        if (models.containsKey(id)) return models.get(id);
        var json = json(resource(id, "models/", ".json"));
        if (json == null) {
            models.put(id, null);
            trim();
            return null;
        }
        var parentId = location(string(json.get("parent")));
        var parent = parentId == null ? null : model(parentId, remaining - 1);
        var textures = new LinkedHashMap<String, String>();
        if (parent != null) textures.putAll(parent.textures());
        var slots = object(json.get("textures"));
        if (slots != null) {
            for (var slot : slots.entrySet()) {
                var value = string(slot.getValue());
                if (value != null) textures.put(slot.getKey(), value);
            }
        }
        var elements = array(json.get("elements"));
        var faces = elements != null ? elements(elements) : parent == null ? Map.<Face, ElementFace>of() : parent.faces();
        var resolved = new Model(textures, faces);
        models.put(id, resolved);
        trim();
        return resolved;
    }

    private void trim() {
        if (models.size() > MAX_MODELS) models.pollFirstEntry();
    }

    private static Map<Face, ElementFace> elements(JsonArray elements) {
        var result = new java.util.EnumMap<Face, ElementFace>(Face.class);
        for (var value : elements) {
            var element = object(value);
            if (element == null) continue;
            var faces = object(element.get("faces"));
            if (faces == null) continue;
            var from = array(element.get("from"));
            var to = array(element.get("to"));
            double x = length(from, to, 0), y = length(from, to, 1), z = length(from, to, 2);
            for (Face face : Face.values()) {
                var faceJson = object(faces.get(face.name().toLowerCase(Locale.ROOT)));
                if (faceJson == null) continue;
                var texture = string(faceJson.get("texture"));
                if (texture == null) continue;
                double area = face.x != 0 ? y * z : face.y != 0 ? x * z : x * y;
                ElementFace best = result.get(face);
                if (best == null || area > best.area()) {
                    result.put(face, new ElementFace(texture, Math.max(area, 1e-4), faceJson.has("tintindex")));
                }
            }
        }
        return result;
    }

    private static double length(JsonArray from, JsonArray to, int axis) {
        if (from == null || to == null || from.size() < 3 || to.size() < 3) return 16;
        return Math.abs(number(to.get(axis)) - number(from.get(axis)));
    }

    private static double number(JsonElement value) {
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            double number = value.getAsDouble();
            if (Double.isFinite(number)) return Math.clamp(number, -64, 64);
        }
        return 0;
    }

    private static Sprite faceFallback(Map<String, String> textures) {
        for (String key : List.of("all", "side", "texture", "particle", "0")) {
            var id = texture(textures, textures.get(key));
            if (id != null) return new Sprite(id, 0xffffff);
        }
        return null;
    }

    static ResourceLocation texture(Map<String, String> textures, String value) {
        for (int depth = 0; depth < MAX_MODEL_DEPTH && value != null; depth++) {
            if (!value.startsWith("#")) return location(value);
            value = textures.get(value.substring(1));
        }
        return null;
    }

    JsonObject json(ResourceLocation resource) {
        try (var input = resources.open(resource)) {
            if (input == null) return null;
            byte[] json = input.readNBytes(MAX_JSON_BYTES + 1);
            if (json.length > MAX_JSON_BYTES) return null;
            return object(JsonParser.parseString(new String(json, StandardCharsets.UTF_8)));
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    static String string(JsonElement element) {
        return element != null && element.isJsonPrimitive() ? element.getAsString() : null;
    }

    static JsonObject object(JsonElement element) {
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }

    private static JsonArray array(JsonElement element) {
        return element != null && element.isJsonArray() ? element.getAsJsonArray() : null;
    }

    static ResourceLocation location(String value) {
        if (value == null || value.length() > 256) return null;
        var id = ResourceLocation.tryParse(value);
        if (id == null || id.getNamespace().equals(".") || id.getNamespace().equals("..")) return null;
        for (String part : id.getPath().split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return null;
        }
        return id;
    }

    static ResourceLocation resource(ResourceLocation id, String directory, String extension) {
        return ResourceLocation.fromNamespaceAndPath(id.getNamespace(), directory + id.getPath() + extension);
    }

    @FunctionalInterface
    interface ResourceSource {
        InputStream open(ResourceLocation resource) throws IOException;
    }

    record Sprite(ResourceLocation id, int tint) {}
    record ModelUse(ResourceLocation id, int x, int y) {}
    private record Model(Map<String, String> textures, Map<Face, ElementFace> faces) {}
    private record ElementFace(String texture, double area, boolean tinted) {}

    private record Bounds(double x0, double y0, double z0, double x1, double y1, double z1) {}

    private record ElementRotation(String axis, double x, double y, double z, double sine, double cosine, double scale) {
        private static final ElementRotation IDENTITY = new ElementRotation("", 0, 0, 0, 0, 1, 1);

        static ElementRotation read(JsonObject source) {
            if (source == null) return IDENTITY;
            var origin = coordinates(source.get("origin"), 3);
            var axis = string(source.get("axis"));
            double degrees = number(source.get("angle"));
            if (origin == null || axis == null || degrees == 0) return IDENTITY;
            double angle = Math.toRadians(degrees);
            double cosine = Math.cos(angle);
            double scale = "true".equals(string(source.get("rescale"))) ? 1 / cosine : 1;
            return new ElementRotation(axis, origin[0] / 16, origin[1] / 16, origin[2] / 16, Math.sin(angle), cosine, scale);
        }

        Vertex apply(Vertex point) {
            double px = point.x() - x, py = point.y() - y, pz = point.z() - z;
            return switch (axis) {
                case "x" -> new Vertex(point.x(), y + (py * cosine - pz * sine) * scale,
                        z + (py * sine + pz * cosine) * scale, 0, 0);
                case "y" -> new Vertex(x + (px * cosine + pz * sine) * scale, point.y(),
                        z + (pz * cosine - px * sine) * scale, 0, 0);
                case "z" -> new Vertex(x + (px * cosine - py * sine) * scale,
                        y + (px * sine + py * cosine) * scale, point.z(), 0, 0);
                default -> point;
            };
        }
    }

    private static final List<Face> GEOMETRY_FACE_ORDER = List.of(Face.DOWN, Face.UP, Face.WEST, Face.EAST, Face.NORTH, Face.SOUTH);

    // This order matches the map's mesh sides.
    private enum Face {
        UP(0, 1, 0), DOWN(0, -1, 0), WEST(-1, 0, 0), EAST(1, 0, 0), NORTH(0, 0, -1), SOUTH(0, 0, 1);

        private final int x;
        private final int y;
        private final int z;

        Face(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        Vertex[] corners(Bounds bounds) {
            double x0 = bounds.x0 / 16, y0 = bounds.y0 / 16, z0 = bounds.z0 / 16;
            double x1 = bounds.x1 / 16, y1 = bounds.y1 / 16, z1 = bounds.z1 / 16;
            return switch (this) {
                case UP -> new Vertex[]{point(x0, y1, z0), point(x0, y1, z1), point(x1, y1, z1), point(x1, y1, z0)};
                case DOWN -> new Vertex[]{point(x0, y0, z1), point(x0, y0, z0), point(x1, y0, z0), point(x1, y0, z1)};
                case WEST -> new Vertex[]{point(x0, y1, z0), point(x0, y0, z0), point(x0, y0, z1), point(x0, y1, z1)};
                case EAST -> new Vertex[]{point(x1, y1, z1), point(x1, y0, z1), point(x1, y0, z0), point(x1, y1, z0)};
                case NORTH -> new Vertex[]{point(x1, y1, z0), point(x1, y0, z0), point(x0, y0, z0), point(x0, y1, z0)};
                case SOUTH -> new Vertex[]{point(x0, y1, z1), point(x0, y0, z1), point(x1, y0, z1), point(x1, y1, z1)};
            };
        }

        double[] defaultUv(Bounds b) {
            return switch (this) {
                case UP -> new double[]{b.x0, b.z0, b.x1, b.z1};
                case DOWN -> new double[]{b.x0, 16 - b.z1, b.x1, 16 - b.z0};
                case WEST -> new double[]{b.z0, 16 - b.y1, b.z1, 16 - b.y0};
                case EAST -> new double[]{16 - b.z1, 16 - b.y1, 16 - b.z0, 16 - b.y0};
                case NORTH -> new double[]{16 - b.x1, 16 - b.y1, 16 - b.x0, 16 - b.y0};
                case SOUTH -> new double[]{b.x0, 16 - b.y1, b.x1, 16 - b.y0};
            };
        }

        private static Vertex point(double x, double y, double z) {
            return new Vertex(x, y, z, 0, 0);
        }

        Face rotate(int xTurns, int yTurns) {
            int x = this.x, y = this.y, z = this.z;
            for (int turn = 0; turn < xTurns; turn++) {
                int oldY = y;
                y = z;
                z = -oldY;
            }
            for (int turn = 0; turn < yTurns; turn++) {
                int oldZ = z;
                z = x;
                x = -oldZ;
            }
            if (x != 0) return x < 0 ? WEST : EAST;
            if (y != 0) return y < 0 ? DOWN : UP;
            return z < 0 ? NORTH : SOUTH;
        }
    }
}
