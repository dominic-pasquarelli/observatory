package dev.observatory.client;

import static dev.observatory.client.PanelText.coords;
import static dev.observatory.client.PanelText.duration;
import static dev.observatory.client.PanelText.heading;
import static dev.observatory.client.PanelText.muted;
import static dev.observatory.client.PanelText.titleCase;
import static dev.observatory.client.PanelText.warning;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.SpawnerView;
import dev.observatory.model.InspectionData.StructureBox;
import dev.observatory.model.InspectionData.WorldLayer;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.InspectionData.WorldTile;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.chat.Component;

/** Builds the World tab's status, legend and per-cell labels. Pure functions of their arguments. */
final class WorldLegendText {
    /** Tile values run from 0 to 16; light layers use 16 for an unknown reading. */
    static final int VALUE_COUNT = 17;

    private WorldLegendText() {}

    /**
     * What the World tab knows when it describes the current layer.
     *
     * @param golemVillager the selected villager's name when a fresh villager selection allows a golem scan, else null
     * @param spawnerTarget the spawner block chosen for the Mob spawner layer, or null when it takes the nearest
     */
    record Input(boolean clientOnly, String restriction, Snapshot snapshot, WorldLayer activeLayer, int activeOffset,
            WorldLayer draftLayer, int draftOffset, boolean pending, boolean fresh, String golemVillager,
            BlockPoint spawnerTarget) {
        Input(boolean clientOnly, String restriction, Snapshot snapshot, WorldLayer activeLayer, int activeOffset,
                WorldLayer draftLayer, int draftOffset, boolean pending, boolean fresh, String golemVillager) {
            this(clientOnly, restriction, snapshot, activeLayer, activeOffset, draftLayer, draftOffset, pending, fresh,
                    golemVillager, null);
        }
    }

