package dev.observatory.palette.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParseException;
import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.WallPattern.Style;
import java.util.List;
import org.junit.jupiter.api.Test;

class SiteJsonTest {
    private static final Entry SPRUCE = new Entry("minecraft:spruce_planks", 0x6B5030);
    private static final Entry DARK_OAK = new Entry("minecraft:dark_oak_planks", 0x432B14);

    private static SitePlan sample() {
        var guide = StyleGuide.empty("Airship").withTrim(2).withRing(1).withPreset(Preset.BRICK).withScale(2).withSwap(true)
                .withMaterial(Role.BASE, new Material.Mix(List.of(SPRUCE, DARK_OAK), List.of(70, 30), Style.FADE, 9, 0.5))
                .withMaterial(Role.TRIM, new Material.Single(DARK_OAK))
                .withMaterial(Role.PATTERN, new Material.Gradient(List.of(SPRUCE, DARK_OAK), Style.BLEND, 3, SiteBox.Axis.Z, true));
        return SitePlan.of("Lower deck", "sable:123e4567-e89b-12d3-a456-426614174000", new SiteBox(20_000_000, 60, -20_000_010, 20_000_015, 61, -20_000_000), guide)
                .withKept("create:shaft", true).withPlane(Plane.FLOOR).withBlend(80).withRamp(Ramp.NORTH).withSeed(42)
                .painted(20_000_001, 60, -20_000_001, Paint.KEEP).painted(20_000_002, 61, -20_000_002, Paint.role(Role.ACCENT))
                .painted(20_000_003, 60, -20_000_003, Paint.block(SPRUCE)).painted(20_000_004, 60, -20_000_004, Paint.LEAVE)
                .painted(20_000_005, 60, -20_000_005, Paint.AUTO);
    }

    @Test
    void plansRoundTrip() {
        SitePlan plan = sample();
        var baseline = SiteCapture.read(plan.box(), (x, y, z) -> x % 3 == 0 ? null
                : new SiteCapture.Reader.Block(y == 60 ? "minecraft:oak_planks" : "create:shaft", y == 60));
        var book = new SiteJson.Book(List.of(new SiteJson.Saved(plan, baseline), new SiteJson.Saved(plan.withName("Upper deck"), null)), 1);
        var decoded = SiteJson.decodeBook(SiteJson.encodeBook(book));
        assertEquals(book, decoded);
    }

    @Test
    void packsRoundTrip() {
        var packs = List.of(sample().guide(), StyleGuide.empty("Plain"));
        assertEquals(packs, SiteJson.decodePacks(SiteJson.encodePacks(packs)));
    }

    @Test
    void newerFormatsAndBrokenDocumentsAreRefused() {
        assertThrows(JsonParseException.class, () -> SiteJson.decodeBook("{\"format\":2,\"plans\":[]}"));
        assertThrows(RuntimeException.class, () -> SiteJson.decodeBook("{not json"));
        assertThrows(JsonParseException.class, () -> SiteJson.decodePacks("[]"));
    }

    @Test
    void brokenEntriesAreSkippedNotFatal() {
        String text = "{\"format\":1,\"active\":9,\"plans\":["
                + "{\"name\":\"Too big\",\"frame\":\"world:x\",\"box\":[0,0,0,500,0,0]},"
                + "{\"name\":\"Ok\",\"frame\":\"world:x\",\"box\":[0,0,0,3,0,3],\"keep\":[\"Not An Id\",\"minecraft:stone\"],"
                + "\"paint\":[[1,0,1,\"style:nonsense\"],[9,0,9,\"keep\"],[2,0,2,\"block:minecraft:oak_planks#A2834F\"],[\"x\"]],"
                + "\"guide\":{\"materials\":{\"base\":{\"kind\":\"single\",\"block\":{\"id\":\"BAD\",\"color\":\"#000000\"}},"
                + "\"trim\":{\"kind\":\"mix\",\"blocks\":[{\"id\":\"minecraft:stone\",\"color\":\"#7F7F7F\",\"share\":500}]}}}}]}";
        var book = SiteJson.decodeBook(text);
        assertEquals(1, book.sites().size());
        assertEquals(0, book.active());
        SitePlan plan = book.current().plan();
        assertEquals(java.util.Set.of("minecraft:stone"), plan.keep());
        assertEquals(1, plan.paint().size(), "Only the in-box block paint survives");
        assertTrue(plan.guide().materials().isEmpty());
    }

    @Test
    void planCountIsCapped() {
        var sites = new java.util.ArrayList<SiteJson.Saved>();
        for (int i = 0; i < 40; i++) sites.add(new SiteJson.Saved(sample(), null));
        assertEquals(SiteJson.MAX_PLANS, SiteJson.decodeBook(SiteJson.encodeBook(new SiteJson.Book(sites, 0))).sites().size());
    }

    @Test
    void aBaselineThatDoesNotFillTheBoxIsDropped() {
        SitePlan plan = sample();
        String text = SiteJson.encodeBook(new SiteJson.Book(List.of(new SiteJson.Saved(plan, null)), 0))
                .replace("\"paint\"", "\"baseline\":{\"ids\":[\"minecraft:air\"],\"runs\":[0,5]},\"paint\"");
        assertEquals(null, SiteJson.decodeBook(text).current().baseline());
    }
}
