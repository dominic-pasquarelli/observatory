package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class BlockModelGeometryTest {
    @Test
    void rotatesAnInheritedThinPlaneAndKeepsItsAuthoredUvs() {
        var resolver = resolver(Map.of(
                "test:blockstates/pad.json", """
                        {"variants":{"facing=east":[{"model":"test:block/pad","x":90,"y":90}]}}
                        """,
                "test:models/block/pad.json", """
                        {"parent":"test:block/plane","textures":{"pad":"test:block/pad"}}
                        """,
                "test:models/block/plane.json", """
                        {"textures":{"face":"#pad"},"elements":[{
                          "from":[4,2,3],"to":[12,2,13],"faces":{
                            "up":{"uv":[2,4,12,14],"rotation":90,"texture":"#face"}
                          }
                        }]}
                        """));

        var triangles = resolver.modelTriangles("test:pad[facing=east]");
        assertEquals(2, triangles.size());
        var triangle = triangles.getFirst();
        assertEquals("test:block/pad", triangle.sprite().id().toString());
        assertEquals(new ModelTriangle.Vertex(.125, .1875, .25, .125, .875), triangle.a());
        assertEquals(new ModelTriangle.Vertex(.125, .8125, .25, .75, .875), triangle.b());
        assertEquals(new ModelTriangle.Vertex(.125, .8125, .75, .75, .25), triangle.c());
        assertEquals(.56, triangle.shade(), 1e-9);
    }

    @Test
    void matchesMultipartConditionsAndRotatesAuthoredElementsAroundTheirPivot() {
        var resolver = resolver(Map.of(
                "test:blockstates/duct.json", """
                        {"multipart":[
                          {"apply":{"model":"test:block/duct"}},
                          {"when":{"east":"true"},"apply":{"model":"test:block/branch"}},
                          {"when":{"west":"true"},"apply":{"model":"test:block/unselected"}}
                        ]}
                        """,
                "test:models/block/duct.json", """
                        {"elements":[{"from":[0,0,0],"to":[4,8,8],"shade":false,
                          "rotation":{"axis":"z","origin":[8,8,8],"angle":22.5,"rescale":true},
                          "faces":{"north":{"texture":"test:block/duct"}}
                        }]}
                        """,
                "test:models/block/branch.json", """
                        {"parent":"test:block/duct","textures":{"unused":"test:block/branch"}}
                        """,
                "test:models/block/unselected.json", """
                        {"parent":"test:block/duct"}
                        """));

        var triangles = resolver.modelTriangles("test:duct[east=true,west=false]");
        assertEquals(4, triangles.size());
        var triangle = triangles.getFirst();
        assertEquals(.25, triangle.a().x(), 1e-9);
        assertEquals(.5 - .25 * Math.tan(Math.PI / 8), triangle.a().y(), 1e-9);
        assertEquals(.75, triangle.a().u());
        assertEquals(.5, triangle.a().v());
        assertEquals(1, triangle.shade());
        assertNull(resolver.modelTriangles("test:missing"));
    }

    @Test
    void keepsAMultipartRailingInvisibleOnlyWhenItsObservedConditionsDisableEveryPart() {
        var resolver = resolver(Map.of(
                "i_architecture:blockstates/test_rail.json", """
                        {"multipart":[
                          {"when":{"east":"true"},"apply":{"model":"test:block/rail"}},
                          {"when":{"OR":[{"north":"true"},{"south":"true"}]},"apply":{"model":"test:block/rail"}}
                        ]}
                        """,
                "test:models/block/rail.json", """
                        {"elements":[{"from":[1,1,1],"to":[2,2,2],"faces":{"up":{"texture":"test:block/metal"}}}]}
                        """));

        assertTrue(resolver.modelTriangles("i_architecture:test_rail[east=false,north=false,south=false]").isEmpty());
        assertEquals(2, resolver.modelTriangles("i_architecture:test_rail[east=false,north=true,south=false]").size());
        assertNull(resolver.modelTriangles("i_architecture:test_rail[east=false,north=false]"));
    }

    @Test
    void uvLockKeepsAClippedTreadTextureInWorldOrientationDuringAQuarterTurn() {
        var resolver = resolver(Map.of(
                "test:blockstates/tread.json", """
                        {"variants":{"facing=east":{"model":"test:block/tread","y":90,"uvlock":true}}}
                        """,
                "test:models/block/tread.json", """
                        {"elements":[{"from":[0,8,0],"to":[8,8,16],"faces":{"up":{"texture":"test:block/metal"}}}]}
                        """));

        var triangle = resolver.modelTriangles("test:tread[facing=east]").getFirst();
        assertEquals(new ModelTriangle.Vertex(1, .5, 0, 1, 0), triangle.a());
        assertEquals(new ModelTriangle.Vertex(0, .5, 0, 0, 0), triangle.b());
        assertEquals(new ModelTriangle.Vertex(0, .5, .5, 0, .5), triangle.c());
    }

    @Test
    void resolvesDedicatedServerParentShapesAndOnlyOptimizesOpaqueCubeAllModels() {
        var resolver = resolver(Map.of(
                "i_architecture:models/block/sample_slab.json", """
                        {"parent":"minecraft:block/slab_top",
                         "textures":{"top":"test:block/sample","bottom":"test:block/sample","side":"test:block/sample"}}
                        """,
                "i_architecture:models/block/sample_plate.json", """
                        {"parent":"minecraft:block/cube_all","textures":{"all":"test:block/sample"}}
                        """,
                "i_architecture:models/block/sample_glass.json", """
                        {"parent":"minecraft:block/cube_all","textures":{"all":"test:block/sample"}}
                        """));

        var slab = resolver.modelTriangles("i_architecture:sample_slab");
        assertEquals(12, slab.size());
        assertTrue(slab.stream().allMatch(triangle -> triangle.a().y() >= .5));
        assertTrue(resolver.usesOpaqueCube("i_architecture:sample_plate"));
        assertFalse(resolver.usesOpaqueCube("i_architecture:sample_glass"));
        assertFalse(resolver.usesOpaqueCube("i_architecture:sample_slab"));
    }

    @Test
    void headlessLadderKeepsItsRungsOpenAndRotatesThemToTheObservedSide() {
        var resolver = resolver(Map.of());
        var north = resolver.modelTriangles("minecraft:ladder[facing=north,waterlogged=false]");
        var east = resolver.modelTriangles("minecraft:ladder[facing=east,waterlogged=false]");
        assertFalse(north.isEmpty());
        assertEquals(north.size(), east.size());
        assertTrue(vertices(north).allMatch(point -> point.z() == .95));
        assertTrue(vertices(east).allMatch(point -> Math.abs(point.x() - .05) < 1e-9));
        var center = north.stream().filter(triangle -> Stream.of(triangle.a(), triangle.b(), triangle.c())
                .allMatch(point -> point.x() >= .25 && point.x() <= .75)).toList();
        assertFalse(center.isEmpty());
        assertTrue(vertices(center).allMatch(point -> point.y() > 0 && point.y() < 1));
    }

    @Test
    void headlessWallTorchUsesItsMountAndUnlitSpriteAndKelpStaysNarrow() {
        var resolver = resolver(Map.of());
        var torch = resolver.modelTriangles("minecraft:redstone_wall_torch[facing=north,lit=false]");
        assertFalse(torch.isEmpty());
        assertTrue(torch.stream().allMatch(triangle -> triangle.sprite().id().getPath().equals("block/redstone_torch_off")));
        assertTrue(vertices(torch).allMatch(point -> point.x() >= 7.0 / 16 && point.x() <= 9.0 / 16));
        assertTrue(vertices(torch).mapToDouble(ModelTriangle.Vertex::y).min().orElseThrow() > 0);

        var kelp = resolver.modelTriangles("minecraft:kelp_plant");
        assertFalse(kelp.isEmpty());
        assertTrue(vertices(kelp).allMatch(point -> point.x() > .25 && point.x() < .75 && point.z() > .25 && point.z() < .75));
        assertEquals(1.0, vertices(kelp).mapToDouble(ModelTriangle.Vertex::y).max().orElseThrow());
    }

    @Test
    void headlessFencesAndGatesUseOnlyTheirActualConnections() {
        var resolver = resolver(Map.of());
        var fence = resolver.modelTriangles("minecraft:oak_fence[east=true,north=true,south=false,waterlogged=true,west=false]");
        assertTrue(vertices(fence).anyMatch(point -> point.x() == 1));
        assertTrue(vertices(fence).anyMatch(point -> point.z() == 0));
        assertTrue(vertices(fence).allMatch(point -> point.x() >= 6.0 / 16 && point.z() <= 10.0 / 16));

        var gate = resolver.modelTriangles("minecraft:oak_fence_gate[facing=south,in_wall=true,open=true,powered=false]");
        assertTrue(vertices(gate).allMatch(point -> point.x() <= 2.0 / 16 || point.x() >= 14.0 / 16));
        assertEquals(13.0 / 16, vertices(gate).mapToDouble(ModelTriangle.Vertex::y).max().orElseThrow());
    }

    @Test
    void headlessVinesUseTheirObservedAttachmentPlanes() {
        var resolver = resolver(Map.of());
        String corner = "minecraft:vine[east=true,north=true,south=false,up=true,west=false]";
        var triangles = resolver.modelTriangles(corner);
        long north = triangles.stream().filter(triangle -> vertices(List.of(triangle))
                .allMatch(point -> Math.abs(point.z() - .05) < 1e-9)).count();
        long east = triangles.stream().filter(triangle -> vertices(List.of(triangle))
                .allMatch(point -> Math.abs(point.x() - .95) < 1e-9)).count();
        long ceiling = triangles.stream().filter(triangle -> vertices(List.of(triangle))
                .allMatch(point -> Math.abs(point.y() - .95) < 1e-9)).count();
        assertTrue(north > 0);
        assertEquals(north, east);
        assertEquals(north, ceiling);
        assertEquals(north + east + ceiling, triangles.size());
        assertTrue(triangles.stream().allMatch(triangle -> triangle.sprite().tint() == 0x77ab2f));

        String noAttachment = "minecraft:vine[east=false,north=false,south=false,up=false,west=false]";
        assertEquals(north * 5, resolver.modelTriangles(noAttachment).size());
    }

    @Test
    void crossedPlantFallbackUsesNarrowPlanesAndTheObservedHalfOrBerries() {
        var resolver = resolver(Map.of());
        var sprites = Map.of("short_grass", "short_grass", "fern", "fern",
                "tall_grass[half=lower]", "tall_grass_bottom", "tall_grass[half=upper]", "tall_grass_top",
                "large_fern[half=lower]", "large_fern_bottom", "large_fern[half=upper]", "large_fern_top",
                "cave_vines[age=1,berries=true]", "cave_vines_lit", "cave_vines_plant[berries=false]", "cave_vines_plant",
                "weeping_vines", "weeping_vines", "twisting_vines_plant", "twisting_vines_plant");
        sprites.forEach((state, sprite) -> {
            var key = "minecraft:" + state;
            assertTrue(BlockMaterials.hasPreviewModel(key), key);
            var triangles = resolver.modelTriangles(key);
            assertFalse(triangles.isEmpty(), key);
            assertTrue(triangles.stream().allMatch(triangle -> triangle.sprite().id().getPath().equals("block/" + sprite)));
            assertTrue(vertices(triangles).allMatch(point -> point.x() > .25 && point.x() < .75
                    && point.z() > .25 && point.z() < .75), key);
        });
        assertFalse(BlockMaterials.hasPreviewModel("test:vine"));
        assertFalse(BlockMaterials.hasPreviewModel("minecraft:grass_block[snowy=false]"));
    }

    private static Stream<ModelTriangle.Vertex> vertices(List<ModelTriangle> triangles) {
        return triangles.stream().flatMap(triangle -> Stream.of(triangle.a(), triangle.b(), triangle.c()));
    }

    private static BlockTextureResolver resolver(Map<String, String> definitions) {
        return new BlockTextureResolver(id -> {
            var json = definitions.get(id.toString());
            return json == null ? null : new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
        });
    }
}