    static List<Component> details(Input input) {
        Snapshot displayed = input.snapshot();
        WorldOverlay world = displayed == null ? null : displayed.world();
        if (world != null && world.layer() != input.activeLayer()) world = null;
        boolean changes = input.draftLayer() != input.activeLayer() || input.draftOffset() != input.activeOffset();
        boolean fresh = input.fresh();

        List<Component> lines = new ArrayList<>();
        if (input.clientOnly()) {
            lines.add(muted(input.restriction()));
            return lines;
        } else if (displayed != null && !"ok".equals(displayed.status()) && !"waiting".equals(displayed.status())
                && !displayed.message().isBlank()) {
            lines.add(warning(displayed.message()));
        } else if (input.pending() && input.activeLayer() != WorldLayer.NONE) {
            lines.add(warning("Scanning " + layerName(input.activeLayer()).getString()
                    + switch (input.activeLayer()) {
                        case GOLEM_SPAWN -> " around the selected villager…";
                        case SPAWNER -> input.spawnerTarget() == null ? " near you…"
                                : " at " + coords(input.spawnerTarget()) + "…";
                        default -> " around your position…";
                    }));
        } else if (world != null && fresh) {
            Point origin = world.origin();
            boolean structures = world.layer() == WorldLayer.STRUCTURES;
            String center = "Center X " + (int) Math.floor(origin.x()) + ", Z " + (int) Math.floor(origin.z());
            String range = world.radius() + "-block scan radius";
            lines.add(Component.literal(structures ? range + " · " + center
                    : "Sample Y " + (int) Math.floor(origin.y()) + " · " + range + " · " + center));
            if (world.tiles().isEmpty() && world.structures().isEmpty() && world.attemptBounds() == null
                    && world.spawner() == null && world.complete() && !world.note().isBlank() && !structures) {
                lines.add(warning(world.note()));
                return lines;
            }
            String unit = world.layer().chunkTiles() ? " chunks" : " cells";
            long elapsed = Math.max(0, displayed.gameTick() - world.sampledAt());
            String age = elapsed < 20 ? "just now" : duration(elapsed) + " ago";
            long wholeStructures = world.structures().stream().filter(box -> !box.piece()).count();
            long pieces = world.structures().size() - wholeStructures;
            String summary = structures ? wholeStructures + (wholeStructures == 1 ? " structure" : " structures")
                    + " · " + pieces + (pieces == 1 ? " piece" : " pieces")
                    : world.tiles().size() + unit + " sampled";
            lines.add(Component.literal(world.complete() ? summary + " · " + age
                    : "Scanning… " + summary).withColor(world.complete() ? PanelStyle.MUTED : PanelStyle.WARNING));
            if (changes) lines.add(muted("Scan again to apply the selected layer or Y offset."));
        } else if (input.activeLayer() != WorldLayer.NONE) {
            lines.add(warning("Sample unavailable. Run another scan."));
        } else if (input.draftLayer() != WorldLayer.GOLEM_SPAWN && input.draftLayer() != WorldLayer.STRUCTURES
                && input.draftLayer() != WorldLayer.SPAWNER) {
            lines.add(muted("Scans use your current position. Y offset is relative to your feet."));
        }
        if (input.draftLayer() == WorldLayer.GOLEM_SPAWN) {
            lines.add(input.golemVillager() != null
                    ? muted("Y offset is relative to " + input.golemVillager() + "'s feet.")
                    : warning("Select a nearby villager to enable this scan."));
        } else if (input.draftLayer() == WorldLayer.SPAWNER) {
            lines.add(muted(input.spawnerTarget() == null
                    ? "Y offset is relative to the nearest loaded monster spawner."
                    : "Checking " + SpawnerText.chosen(input.spawnerTarget()) + ". Y offset is relative to it. "
                            + "Clear to go back to the nearest one."));
        }
        lines.add(Component.empty());

        WorldLayer legend = world != null || (input.pending() && input.activeLayer() != WorldLayer.NONE)
                ? input.activeLayer() : input.draftLayer();
        WorldOverlay shown = world != null && fresh ? world : null;
        int[] counts = shown != null ? tileCounts(shown) : null;
        heading(lines, layerName(legend).getString());
        switch (legend) {
            case HOSTILE_SPAWN -> {
                for (int value : new int[] {3, 2, 1, 4, 0}) legend(lines, legend, value, tileLabel(legend, value), counts);
                if (world == null) lines.add(muted("Checks placement and light for a standard ground hostile."));
            }
            case GUARDIAN_SPAWN, PILLAGER_SPAWN, PASSIVE_SPAWN -> describeFarmLayer(legend, counts, lines);
            case SPAWNER -> describeSpawner(shown != null ? shown.spawner() : null, input.spawnerTarget(), counts, lines);
            case GOLEM_SPAWN -> {
                for (int value : new int[] {4, 3, 2, 1, 0}) legend(lines, legend, value, tileLabel(legend, value), counts);
                colorLegend(lines, OverlayRenderer.GOLEM_BOUNDS_COLOR, "Vanilla attempt bounds");
            }
            case BLOCK_LIGHT, SKY_LIGHT -> {
                if (counts != null) lines.add(Component.literal(lightSummary(counts)));
                legend(lines, legend, 0, "0 · Dark", null);
                legend(lines, legend, 8, "8 · Medium", null);
                legend(lines, legend, 15, "15 · Bright", null);
                legend(lines, legend, 16, "Unknown", counts);
                if (world == null) {
                    lines.add(muted(legend == WorldLayer.BLOCK_LIGHT
                            ? "Shows light from blocks at the sampled height."
                            : "Shows light from the sky at the sampled height."));
                }
            }
            case CHUNKS -> {
                for (int value : new int[] {3, 2, 1, 0}) legend(lines, legend, value, tileLabel(legend, value), counts);
                if (world == null) lines.add(muted("Y offset sets the height of the chunk map."));
            }
            case SLIME_CHUNKS -> {
                for (int value : new int[] {2, 1, 0}) legend(lines, legend, value, tileLabel(legend, value), counts);
                if (world != null && world.origin().y() >= 40) {
                    lines.add(warning("Spawn positions in slime chunks must be below Y 40."));
                }
            }
            case STRUCTURES -> {
                colorLegend(lines, OverlayRenderer.STRUCTURE_COLOR, "Stored structure bounds");
                colorLegend(lines, OverlayRenderer.PIECE_COLOR, "Stored piece bounds");
                if (world == null) {
                    lines.add(muted("Inspect generated structure bounds around your position at all heights."));
                } else if (fresh) {
                    Map<String, Integer> kinds = new LinkedHashMap<>();
                    for (StructureBox box : world.structures()) {
                        if (!box.piece()) kinds.merge(box.kind(), 1, Integer::sum);
                    }
                    if (kinds.isEmpty()) lines.add(muted("No structure bounds returned."));
                    kinds.forEach((kind, count) -> lines.add(Component.literal(kind + " · " + count)));
                    long sources = world.structures().stream().filter(StructureBox::allaySource).count();
                    if (sources > 0) {
                        colorLegend(lines, OverlayRenderer.ALLAY_SOURCE_COLOR, "Allay generation pieces · " + sources);
                        lines.add(muted("Current occupants unverified."));
                    }
                }
            }
            case NONE -> { }
        }
        if (shown != null && !shown.note().isBlank()) lines.add(muted(shown.note()));
        return lines;
    }

