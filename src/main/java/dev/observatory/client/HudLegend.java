package dev.observatory.client;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.TeleportData;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What the on-screen legend says for each kind of heat or area overlay: a title and the colours
 * actually in view. Pure functions of their arguments; {@link HudCards} decides which apply.
 */
final class HudLegend {
    record Entry(int rgb, String label) {}

    /** One overlay's legend: its name and its colours, most useful first. */
    record Block(String title, List<Entry> entries) {}

    private HudLegend() {}

    /**
     * A World layer's legend, limited to the values the finished scan holds so the card stays short
     * and names only colours the player can see.
     */
    static Block world(WorldOverlay world) {
        WorldLayer layer = world.layer();
        var entries = new ArrayList<Entry>();
        int[] counts = WorldLegendText.tileCounts(world);
        switch (layer) {
            case BLOCK_LIGHT, SKY_LIGHT -> {
                entries.add(new Entry(OverlayRenderer.worldColor(layer, 0), "0 · Dark"));
                entries.add(new Entry(OverlayRenderer.worldColor(layer, 8), "8 · Medium"));
                entries.add(new Entry(OverlayRenderer.worldColor(layer, 15), "15 · Bright"));
                if (counts[16] > 0) entries.add(new Entry(OverlayRenderer.worldColor(layer, 16), "Unknown"));
            }
            case STRUCTURES -> {
                boolean whole = false, pieces = false, sources = false;
                for (var box : world.structures()) {
                    if (box.allaySource()) sources = true;
                    else if (box.piece()) pieces = true;
                    else whole = true;
                }
                if (whole) entries.add(new Entry(OverlayRenderer.STRUCTURE_COLOR, "Structure bounds"));
                if (pieces) entries.add(new Entry(OverlayRenderer.PIECE_COLOR, "Piece bounds"));
                if (sources) entries.add(new Entry(OverlayRenderer.ALLAY_SOURCE_COLOR, "Allay generation pieces"));
            }
            default -> {
                for (int value : WorldLegendText.legendValues(layer)) {
                    if (counts[value] > 0) {
                        entries.add(new Entry(OverlayRenderer.worldColor(layer, value), WorldLegendText.tileLabel(layer, value)));
                    }
                }
                if (layer == WorldLayer.SPAWNER && world.spawner() != null) {
                    entries.add(new Entry(OverlayRenderer.SPAWNER_ATTEMPT_COLOR, "Spawn attempt bounds"));
                    entries.add(new Entry(OverlayRenderer.SPAWNER_ACTIVATION_COLOR, "Player activation range"));
                } else if (layer == WorldLayer.GOLEM_SPAWN && world.attemptBounds() != null) {
                    entries.add(new Entry(OverlayRenderer.GOLEM_BOUNDS_COLOR, "Vanilla attempt bounds"));
                }
            }
        }
        return new Block(WorldLegendText.layerName(layer).getString(), List.copyOf(entries));
    }

    static Block wander(String mobName, WanderClient.Layer layer, boolean marks) {
        var entries = new ArrayList<Entry>();
        if (layer == WanderClient.Layer.COST) {
            entries.add(new Entry(WanderOverlay.COST_LOW_COLOR, "Small route cost"));
            entries.add(new Entry(WanderOverlay.COST_HIGH_COLOR, "Large route cost"));
        } else if (layer != WanderClient.Layer.OFF) {
            entries.add(new Entry(WanderOverlay.MORE_COLOR, "Likelier than an even share"));
            entries.add(new Entry(WanderOverlay.EVEN_COLOR, "About even"));
            entries.add(new Entry(WanderOverlay.LESS_COLOR, "Less likely"));
        }
        if (marks) entries.add(new Entry(WanderOverlay.UNREACHABLE_COLOR, "Picked, but can't walk there"));
        String title = layer == WanderClient.Layer.OFF ? "Wander odds"
                : "Wander " + WanderText.layerName(layer).toLowerCase(Locale.ROOT);
        return new Block(mobName.isBlank() ? title : title + " · " + mobName, List.copyOf(entries));
    }

    /** The enderman teleport check; the title carries the odds one try lands for the layer shown. */
    static Block teleport(TeleportData.View view, TeleportClient.Layer layer) {
        var entries = new ArrayList<Entry>();
        if (layer == TeleportClient.Layer.FAILED) {
            entries.add(new Entry(TeleportOverlay.FAILED_COLOR, "Comes down, no room"));
            entries.add(new Entry(TeleportOverlay.LIQUID_COLOR, "Comes down, touches fluid"));
        } else if (layer != TeleportClient.Layer.OFF) {
            entries.add(new Entry(WanderOverlay.MORE_COLOR, "Likelier than an even share"));
            entries.add(new Entry(WanderOverlay.EVEN_COLOR, "About even"));
            entries.add(new Entry(WanderOverlay.LESS_COLOR, "Less likely"));
        }
        if (layer == TeleportClient.Layer.CHASE) entries.add(new Entry(TeleportOverlay.SQUARE_COLOR, "Chase square"));
        var shown = view.layer(layer == TeleportClient.Layer.CHASE ? TeleportData.Kind.CHASE
                : TeleportData.Kind.RANDOM);
        String title = layer == TeleportClient.Layer.OFF ? "Teleport odds" : TeleportText.layerName(layer);
        if (shown != null) title += " · one try lands " + TeleportText.percent(shown.landed());
        return new Block(title, List.copyOf(entries));
    }

    /** The selected mob's terrain estimate; {@code gates} when it compared open fence gates. */
    static Block terrain(boolean gates) {
        var entries = new ArrayList<Entry>();
        entries.add(new Entry(0x5BDE91, "Connected"));
        if (gates) entries.add(new Entry(0x68E5F8, "Added with gates open"));
        entries.add(new Entry(0xF48173, "Blocked"));
        entries.add(new Entry(PanelStyle.WARNING, "Unknown"));
        return new Block("Terrain estimate", List.copyOf(entries));
    }

    static Block village(boolean area, boolean routes, boolean marks) {
        var entries = new ArrayList<Entry>();
        if (area) entries.add(new Entry(VillageOverlay.AREA_COLOR, "Walk area"));
        if (routes) {
            entries.add(new Entry(VillageOverlay.HOME_COLOR, "Route to bed"));
            entries.add(new Entry(VillageOverlay.WORK_COLOR, "Route to work"));
            entries.add(new Entry(VillageOverlay.MEET_COLOR, "Route to the bell"));
        }
        if (marks) {
            entries.add(new Entry(VillageOverlay.SHORT_COLOR, "Route stops short"));
            entries.add(new Entry(VillageOverlay.EXIT_COLOR, "Ground leaves the checked box"));
        }
        return new Block("Village check", List.copyOf(entries));
    }

    static Block bees(boolean reach, boolean heat) {
        var entries = new ArrayList<Entry>();
        if (reach) entries.add(new Entry(ApiaryOverlay.REACH_COLOR, "Air bees can reach"));
        if (heat) {
            entries.add(new Entry(ApiaryOverlay.HEAT_HIGH_COLOR, "Most modelled time"));
            entries.add(new Entry(ApiaryOverlay.HEAT_LOW_COLOR, "Least modelled time"));
        }
        return new Block("Bee check", List.copyOf(entries));
    }
}
