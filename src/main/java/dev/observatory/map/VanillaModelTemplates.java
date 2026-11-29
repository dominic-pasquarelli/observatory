package dev.observatory.map;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.observatory.map.BlockTextureResolver.ModelUse;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;

/** Geometry-only parent templates for servers without the client asset pack. */
final class VanillaModelTemplates {
    private static final Set<String> FENCE_WOODS = Set.of("oak", "spruce", "birch", "jungle", "acacia", "dark_oak",
            "mangrove", "cherry", "bamboo", "crimson", "warped");
    private static final List<String> HORIZONTAL_SIDES = List.of("north", "east", "south", "west");

    private VanillaModelTemplates() {}

    static List<ModelUse> stateModels(ResourceLocation id, Map<String, String> properties) {
        if (!id.getNamespace().equals("minecraft")) return List.of();
        String path = id.getPath();
        int facing = switch (properties.getOrDefault("facing", "north")) {
            case "east" -> 1;
            case "south" -> 2;
            case "west" -> 3;
            default -> 0;
        };
        return switch (path) {
            case "ladder" -> List.of(use(path, facing, false));
            case "torch", "soul_torch", "kelp", "kelp_plant" -> List.of(use(path, 0, false));
            case "wall_torch", "soul_wall_torch" -> List.of(use(path, Math.floorMod(facing - 1, 4), false));
            case "redstone_torch", "redstone_wall_torch" -> List.of(use("false".equals(properties.get("lit"))
                    ? path + "_off" : path, path.contains("wall") ? Math.floorMod(facing - 1, 4) : 0, false));
            case "vine" -> vineStates(properties);
            case "tall_grass", "large_fern" -> List.of(use(path + ("upper".equals(properties.get("half"))
                    ? "_top" : "_bottom"), 0, false));
            case "cave_vines", "cave_vines_plant" -> List.of(use(path + ("true".equals(properties.get("berries"))
                    ? "_lit" : ""), 0, false));
            default -> fenceStates(path, properties, facing);
        };
    }

    private static ModelUse use(String path, int yTurns, boolean uvLocked) {
        return new ModelUse(ResourceLocation.withDefaultNamespace("block/" + path), 0, yTurns, uvLocked);
    }

    private static List<ModelUse> vineStates(Map<String, String> properties) {
        var parts = new ArrayList<ModelUse>();
        for (int turn = 0; turn < HORIZONTAL_SIDES.size(); turn++) {
            if ("true".equals(properties.get(HORIZONTAL_SIDES.get(turn)))) parts.add(use("vine", turn, turn != 0));
        }
        boolean ceiling = "true".equals(properties.get("up"));
        if (parts.isEmpty() && !ceiling && HORIZONTAL_SIDES.stream().allMatch(side -> "false".equals(properties.get(side)))
                && "false".equals(properties.get("up"))) {
            // The vanilla model shows every attachment face for the all-false state.
            for (int turn = 0; turn < HORIZONTAL_SIDES.size(); turn++) parts.add(use("vine", turn, turn != 0));
            ceiling = true;
        }
        if (ceiling) parts.add(new ModelUse(ResourceLocation.withDefaultNamespace("block/vine"), 3, 0, true));
        return parts;
    }

    private static List<ModelUse> fenceStates(String path, Map<String, String> properties, int facing) {
        int split = path.indexOf("_fence");
        if (split < 0 || fenceTexture(path.substring(0, split)) == null) return List.of();
        if (path.endsWith("_fence_gate")) {
            if (!FENCE_WOODS.contains(path.substring(0, split))) return List.of();
            String wall = "true".equals(properties.get("in_wall")) ? "_wall" : "";
            String open = "true".equals(properties.get("open")) ? "_open" : "";
            return List.of(use(path + wall + open, Math.floorMod(facing - 2, 4), true));
        }
        if (!path.endsWith("_fence")) return List.of();
        var parts = new ArrayList<ModelUse>();
        parts.add(use(path + "_post", 0, false));
        for (int turn = 0; turn < HORIZONTAL_SIDES.size(); turn++) {
            if ("true".equals(properties.get(HORIZONTAL_SIDES.get(turn)))) parts.add(use(path + "_side", turn, true));
        }
        return parts;
    }