    /**
     * The tile values a layer's legend lists, most useful first. Light layers list sample levels
     * instead; structures draw boxes rather than tiles and have none.
     */
    static int[] legendValues(WorldLayer layer) {
        return switch (layer) {
            case HOSTILE_SPAWN -> new int[] {3, 2, 1, 4, 0};
            case GUARDIAN_SPAWN -> new int[] {3, 6, 1, 2, 5, 4, 0};
            case PILLAGER_SPAWN -> new int[] {3, 1, 2, 5, 4, 0};
            case PASSIVE_SPAWN -> new int[] {3, 1, 2, 4, 0};
            case SPAWNER -> new int[] {3, 1, 5, 6, 2, 4, 0};
            case GOLEM_SPAWN -> new int[] {4, 3, 2, 1, 0};
            case CHUNKS -> new int[] {3, 2, 1, 0};
            case SLIME_CHUNKS -> new int[] {2, 1, 0};
            case BLOCK_LIGHT, SKY_LIGHT, STRUCTURES, NONE -> new int[0];
        };
    }

    static int[] tileCounts(WorldOverlay world) {
        int[] counts = new int[VALUE_COUNT];
        for (WorldTile tile : world.tiles()) {
            if (tile.value() >= 0 && tile.value() < VALUE_COUNT) counts[tile.value()]++;
        }
        return counts;
    }

    static String lightSummary(int[] counts) {
        int low = 0;
        while (low < 16 && counts[low] == 0) low++;
        if (low == 16) return "No light readings available";
        int high = 15;
        while (counts[high] == 0) high--;
        return (low == high ? "Light level " + low : "Light range " + low + "–" + high)
                + " · " + counts[0] + " dark cells";
    }

    private static void describeFarmLayer(WorldLayer layer, int[] counts, List<Component> lines) {
        legend(lines, layer, 3, farmTileLabel(layer, 3), counts);
        if (layer == WorldLayer.GUARDIAN_SPAWN) legend(lines, layer, 6, farmTileLabel(layer, 6), counts);
        legend(lines, layer, 1, farmTileLabel(layer, 1), counts);
        if (layer != WorldLayer.GUARDIAN_SPAWN || counts != null && counts[2] > 0) {
            legend(lines, layer, 2, farmTileLabel(layer, 2), counts);
        }
        if (layer != WorldLayer.PASSIVE_SPAWN) legend(lines, layer, 5, farmTileLabel(layer, 5), counts);
        legend(lines, layer, 4, farmTileLabel(layer, 4), counts);
        legend(lines, layer, 0, farmTileLabel(layer, 0), counts);
        if (counts == null) lines.add(muted(switch (layer) {
            case GUARDIAN_SPAWN -> "Checks the monument spawn area, water, and the block above.";
            case PILLAGER_SPAWN -> "Checks natural outpost spawning. Raids and patrols follow separate rules.";
            default -> "Checks cows as a specific passive species. Other animals may need different conditions.";
        }));
    }

