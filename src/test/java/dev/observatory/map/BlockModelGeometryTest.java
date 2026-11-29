package dev.observatory.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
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

    private static BlockTextureResolver resolver(Map<String, String> definitions) {
        return new BlockTextureResolver(id -> {
            var json = definitions.get(id.toString());
            return json == null ? null : new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
        });
    }
}