    static JsonObject model(ResourceLocation id) {
        if (!id.getNamespace().equals("minecraft")) return null;
        var elements = new JsonArray();
        var textures = new JsonObject();
        switch (id.getPath()) {
            case "block/cube_all" -> {
                textures.addProperty("particle", "#all");
                for (Direction side : Direction.values()) textures.addProperty(name(side), "#all");
                elements.add(box(0, 0, 0, 16, 16, 16, side -> "#" + name(side), side -> true));
            }
            case "block/slab", "block/slab_top" -> {
                int bottom = id.getPath().equals("block/slab_top") ? 8 : 0;
                textures.addProperty("particle", "#side");
                elements.add(box(0, bottom, 0, 16, bottom + 8, 16, VanillaModelTemplates::stepTexture, side -> true));
            }
            case "block/stairs", "block/inner_stairs", "block/outer_stairs" -> {
                textures.addProperty("particle", "#side");
                stairs(elements, id.getPath());
            }
            case "block/template_wall_post" -> {
                textures.addProperty("particle", "#wall");
                elements.add(box(4, 0, 4, 12, 16, 12, side -> "#wall", side -> true));
            }
            case "block/template_wall_side", "block/template_wall_side_tall" -> {
                int height = id.getPath().equals("block/template_wall_side_tall") ? 16 : 14;
                textures.addProperty("particle", "#wall");
                elements.add(box(5, 0, 0, 11, height, 8, side -> "#wall", side -> side != Direction.SOUTH));
            }
            case "block/ladder" -> {
                textures.addProperty("texture", "minecraft:block/ladder");
                // Give the headless fallback open rungs even if the cutout sprite is absent.
                elements.add(ladderPiece(2, 0, 4, 16));
                elements.add(ladderPiece(12, 0, 14, 16));
                for (int rung = 1; rung < 16; rung += 4) {
                    elements.add(ladderPiece(1, rung, 2, rung + 2));
                    elements.add(ladderPiece(4, rung, 12, rung + 2));
                    elements.add(ladderPiece(14, rung, 15, rung + 2));
                }
            }
            case "block/torch", "block/wall_torch", "block/redstone_torch", "block/redstone_wall_torch",
                 "block/redstone_torch_off", "block/redstone_wall_torch_off", "block/soul_torch", "block/soul_wall_torch",
                 "block/template_torch", "block/template_torch_wall" -> torch(elements, textures, id.getPath());
            case "block/kelp", "block/kelp_plant" -> {
                textures.addProperty("cross", "minecraft:" + id.getPath());
                kelp(elements, id.getPath().equals("block/kelp_plant"));
            }
            case "block/vine" -> wallVine(elements, textures);
            case "block/short_grass", "block/fern", "block/tall_grass_bottom", "block/tall_grass_top",
                 "block/large_fern_bottom", "block/large_fern_top", "block/cave_vines", "block/cave_vines_lit",
                 "block/cave_vines_plant", "block/cave_vines_plant_lit", "block/weeping_vines",
                 "block/weeping_vines_plant", "block/twisting_vines", "block/twisting_vines_plant" ->
                    crossedPlant(elements, textures, id.getPath());
            default -> {
                if (!fenceModel(id.getPath(), elements, textures)) return null;
            }
        }

        var model = new JsonObject();
        model.add("elements", elements);
        model.add("textures", textures);
        return model;
    }

    private static JsonObject ladderPiece(int x0, int y0, int x1, int y1) {
        var element = box(x0, y0, 15.2, x1, y1, 15.2, side -> "#texture",
                side -> side == Direction.NORTH || side == Direction.SOUTH);
        element.addProperty("shade", false);
        return element;
    }

    private static void torch(JsonArray elements, JsonObject textures, String path) {
        boolean wall = path.contains("wall");
        String sprite = path.replace("wall_torch", "torch");
        if (!path.startsWith("block/template_")) textures.addProperty("torch", "minecraft:" + sprite);
        textures.addProperty("particle", "#torch");
        double x = wall ? 0 : 8;
        double y = wall ? 3.5 : 0;
        var shaft = solidBox(x - 1, y, 7, x + 1, y + 10, 9, "#torch");
        shaft.addProperty("shade", false);
        if (wall) rotate(shaft, 0, y, 8, "z", -22.5);
        elements.add(shaft);
    }

