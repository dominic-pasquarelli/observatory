package dev.observatory.map;

import com.google.gson.JsonObject;
import dev.observatory.map.BlockTextureResolver.ModelUse;
import dev.observatory.map.BlockTextureResolver.ResourceSource;
import dev.observatory.map.BlockTextureResolver.Sprite;
import dev.observatory.map.ModelTriangle.Vertex;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;

/** Resolves installed mechanical model parts at a fixed preview pose. */
final class MechanicalBlockModels {
    private static final int MAX_OBJ_BYTES = 512 * 1024;
    private static final int MAX_MTL_BYTES = 32 * 1024;
    private static final int MAX_TRIANGLES = 2_400;
    private static final int MAX_VERTICES = 8_192;
    private static final int MAX_POLYGON_VERTICES = 16;
    private static final int OPAQUE_WHITE = 0xffffff;
    private static final List<String> SIDES = List.of("down", "up", "north", "south", "west", "east");

    private MechanicalBlockModels() {}

    static List<ModelUse> modelsForPreview(ResourceLocation block, Map<String, String> properties, List<ModelUse> chosen) {
        String path = block.getPath();
        String namespace = block.getNamespace();
        if (namespace.equals("create") && path.equals("fluid_pipe")) return pipe(chosen, properties);
        if (chosen.isEmpty()) return chosen;
        if (namespace.equals("create")) {
            return switch (path) {
                case "water_wheel" -> append(chosen, use(chosen.getFirst(), namespace, "water_wheel/wheel"));
                case "mechanical_pump" -> append(chosen, pumpCog(properties.getOrDefault("facing", "south")));
                default -> chosen;
            };
        }
        if (!namespace.equals("aeronautics")) return chosen;
        String blades = "true".equals(properties.get("reversed")) ? "/propeller_reversed" : "/propeller";
        return switch (path) {
            case "andesite_propeller", "wooden_propeller" -> append(chosen,
                    use(chosen.getFirst(), namespace, path + blades));
            case "smart_propeller" -> append(chosen, use(chosen.getFirst(), namespace, path + "/hinge"),
                    use(chosen.getFirst(), namespace, path + blades));
            default -> chosen;
        };
    }

    private static ModelUse pumpCog(String facing) {
        // Create's cog partial faces south in its authored pose. The pump housing faces up.
        var model = ResourceLocation.fromNamespaceAndPath("create", "block/mechanical_pump/cog");
        return switch (facing) {
            case "up" -> new ModelUse(model, 1, 0);
            case "down" -> new ModelUse(model, 3, 0);
            case "north" -> new ModelUse(model, 0, 2);
            case "west" -> new ModelUse(model, 0, 1);
            case "east" -> new ModelUse(model, 0, 3);
            default -> new ModelUse(model, 0, 0);
        };
    }

    private static List<ModelUse> pipe(List<ModelUse> chosen, Map<String, String> properties) {
        var result = new ArrayList<>(chosen);
        // The blockstate multipart describes the center. Connected arms are separate partials.
        for (String side : SIDES) {
            if ("true".equals(properties.get(side))) {
                result.add(new ModelUse(ResourceLocation.fromNamespaceAndPath("create", "block/fluid_pipe/connection/" + side), 0, 0));
            }
        }
        if (chosen.isEmpty() || chosen.size() == 1 && chosen.getFirst().id().getPath().equals("block/fluid_pipe")) {
            result.add(new ModelUse(ResourceLocation.fromNamespaceAndPath("create", "block/fluid_pipe/core_y"), 0, 0));
        }
        return result;
    }

    private static List<ModelUse> append(List<ModelUse> chosen, ModelUse... parts) {
        var result = new ArrayList<>(chosen);
        result.addAll(List.of(parts));
        return result;
    }

    private static ModelUse use(ModelUse base, String namespace, String path) {
        return new ModelUse(ResourceLocation.fromNamespaceAndPath(namespace, "block/" + path), base.x(), base.y());
    }

    static ModelTriangle adjust(ModelUse use, ResourceLocation block, Map<String, String> properties,
            ModelTriangle triangle) {
        if (!block.getNamespace().equals("aeronautics")) return triangle;
        String part = use.id().getPath();
        boolean blades = part.endsWith("/propeller") || part.endsWith("/propeller_reversed");
        if (block.getPath().equals("smart_propeller")) {
            double direction = "true".equals(properties.get("ceiling")) ? -1 : 1;
            if (blades) return translated(triangle, 0, direction * 10 / 16, 0);
            if (part.endsWith("/hinge")) return translated(triangle, 0, -direction / 16, 0);
        } else if (blades) {
            // The rotor turns around the block's facing, beyond the stationary housing.
            Vertex direction = new Vertex(.5, .5 + 3.0 / 16, .5, 0, 0).rotate(use.x(), use.y());
            return translated(triangle, direction.x() - .5, direction.y() - .5, direction.z() - .5);
        }
        return triangle;
    }

    private static ModelTriangle translated(ModelTriangle triangle, double x, double y, double z) {
        return new ModelTriangle(translated(triangle.a(), x, y, z), translated(triangle.b(), x, y, z),
                translated(triangle.c(), x, y, z), triangle.sprite(), triangle.shade());
    }