    private static void describeSpawner(SpawnerView spawner, BlockPoint target, int[] counts, List<Component> lines) {
        if (spawner != null) {
            Component type = spawner.entityId().isBlank() ? Component.literal("Mob type unavailable")
                    : Component.translatableWithFallback("entity." + spawner.entityId().replace(':', '.'),
                            titleCase(spawner.entityId()));
            lines.add(Component.empty().append(type).append(" · " + coords(spawner.center())).withColor(PanelStyle.WHITE));
            lines.add(Component.literal(spawner.active() ? "Player within activation range"
                    : "Waiting for a player within " + spawner.activationRange() + " blocks")
                    .withColor(spawner.active() ? PanelStyle.MUTED : PanelStyle.WARNING));
            String delay = spawner.delay() < 0 ? "Delay resetting" : "Delay " + spawner.delay() + " ticks";
            lines.add(Component.literal(delay + " · reset " + spawner.minDelay() + "–" + spawner.maxDelay() + " ticks"));
            lines.add(Component.literal("Up to " + spawner.spawnCount() + " attempts · " + spawner.spawnRange() + "-block range"));
            if (spawner.nearbyCount() >= 0) {
                boolean full = spawner.nearbyCount() >= spawner.nearbyLimit();
                lines.add(Component.literal("Nearby mobs of this kind " + spawner.nearbyCount() + " / " + spawner.nearbyLimit()
                        + (full ? " · at cap" : "")).withColor(full ? PanelStyle.WARNING : PanelStyle.MUTED));
            } else {
                lines.add(muted("Nearby mob count unavailable · limit " + spawner.nearbyLimit()));
            }
            if (spawner.customPosition()) lines.add(warning("Stored spawn positions affect this spawner."));
            if (spawner.customRules()) lines.add(muted("Stored light rules affect this spawner."));
            lines.add(Component.empty());
        } else {
            lines.add(muted(target == null ? "Finds the nearest loaded vanilla monster spawner within inspection range."
                    : "Checks " + SpawnerText.chosen(target) + ", if it is a loaded vanilla monster spawner within "
                            + "inspection range."));
        }
        for (int value : new int[] {3, 1, 5, 6, 2, 4, 0}) {
            legend(lines, WorldLayer.SPAWNER, value, farmTileLabel(WorldLayer.SPAWNER, value), counts);
        }
        colorLegend(lines, OverlayRenderer.SPAWNER_ATTEMPT_COLOR, "Spawn attempt bounds");
        colorLegend(lines, OverlayRenderer.SPAWNER_ACTIVATION_COLOR, "Player activation range");
    }

    /** What one sampled cell or chunk of a layer means, as the legend and the aimed-cell readout name it. */
    static String tileLabel(WorldLayer layer, int value) {
        return switch (layer) {
            case HOSTILE_SPAWN -> switch (value) {
                case 1 -> "Blocked terrain";
                case 2 -> "Too bright";
                case 3 -> "Candidate";
                case 4 -> "Spawn rules suppressed or unavailable";
                default -> "Unknown";
            };
            case BLOCK_LIGHT, SKY_LIGHT -> value >= 0 && value <= 15 ? "Level " + value : "Unknown";
            case CHUNKS -> switch (value) {
                case 1 -> "Loaded";
                case 2 -> "Block ticking";
                case 3 -> "Entity ticking";
                default -> "Unavailable";
            };
            case SLIME_CHUNKS -> switch (value) {
                case 1 -> "Ordinary chunk";
                case 2 -> "Slime chunk";
                default -> "Unavailable";
            };
            case GOLEM_SPAWN -> switch (value) {
                case 1 -> "No surface at this height";
                case 2 -> "Higher surface checked first";
                case 3 -> "Blocked support or clearance";
                case 4 -> "Terrain candidate";
                default -> "Unknown";
            };
            case GUARDIAN_SPAWN, PILLAGER_SPAWN, PASSIVE_SPAWN, SPAWNER -> farmTileLabel(layer, value);
            case NONE, STRUCTURES -> "Unknown";
        };
    }