    private static void kelp(JsonArray elements, boolean stalk) {
        // Narrow crossed strips keep plants recognizable when no alpha texture is available.
        Predicate<Direction> faces = side -> side == Direction.NORTH || side == Direction.SOUTH;
        int height = stalk ? 16 : 11;
        for (int axis = 0; axis < 2; axis++) {
            var stem = box(7, 0, 8, 9, height, 8, side -> "#cross", faces);
            double angle = axis == 0 ? 45 : -45;
            rotate(stem, 8, 8, 8, "y", angle);
            elements.add(stem);
            for (int y = 3; y < height - 2; y += 4) {
                int start = ((y / 4 + axis) & 1) == 0 ? 3 : 9;
                int end = start == 3 ? 7 : 13;
                var leaf = box(start, y, 8, end, y + 2, 8, side -> "#cross", faces);
                rotate(leaf, 8, 8, 8, "y", angle);
                elements.add(leaf);
            }
        }
    }

    private static void wallVine(JsonArray elements, JsonObject textures) {
        textures.addProperty("plant", "minecraft:block/vine");
        elements.add(plantPiece(7, 2, 9, 16, .8));
        elements.add(plantPiece(3, 11, 7, 14, .8));
        elements.add(plantPiece(9, 7, 14, 10, .8));
        elements.add(plantPiece(4, 3, 7, 6, .8));
    }

    private static void crossedPlant(JsonArray elements, JsonObject textures, String path) {
        textures.addProperty("plant", "minecraft:" + path);
        boolean compact = path.equals("block/short_grass") || path.equals("block/fern");
        int height = compact ? 10 : 16;
        for (int angle : new int[]{-45, 45}) {
            for (var strip : List.of(plantPiece(7, 0, 9, height, 8), plantPiece(4, 3, 7, 6, 8),
                    plantPiece(9, 5, 12, 8, 8))) {
                rotate(strip, 8, 8, 8, "y", angle);
                elements.add(strip);
            }
        }
    }

    private static JsonObject plantPiece(double left, double bottom, double right, double top, double depth) {
        // Leave gaps in the silhouette even on a server without vanilla cutout textures.
        var element = box(left, bottom, depth, right, top, depth, side -> "#plant",
                side -> side == Direction.NORTH || side == Direction.SOUTH);
        element.addProperty("shade", false);
        for (var face : element.getAsJsonObject("faces").entrySet()) {
            face.getValue().getAsJsonObject().addProperty("tintindex", 0);
        }
        return element;
    }

    private static void rotate(JsonObject element, double x, double y, double z, String axis, double angle) {
        var rotation = new JsonObject();
        rotation.add("origin", point(x, y, z));
        rotation.addProperty("axis", axis);
        rotation.addProperty("angle", angle);
        element.add("rotation", rotation);
    }

    private static boolean fenceModel(String path, JsonArray elements, JsonObject textures) {
        if (path.equals("block/fence_post") || path.equals("block/fence_side")) {
            fenceParts(elements, path.endsWith("_post"));
        } else if (path.startsWith("block/template_fence_gate")) {
            gate(elements, path.contains("_wall"), path.endsWith("_open"));
        } else {
            int split = path.indexOf("_fence");
            if (split < "block/".length()) return false;
            var texture = fenceTexture(path.substring("block/".length(), split));
            if (texture == null) return false;
            textures.addProperty("texture", texture);
            switch (path.substring(split)) {
                case "_fence_post" -> fenceParts(elements, true);
                case "_fence_side" -> fenceParts(elements, false);
                case "_fence_gate", "_fence_gate_open", "_fence_gate_wall", "_fence_gate_wall_open" ->
                        gate(elements, path.contains("_wall"), path.endsWith("_open"));
                default -> { return false; }
            }
        }
        textures.addProperty("particle", "#texture");
        return true;
    }

