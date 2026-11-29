package dev.observatory.map;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;

/** Static rails and steps for Copycats+ ladders, which assemble their live models on the client. */
final class CopycatLadderPreview {
    private static final ResourceLocation LADDER = ResourceLocation.fromNamespaceAndPath("copycats", "copycat_ladder");
    private static final String BASE_TEXTURE = "copycats:block/copycat_base_0";
    private static final List<String> SIDES = List.of("up", "down", "north", "south", "east", "west");

    private CopycatLadderPreview() {}

    static boolean isLadder(ResourceLocation block) {
        return LADDER.equals(block);
    }

    static int turns(Map<String, String> properties) {
        return switch (properties.getOrDefault("facing", "north")) {
            case "south" -> 0;
            case "west" -> 1;
            case "east" -> 3;
            default -> 2;
        };
    }

    static JsonArray elements(Map<String, String> properties) {
        var elements = new JsonArray();
        if (enabled(properties, "rails")) {
            elements.add(box(2, 0, 0, 4, 16, 1));
            elements.add(box(12, 0, 0, 14, 16, 1));
        }
        if (enabled(properties, "steps")) {
            for (int y = 1; y < 16; y += 4) {
                elements.add(box(1, y, 0.1, 15, y + 2, 0.9));
            }
        }
        return elements;
    }

    private static boolean enabled(Map<String, String> properties, String part) {
        return Boolean.parseBoolean(properties.getOrDefault(part, "true"));
    }

    private static JsonObject box(double x0, double y0, double z0, double x1, double y1, double z1) {
        var element = new JsonObject();
        element.add("from", coordinates(x0, y0, z0));
        element.add("to", coordinates(x1, y1, z1));
        var faces = new JsonObject();
        for (String side : SIDES) {
            var face = new JsonObject();
            face.addProperty("texture", BASE_TEXTURE);
            faces.add(side, face);
        }
        element.add("faces", faces);
        return element;
    }

    private static JsonArray coordinates(double x, double y, double z) {
        var list = new JsonArray();
        list.add(x);
        list.add(y);
        list.add(z);
        return list;
    }
}
