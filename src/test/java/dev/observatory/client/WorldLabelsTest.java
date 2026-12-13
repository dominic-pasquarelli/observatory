package dev.observatory.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.observatory.client.WorldLabels.Label;
import dev.observatory.client.WorldLabels.Placed;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

/** The camera stands at y 64 and, with no rotation, looks along negative z with x to its right. */
class WorldLabelsTest {
    private static final Vec3 CAMERA = new Vec3(0, 64, 0);
    private static final Quaternionf AHEAD = new Quaternionf();

    private static Label label(double x, double y, double z, String text) { return new Label(x, y, z, text, 0xFFFFFF, false); }

    private static List<Placed> arrange(List<Label> labels) {
        return WorldLabels.arrange(labels, CAMERA, AHEAD, text -> text.length() * 6);
    }

    private static List<String> texts(List<Placed> placed) { return placed.stream().map(spot -> spot.label().text()).toList(); }

    @Test void labelsOutOfRangeOrBehindTheCameraAreDroppedAndTheRestRunNearestFirst() {
        var shown = arrange(List.of(label(0, 64, -20, "far"), label(0, 64, -WorldLabels.RANGE - 1, "gone"),
                label(8, 64, -3, "near"), label(0, 64, 5, "behind")));
        assertEquals(List.of("near", "far"), texts(shown));
    }

    @Test void theNearestLabelsWinWhenThereAreTooMany() {
        var labels = new ArrayList<Label>();
        for (int index = 0; index < WorldLabels.MAX_SHOWN + 5; index++) labels.add(label(0, 64, -3 - index * 0.9, "n" + index));
        var shown = arrange(labels.reversed());
        assertEquals(WorldLabels.MAX_SHOWN, shown.size());
        assertEquals("n0", shown.getFirst().label().text());
        assertTrue(texts(shown).stream().noneMatch(("n" + (WorldLabels.MAX_SHOWN + 4))::equals));
    }

    @Test void labelsOnTheSameSpotAreStackedByALineEach() {
        var shown = arrange(List.of(label(0, 65, -10, "Home"), label(0, 65, -10, "Meeting point"), label(0, 65, -10, "Path end")));
        assertEquals(3, shown.size());
        double line = 11 * WorldLabels.scale(Math.hypot(1, 10));
        assertEquals(65, shown.get(0).y(), 1e-6);
        assertEquals(65 + line, shown.get(1).y(), line * 0.1);
        assertEquals(65 + 2 * line, shown.get(2).y(), line * 0.2);
    }

    @Test void aLabelBehindANearerOneOnScreenIsRaisedButOneBesideItIsNot() {
        var shown = arrange(List.of(label(0, 64, -5, "Bell"), label(0, 64, -30, "Bed"), label(12, 64, -30, "Workstation")));
        assertEquals(List.of("Bell", "Bed", "Workstation"), texts(shown));
        assertEquals(64, shown.get(0).y(), 1e-6);
        assertTrue(shown.get(1).y() > 64.5, "Raised clear of the nearer label: " + shown.get(1));
        assertEquals(64, shown.get(2).y(), 1e-6);
    }

    @Test void aLabelIsRaisedUpTheScreenWhicheverWayTheCameraLooks() {
        // Looking straight down, up the screen is north (negative z), not up in the world.
        var down = new Quaternionf().rotateX((float) -Math.PI / 2);
        var shown = WorldLabels.arrange(List.of(label(0, 54, 0, "Home"), label(0, 54, 0, "Work")), CAMERA, down, text -> 24);
        assertEquals(54, shown.get(1).y(), 1e-4);
        assertTrue(shown.get(1).z() < -0.1, shown.get(1).toString());
    }

    @Test void theSameTextTwiceAtOneSpotIsShownOnce() {
        var shown = arrange(List.of(label(0, 64, -10, "Route stops here"), label(0.5, 64, -10.5, "Route stops here"),
                label(6, 64, -10, "Route stops here")));
        assertEquals(2, shown.size());
    }

    @Test void textKeepsItsSizeOnScreenUntilItIsFarAway() {
        assertEquals(WorldLabels.scale(3) / 3, WorldLabels.scale(12) / 12, 1e-6);
        assertEquals(WorldLabels.scale(30), WorldLabels.scale(WorldLabels.RANGE));
        assertTrue(WorldLabels.scale(0.1) > 0);
    }
}