    /**
     * The aimed-cell readout: layer, meaning and position. Chunk layers name the chunk; other layers
     * name the sampled block, whose Y is the scan's sample height.
     */
    static Component readout(WorldLayer layer, WorldTile tile) {
        String name = layerName(layer).getString();
        String label = tileLabel(layer, tile.value());
        if (layer.chunkTiles()) {
            return Component.translatable("observatory_debug.hud.chunk", name, label, tile.x() >> 4, tile.z() >> 4);
        }
        return Component.translatable("observatory_debug.hud.cell", name, label, tile.x() + ", " + tile.y() + ", " + tile.z());
    }

    static String farmTileLabel(WorldLayer layer, int value) {

        if (layer == WorldLayer.SPAWNER) return switch (value) {
            case 1 -> "Blocked by blocks";
            case 2 -> "Light or spawn rules";
            case 3 -> "Candidate at cell center";
            case 4 -> "Outside spawn attempts";
            case 5 -> "Blocked by an entity";
            case 6 -> "Blocked by liquid";
            default -> "Unknown";
        };
        return switch (value) {
            case 1 -> layer == WorldLayer.GUARDIAN_SPAWN ? "Water or overhead space blocked" : "Floor or clearance blocked";
            case 2 -> switch (layer) {
                case PILLAGER_SPAWN -> "Light or outpost spawn list unsuitable";
                case PASSIVE_SPAWN -> "Light or local spawn list unsuitable";
                default -> "Environment unsuitable";
            };
            case 3 -> "Candidate";
            case 4 -> "Spawning disabled or placement unsupported";
            case 5 -> layer == WorldLayer.GUARDIAN_SPAWN ? "Outside monument spawn area" : "Outside outpost spawn area";
            case 6 -> "Sky-exposed candidate, reduced chance";
            default -> "Unknown";
        };
    }

    static void legend(List<Component> lines, WorldLayer layer, int value, String label, int[] counts) {
        Component text = Component.literal(label).withColor(PanelStyle.WHITE);
        lines.add(Component.literal("■ ").withColor(OverlayRenderer.worldColor(layer, value))
                .append(text).append(counts == null ? Component.empty()
                        : Component.literal(" · " + counts[value]).withColor(PanelStyle.MUTED)));
    }

    static void colorLegend(List<Component> lines, int color, String label) {
        lines.add(Component.literal("■ ").withColor(color).append(Component.literal(label).withColor(PanelStyle.WHITE)));
    }

    static Component layerName(WorldLayer layer) {
        return Component.literal(switch (layer) {
            case HOSTILE_SPAWN -> "Hostile spawn";
            case BLOCK_LIGHT -> "Block light";
            case SKY_LIGHT -> "Skylight";
            case CHUNKS -> "Chunk status";
            case SLIME_CHUNKS -> "Slime chunks";
            case GOLEM_SPAWN -> "Iron golem spawn";
            case GUARDIAN_SPAWN -> "Guardian spawn";
            case PILLAGER_SPAWN -> "Pillager outpost";
            case PASSIVE_SPAWN -> "Cow spawn";
            case SPAWNER -> "Mob spawner";
            case STRUCTURES -> "Structure borders";
            case NONE -> "Off";
        });
    }
}