    private static Vertex translated(Vertex vertex, double x, double y, double z) {
        return new Vertex(vertex.x() + x, vertex.y() + y, vertex.z() + z, vertex.u(), vertex.v());
    }

    static List<ModelTriangle> obj(ResourceSource resources, JsonObject model, Map<String, String> textures, ModelUse use) {
        String path = BlockTextureResolver.string(model.get("model"));
        var id = BlockTextureResolver.location(path);
        if (id == null || !id.getPath().endsWith(".obj")) return List.of();
        try {
            var source = read(resources, id, MAX_OBJ_BYTES);
            if (source == null) return List.of();
            boolean flipV = "true".equals(BlockTextureResolver.string(model.get("flip_v")));
            return triangles(resources, id, source, textures, use, flipV);
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException unreadable) {
            return List.of();
        }
    }

    private static List<ModelTriangle> triangles(ResourceSource resources, ResourceLocation id, String source,
            Map<String, String> textures, ModelUse use, boolean flipV) throws IOException {
        var positions = new ArrayList<Position>();
        var coordinates = new ArrayList<Uv>();
        var materials = new HashMap<String, Sprite>();
        var triangles = new ArrayList<ModelTriangle>();
        Sprite material = null;
        for (String line : source.lines().toList()) {
            String[] fields = line.strip().split("\\s+", 2);
            if (fields.length < 2) continue;
            switch (fields[0]) {
                case "mtllib" -> materials.putAll(materials(resources, id, fields[1], textures));
                case "usemtl" -> material = materials.get(fields[1]);
                case "v" -> {
                    String[] values = fields[1].split("\\s+");
                    positions.add(new Position(number(values[0], 4), number(values[1], 4), number(values[2], 4)));
                }
                case "vt" -> {
                    String[] values = fields[1].split("\\s+");
                    double v = number(values[1], 4);
                    coordinates.add(new Uv(number(values[0], 4), flipV ? 1 - v : v));
                }
                case "f" -> {
                    var polygon = fields[1].split("\\s+");
                    if (polygon.length < 3 || polygon.length > MAX_POLYGON_VERTICES
                            || triangles.size() + polygon.length - 2 > MAX_TRIANGLES) return List.of();
                    var a = vertex(positions, coordinates, polygon[0], use);
                    var b = vertex(positions, coordinates, polygon[1], use);
                    for (int i = 2; i < polygon.length; i++) {
                        var c = vertex(positions, coordinates, polygon[i], use);
                        triangles.add(new ModelTriangle(a, b, c, material, ModelTriangle.shade(a, b, c)));
                        b = c;
                    }
                }
                default -> { }
            }
            if (positions.size() > MAX_VERTICES || coordinates.size() > MAX_VERTICES) return List.of();
        }
        return triangles;
    }

    private static Vertex vertex(List<Position> positions, List<Uv> coordinates, String value, ModelUse use) {
        var fields = value.split("/", -1);
        var position = positions.get(index(fields[0], positions.size()));
        var uv = fields.length >= 2 && !fields[1].isEmpty()
                ? coordinates.get(index(fields[1], coordinates.size())) : new Uv(0, 0);
        return new Vertex(position.x(), position.y(), position.z(), uv.u(), uv.v()).rotate(use.x(), use.y());
    }

    private static int index(String field, int length) {
        int index = Integer.parseInt(field);
        if (index == 0) throw new IllegalArgumentException("OBJ uses nonzero indices");
        return index < 0 ? length + index : index - 1;
    }

    private static double number(String field, double limit) {
        double value = Double.parseDouble(field);
        if (!Double.isFinite(value) || Math.abs(value) > limit) throw new IllegalArgumentException("OBJ value is out of range");
        return value;
    }

    private static Map<String, Sprite> materials(ResourceSource resources, ResourceLocation id, String path,
            Map<String, String> textures) throws IOException {
        // MTL files live beside the OBJ and their texture names are model texture slots.
        var mtl = BlockTextureResolver.location(id.getNamespace() + ":"
                + id.getPath().substring(0, id.getPath().lastIndexOf('/') + 1) + path);
        if (mtl == null || !mtl.getPath().endsWith(".mtl")) return Map.of();
        var source = read(resources, mtl, MAX_MTL_BYTES);
        if (source == null) return Map.of();
        var result = new HashMap<String, Sprite>();
        String name = null;
        for (String line : source.lines().toList()) {
            String[] fields = line.strip().split("\\s+", 2);
            if (fields.length != 2) continue;
            if (fields[0].equals("newmtl")) name = fields[1];
            if (fields[0].equals("map_Kd") && name != null) {
                var texture = BlockTextureResolver.texture(textures, fields[1]);
                if (texture != null) result.put(name, new Sprite(texture, OPAQUE_WHITE));
            }
        }
        return result;
    }

    private static String read(ResourceSource resources, ResourceLocation id, int maximumBytes) throws IOException {
        try (var input = resources.open(id)) {
            if (input == null) return null;
            byte[] bytes = input.readNBytes(maximumBytes + 1);
            return bytes.length > maximumBytes ? null : new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private record Position(double x, double y, double z) {}
    private record Uv(double u, double v) {}
}
