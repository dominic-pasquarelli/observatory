package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class MapMaterialsTest {
    @Test
    void assignsInheritedBlockTexturesToRotatedFacesAndSharesSpriteLayers() throws IOException {
        var fixture = new Assets();
        fixture.json("test:blockstates/log.json", """
                {"variants":{
                  "axis=y":{"model":"test:block/log"},
                  "axis=x":{"model":"test:block/log","x":90,"y":90}
                }}
                """);
        fixture.json("test:models/block/log.json", """
                {"parent":"test:block/column","textures":{"end":"#cap","cap":"test:block/cap","side":"test:block/bark"}}
                """);
        fixture.json("test:models/block/column.json", """
                {"elements":[{"from":[0,0,0],"to":[16,16,16],"faces":{
                  "up":{"texture":"#end"},"down":{"texture":"#end"},
                  "west":{"texture":"#side"},"east":{"texture":"#side"},
                  "north":{"texture":"#side"},"south":{"texture":"#side"}
                }}]}
                """);
        fixture.png("test:textures/block/bark.png", 1, 0xff856432);
        fixture.png("test:textures/block/cap.png", 1, 0xd0bf823e);

        var map = fixture.materials();
        var keys = new LinkedHashSet<>(Arrays.asList("test:log[axis=x]", "test:log[axis=y]", "test:absent"));
        var encoded = map.json(keys);
        var bank = bank(encoded);
        assertSame(encoded, map.json(keys));
        assertEquals(1, bank.get("schemaVersion").getAsInt());
        assertEquals(2, bank.getAsJsonArray("textures").size());
        assertArrayEquals(new int[]{0, 0, 1, 1, 0, 0}, sides(bank, "test:log[axis=x]"));
        assertArrayEquals(new int[]{1, 1, 0, 0, 0, 0}, sides(bank, "test:log[axis=y]"));
        assertArrayEquals(new byte[]{(byte) 0xbf, (byte) 0x82, 0x3e, (byte) 0xd0},
                Arrays.copyOf(sprite(bank, 1), 4));
        assertFalse(bank.getAsJsonObject("materials").has("test:absent"));
    }

    @Test
    void usesMatchingMultipartAndCropsDeclaredAnimationFrame() throws IOException {
        var fixture = new Assets();
        fixture.json("test:blockstates/lamp.json", """
                {"multipart":[
                  {"when":{"lit":"false"},"apply":{"model":"test:block/unlit"}},
                  {"when":{"AND":[{"lit":"true"},{"facing":"east|west"}]},"apply":[{"model":"test:block/lit"}]}
                ]}
                """);
        fixture.json("test:models/block/lit.json", """
                {"textures":{"particle":"test:block/lit"}}
                """);
        fixture.json("test:textures/block/lit.png.mcmeta", """
                {"animation":{"frames":[{"index":1,"time":2},0]}}
                """);
        fixture.png("test:textures/block/lit.png", 2, 0xff524437, 0xffe8c730);

        var bank = bank(fixture.materials().json(Set.of("test:lamp[facing=east,lit=true]")));
        assertArrayEquals(new int[]{0, 0, 0, 0, 0, 0}, sides(bank, "test:lamp[facing=east,lit=true]"));
        var rgba = sprite(bank, 0);
        assertEquals(16 * 16 * 4, rgba.length);
        assertArrayEquals(new byte[]{(byte) 0xe8, (byte) 0xc7, 0x30, (byte) 0xff}, Arrays.copyOf(rgba, 4));
        assertArrayEquals(Arrays.copyOf(rgba, 4), Arrays.copyOfRange(rgba, rgba.length - 4, rgba.length));
    }

    @Test
    void publishesInstalledLilyPadAsATexturedPlaneInBlockCoordinates() throws IOException {
        var fixture = new Assets();
        fixture.json("minecraft:blockstates/lily_pad.json", """
                {"variants":{"":{"model":"test:block/pad"}}}
                """);
        fixture.json("test:models/block/pad.json", """
                {"textures":{"pad":"test:block/pad"},"elements":[{
                  "from":[0,0.25,0],"to":[16,0.25,16],
                  "faces":{"up":{"texture":"#pad"},"down":{"texture":"#pad"}}
                }]}
                """);
        fixture.png("test:textures/block/pad.png", 1, 0xff3c762f);
        var bank = bank(fixture.materials().json(Set.of("minecraft:lily_pad")));
        var model = bank.getAsJsonObject("models").get("minecraft:lily_pad").getAsString();
        var data = ByteBuffer.wrap(Base64.getDecoder().decode(model)).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(4 * 17 * Float.BYTES, data.remaining());
        for (int triangle = 0; triangle < 4; triangle++) {
            int start = triangle * 17 * Float.BYTES;
            for (int vertex = 0; vertex < 3; vertex++) {
                assertEquals(1f / 64, data.getFloat(start + (vertex * 5 + 1) * Float.BYTES));
            }
            assertEquals(0f, data.getFloat(start + 15 * Float.BYTES));
        }
    }

    @Test
    void preservesInvisibleRailingsWithoutHidingMissingModels() throws IOException {
        var fixture = new Assets();
        fixture.json("i_architecture:blockstates/metal_railing.json", """
                {"multipart":[{"when":{"north":"true"},"apply":{"model":"test:block/rail"}}]}
                """);
        fixture.json("test:models/block/rail.json", """
                {"textures":{"rail":"test:block/rail"},"elements":[{
                  "from":[0,4,0],"to":[16,6,2],"faces":{"south":{"texture":"#rail"}}
                }]}
                """);
        fixture.png("test:textures/block/rail.png", 1, 0xffb59c55);
        String emptyRail = "i_architecture:metal_railing[north=false]";
        String visibleRail = "i_architecture:metal_railing[north=true]";
        String missing = "i_architecture:missing_model";
        var bank = bank(fixture.materials().json(Set.of(emptyRail, visibleRail, missing)));
        var models = bank.getAsJsonObject("models");
        assertEquals("", models.get(emptyRail).getAsString());
        assertTrue(Base64.getDecoder().decode(models.get(visibleRail).getAsString()).length > 0);
        assertFalse(models.has(missing));
    }

    @Test
    void exposesStillWaterWhenAKelpCellReplacesTheOnlyObservedWaterBlock() throws IOException {
        var fixture = new Assets();
        fixture.png("minecraft:textures/block/water_still.png", 1, 0xb0adbbc8);
        var bank = bank(fixture.materials().json(Set.of("minecraft:kelp[age=17]")));
        assertArrayEquals(new int[]{0, 0, 0, 0, 0, 0}, sides(bank, "minecraft:water[level=0]"));
        assertEquals(0xb0, Byte.toUnsignedInt(sprite(bank, 0)[3]));
    }

    @Test
    void publishesTintedCutoutGeometryFromAnInstalledVineModel() throws IOException {
        var fixture = new Assets();
        fixture.json("minecraft:blockstates/vine.json", """
                {"multipart":[
                  {"when":{"north":"true"},"apply":{"model":"test:block/plant"}},
                  {"when":{"east":"true"},"apply":{"model":"test:block/plant","y":90}}
                ]}
                """);
        fixture.json("test:models/block/plant.json", """
                {"elements":[{"from":[0,0,1],"to":[16,16,1],"shade":false,
                  "faces":{"north":{"texture":"test:block/cutout","tintindex":0},
                           "south":{"texture":"test:block/cutout","tintindex":0}}}]}
                """);
        fixture.png("test:textures/block/cutout.png", 2, 0x00ffffff, 0xffffffff);
        var key = "minecraft:vine[east=true,north=false,south=false,up=false,west=false]";
        var bank = bank(fixture.materials().json(Set.of(key)));
        var model = bank.getAsJsonObject("models").get(key).getAsString();
        var data = ByteBuffer.wrap(Base64.getDecoder().decode(model)).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(4 * 17 * Float.BYTES, data.remaining());
        for (int triangle = 0; triangle < 4; triangle++) {
            int offset = triangle * 17 * Float.BYTES;
            for (int vertex = 0; vertex < 3; vertex++) assertEquals(15f / 16, data.getFloat(offset + vertex * 5 * Float.BYTES));
            assertEquals(0f, data.getFloat(offset + 15 * Float.BYTES));
        }
        var rgba = sprite(bank, 0);
        assertEquals(0, rgba[3]);
        assertArrayEquals(new byte[]{0x77, (byte) 0xab, 0x2f, (byte) 0xff}, Arrays.copyOfRange(rgba, rgba.length - 4, rgba.length));
    }

    @Test
    void readsEachDefinitionOnceAndRemembersMissingFiles() throws IOException {
        var fixture = new Assets();
        fixture.json("test:blockstates/log.json", """
                {"variants":{"axis=y":{"model":"test:block/log"},"axis=x":{"model":"test:block/log","x":90,"y":90}}}
                """);
        fixture.json("test:models/block/log.json", """
                {"elements":[{"from":[0,0,0],"to":[16,16,16],"faces":{"up":{"texture":"#end"}}}],
                 "textures":{"end":"test:block/cap"}}
                """);
        fixture.png("test:textures/block/cap.png", 1, 0xd0bf823e);
        var map = fixture.materials();
        var first = bank(map.json(new LinkedHashSet<>(List.of("test:log[axis=x]", "test:log[axis=y]", "test:absent"))));
        var second = bank(map.json(new LinkedHashSet<>(List.of("test:log[axis=y]", "test:absent", "test:other"))));
        assertArrayEquals(sides(first, "test:log[axis=y]"), sides(second, "test:log[axis=y]"));

        // Every state of a block shares one definition, and a missing definition is not searched for again.
        assertEquals(1, fixture.opened("test:blockstates/log.json"));
        assertEquals(1, fixture.opened("test:models/block/log.json"));
        assertEquals(1, fixture.opened("test:blockstates/absent.json"));
        assertEquals(1, fixture.opened("test:textures/block/cap.png"));
    }

    private static JsonObject bank(HttpPayload json) {
        return JsonParser.parseString(new String(json.bytes(), StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private static int[] sides(JsonObject bank, String key) {
        return bank.getAsJsonObject("materials").getAsJsonArray(key).asList().stream()
                .mapToInt(element -> element.getAsInt()).toArray();
    }

    private static byte[] sprite(JsonObject bank, int index) {
        return Base64.getDecoder().decode(bank.getAsJsonArray("textures").get(index).getAsString());
    }

    private static final class Assets {
        private final Map<String, byte[]> files = new HashMap<>();
        private final Map<String, Integer> opens = new java.util.concurrent.ConcurrentHashMap<>();

        int opened(String id) { return opens.getOrDefault(id, 0); }

        void json(String id, String json) {
            files.put(id, json.getBytes(StandardCharsets.UTF_8));
        }

        void png(String id, int height, int... colors) throws IOException {
            var image = new BufferedImage(1, height, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < height; y++) image.setRGB(0, y, colors[y]);
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(image, "png", bytes);
            files.put(id, bytes.toByteArray());
        }

        MapMaterials materials() {
            return new MapMaterials(id -> {
                opens.merge(id.toString(), 1, Integer::sum);
                byte[] data = files.get(id.toString());
                return data == null ? null : new ByteArrayInputStream(data);
            });
        }
    }
}
