package dev.observatory.map;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;

/** Geometry-only parent templates for servers without the client asset pack. */
final class VanillaModelTemplates {
    private VanillaModelTemplates() {}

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
            default -> { return null; }
        }

        var model = new JsonObject();
        model.add("elements", elements);
        model.add("textures", textures);
        return model;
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

    private static JsonObject box(int x0, int y0, int z0, int x1, int y1, int z1,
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

    private static JsonArray point(int x, int y, int z) {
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