    private static String fenceTexture(String wood) {
        if (wood.equals("nether_brick")) return "minecraft:block/nether_bricks";
        return FENCE_WOODS.contains(wood) ? "minecraft:block/" + wood + "_planks" : null;
    }

    private static void fenceParts(JsonArray elements, boolean post) {
        if (post) {
            elements.add(solidBox(6, 0, 6, 10, 16, 10, "#texture"));
            return;
        }
        for (int y : new int[]{6, 12}) {
            elements.add(box(7, y, 0, 9, y + 3, 9, side -> "#texture", side -> side != Direction.SOUTH));
        }
    }

    private static void gate(JsonArray elements, boolean inWall, boolean open) {
        int y = inWall ? -3 : 0;
        for (int x : new int[]{0, 14}) {
            elements.add(solidBox(x, 5 + y, 7, x + 2, 16 + y, 9, "#texture"));
        }
        if (open) {
            for (int x : new int[]{0, 14}) {
                elements.add(solidBox(x, 6 + y, 13, x + 2, 15 + y, 15, "#texture"));
                for (int height : new int[]{6, 12}) {
                    elements.add(box(x, height + y, 9, x + 2, height + y + 3, 13, side -> "#texture",
                            side -> side.getAxis() != Direction.Axis.Z));
                }
            }
        } else {
            elements.add(solidBox(6, 6 + y, 7, 10, 15 + y, 9, "#texture"));
            for (int x : new int[]{2, 10}) {
                for (int height : new int[]{6, 12}) {
                    elements.add(box(x, height + y, 7, x + 4, height + y + 3, 9, side -> "#texture",
                            side -> side.getAxis() != Direction.Axis.X));
                }
            }
        }
    }

    private static void stairs(JsonArray elements, String shape) {
        // The reference model climbs east. Its inner treads also rise in the southwest cell,
        // and the outer form only rises in the southeast cell.
        for (int x = 0; x < 2; x++) {
            for (int y = 0; y < 2; y++) {
                for (int z = 0; z < 2; z++) {
                    if (stairCell(shape, x, y, z)) addStairCell(elements, shape, x, y, z);
                }
            }
        }
    }

    private static void addStairCell(JsonArray elements, String shape, int x, int y, int z) {
        elements.add(box(x * 8, y * 8, z * 8, (x + 1) * 8, (y + 1) * 8, (z + 1) * 8,
                VanillaModelTemplates::stepTexture,
                side -> !stairCell(shape, x + side.getStepX(), y + side.getStepY(), z + side.getStepZ())));
    }

    private static boolean stairCell(String shape, int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0 || x > 1 || y > 1 || z > 1) return false;
        if (y == 0) return true;
        return switch (shape) {
            case "block/inner_stairs" -> x == 1 || z == 1;
            case "block/outer_stairs" -> x == 1 && z == 1;
            default -> x == 1;
        };
    }

    private static String stepTexture(Direction side) {
        return switch (side) {
            case UP -> "#top";
            case DOWN -> "#bottom";
            default -> "#side";
        };
    }

    private static JsonObject solidBox(double x0, double y0, double z0, double x1, double y1, double z1, String texture) {
        return box(x0, y0, z0, x1, y1, z1, side -> texture, side -> true);
    }

    private static JsonObject box(double x0, double y0, double z0, double x1, double y1, double z1,
            Function<Direction, String> texture, Predicate<Direction> exposed) {
        var faces = new JsonObject();
        for (Direction side : Direction.values()) {
            if (!exposed.test(side)) continue;
            var face = new JsonObject();
            face.addProperty("texture", texture.apply(side));
            faces.add(name(side), face);
        }
        var element = new JsonObject();
        element.add("from", point(x0, y0, z0));
        element.add("to", point(x1, y1, z1));
        element.add("faces", faces);
        return element;
    }

    private static JsonArray point(double x, double y, double z) {
        var point = new JsonArray(3);
        point.add(x);
        point.add(y);
        point.add(z);
        return point;
    }

    private static String name(Direction side) {
        return side.name().toLowerCase(Locale.ROOT);
    }
}
