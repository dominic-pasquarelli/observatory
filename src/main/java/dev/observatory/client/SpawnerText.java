package dev.observatory.client;

import static dev.observatory.client.PanelText.coords;
import static dev.observatory.client.PanelText.muted;
import static dev.observatory.client.PanelText.typeName;
import static dev.observatory.client.PanelText.warning;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.SpawnerRow;
import dev.observatory.model.InspectionData.SpawnerView;
import dev.observatory.model.SpawnerData.Cell;
import dev.observatory.model.SpawnerData.Check;
import dev.observatory.model.SpawnerData.CountBasis;
import dev.observatory.model.SpawnerData.Kind;
import dev.observatory.model.SpawnerData.Rules;
import dev.observatory.model.SpawnerData.Site;
import dev.observatory.spawner.ActivationCoverage;
import dev.observatory.spawner.AttemptSpread;
import dev.observatory.spawner.SpawnRate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.network.chat.Component;

/**
 * Words for spawners: a Nearby row, and a spawner check's World tab details and legend, aimed-column readout and
 * live activation line. Pure functions of their arguments; every number is labelled as an estimate or a reading
 * at the time of the check, never as a guarantee.
 */
final class SpawnerText {
    /** Kinds in legend order: what spawns first, then what stops it. */
    static final Kind[] LEGEND = {Kind.PASSES, Kind.PARTIAL, Kind.BLOCKS, Kind.COLLIDER, Kind.MOB_IN_WAY, Kind.LIQUID,
            Kind.TOO_BRIGHT, Kind.PEACEFUL, Kind.CUSTOM_RULE, Kind.PLAYER_NEAR, Kind.NOT_MODELLED, Kind.UNKNOWN};

    private SpawnerText() {}

    /** "Zombie spawner", or a plain label when the next entry stores no type. */
    static String name(SpawnerRow row) {
        if (row.entityId().isBlank()) {
            return text("observatory_debug.nearby.spawner.unknown", "Spawner · mob type unavailable");
        }
        return text("observatory_debug.nearby.spawner.name", "%s spawner", typeName(row.entityId()));
    }

    /**
     * What the spawner was doing when the row was read. The timer counts down only while a player
     * is in range, and an attempt can still fail, so this names an attempt rather than a spawn.
     */
    static String status(SpawnerRow row) {
        if (!row.active()) {
            return text("observatory_debug.nearby.spawner.waiting", "Waiting for a player within %s blocks",
                    row.activationRange());
        }
        return row.delay() < 0 ? text("observatory_debug.nearby.spawner.resetting", "Active · timer resetting")
                : text("observatory_debug.nearby.spawner.active", "Active · next attempt in %s ticks", row.delay());
    }

    static int statusColor(SpawnerRow row) { return row.active() ? PanelStyle.MUTED : PanelStyle.WARNING; }

    /** The row's second line: status, then where the block is. */
    static String info(SpawnerRow row) { return status(row) + " · " + coords(row.block()); }

    /** How the World tab names a spawner the player chose, in place of "the nearest". */
    static String chosen(BlockPoint target) { return "the spawner you chose at " + coords(target); }

    private static String text(String key, String english, Object... arguments) {
        return Component.translatableWithFallback(key, english, arguments).getString();
    }

    /** The legend name of a kind of attempt block. */
    static String kindName(Kind kind) {
        return switch (kind) {
            case PASSES -> "Spawns";
            case PARTIAL -> "Spawns sometimes";
            case BLOCKS -> "Blocked by blocks";
            case COLLIDER -> "Blocked by a boat, minecart or shulker";
            case MOB_IN_WAY -> "Blocked by a mob or player";
            case LIQUID -> "Blocked by liquid";
            case TOO_BRIGHT -> "Too bright";
            case PEACEFUL -> "Peaceful difficulty";
            case CUSTOM_RULE -> "Stored light rule fails";
            case PLAYER_NEAR -> "Player within 5 blocks";
            case NOT_MODELLED -> "Body fits; rules not modelled";
            case UNKNOWN -> "Unknown";
        };
    }

    static String heightsName(SpawnerClient.Heights heights) {
        return switch (heights) {
            case ALL -> "All three";
            case LOWER -> "1 below spawner";
            case LEVEL -> "Spawner level";
            case UPPER -> "1 above spawner";
        };
    }

    static String partName(SpawnerClient.Part part) {
        return switch (part) {
            case SPACE -> "Space";
            case COUNT -> "Count box";
            case REACH -> "Player range";
        };
    }

    static String partHelp(SpawnerClient.Part part) {
        return switch (part) {
            case SPACE -> "Colour each block attempts can land in by what stops a mob spawning there.";
            case COUNT -> "Outline where mobs of this kind count against the spawner's limit, and the mobs counted.";
            case REACH -> "Show where you keep the spawner running at your feet height, and where one spot runs the "
                    + "most spawners found nearby.";
        };
    }

    /** What stops attempts, as the end of "most are stopped by …". */
    static String lossName(Kind kind) {
        return switch (kind) {
            case BLOCKS -> "blocks";
            case COLLIDER -> "boats, minecarts or shulkers";
            case MOB_IN_WAY -> "mobs or players in the way";
            case LIQUID -> "liquid";
            case TOO_BRIGHT -> "light";
            case PEACEFUL -> "Peaceful difficulty";
            case CUSTOM_RULE -> "the spawner's stored light rule";
            case PLAYER_NEAR -> "a player within 5 blocks";
            case PASSES, PARTIAL, NOT_MODELLED, UNKNOWN -> "unknown blocks";
        };
    }

    /** A short word for one feet height in the aimed-column readout. */
    static String cellWord(Cell cell) {
        return switch (cell.kind()) {
            case PASSES -> "spawns";
            case PARTIAL -> percent(cell.passShare()) + " spawns";
            case BLOCKS -> "blocked";
            case COLLIDER -> "solid entity";
            case MOB_IN_WAY -> "mob in the way";
            case LIQUID -> "liquid";
            case TOO_BRIGHT -> "too bright";
            case PEACEFUL -> "peaceful";
            case CUSTOM_RULE -> "stored rule fails";
            case PLAYER_NEAR -> "player near";
            case NOT_MODELLED -> percent(cell.fit() / 255.0) + " fits";
            case UNKNOWN -> "unknown";
        };
    }

    /**
     * The World tab's body for a checked spawner. {@code plan} is the multi-spawner standing plan, or null when
     * fewer than two spawners were found.
     */
    static void describe(SpawnerView view, ActivationCoverage.Plan plan, List<Component> lines) {
        Check check = view.check();
        String mob = view.entityId().isBlank() ? "No mob set" : typeName(view.entityId());
        String which = check == null ? "" : check.clicked() ? " · picked" : " · nearest";
        lines.add(Component.literal(mob + " spawner · " + coords(view.center()) + which).withColor(PanelStyle.WHITE));
        int range = check != null ? check.range() : view.activationRange();
        String reach = range < 0 ? "any player in this dimension" : "a player within " + range + " blocks";
        lines.add(view.active() ? Component.literal("Running: " + reach + ".").withColor(PanelStyle.GOOD)
                : warning("Idle until " + reach + "."));
        String timer = view.delay() < 0 ? "Timer resetting" : "Next cycle in " + PanelText.duration(view.delay());
        int lastDelay = Math.max(view.minDelay(), view.maxDelay() - 1);
        lines.add(Component.literal(timer + " · then every " + PanelText.duration(view.minDelay())
                + (lastDelay > view.minDelay() ? "–" + PanelText.duration(lastDelay) : "")));
        lines.add(Component.literal("Up to " + view.spawnCount() + " attempts per cycle, up to " + view.spawnRange()
                + " blocks out and 1 up or down"));
        if (check == null) {
            lines.add(muted("Spawner detail needs a server with protocol 16 or later."));
            return;
        }
        odds(view, check, lines);
        count(view, check, lines);
        rules(check, lines);
        sites(check, plan, lines);
        if (view.customPosition()) lines.add(warning("Stored spawn positions replace the random attempts."));
    }

    private static void odds(SpawnerView view, Check check, List<Component> lines) {
        if (check.fitOdds() < 0) {
            if (check.cellRadius() > 0 || check.plannedCells() > 0) lines.add(muted("Checking attempt blocks…"));
            return;
        }
        String unknown = check.unknownOdds() > 0.0005 ? " · " + percent(check.unknownOdds()) + " unknown" : "";
        if (check.passOdds() < 0) {
            lines.add(Component.literal("Body fits for " + percent(check.fitOdds()) + " of attempts" + unknown
                    + " · estimate"));
            return;
        }
        lines.add(Component.literal("Attempts that spawn ≈ " + percent(check.passOdds()) + " · body fits "
                + percent(check.fitOdds()) + unknown + " · estimate").withColor(PanelStyle.WHITE));
        if (check.passOdds() <= 0) {
            Kind worst = worstLoss(check, view.spawnRange());
            lines.add(warning("No attempt can spawn now" + (worst == null ? "." : "; most are stopped by "
                    + lossName(worst) + ".")));
            return;
        }
        SpawnRate rate = SpawnRate.of(check.passOdds(), view.spawnCount(), view.minDelay(), view.maxDelay());
        lines.add(muted("≈ " + decimal(rate.perCycle()) + " mobs per cycle, ≈ " + decimal(rate.perMinute())
                + " per minute while running and under the limit"));
    }

    private static void count(SpawnerView view, Check check, List<Component> lines) {
        int limit = view.nearbyLimit();
        if (check.countBasis() == CountBasis.UNAVAILABLE || view.nearbyCount() < 0) {
            lines.add(muted("Count box not fully loaded or in range · limit " + limit));
            return;
        }
        boolean full = view.nearbyCount() >= limit;
        lines.add(Component.literal("Counted in the box " + view.nearbyCount() + " of " + limit
                + (full ? " · full" : "")).withColor(full ? PanelStyle.WARNING : PanelStyle.WHITE));
        if (full) {
            lines.add(warning("While full, each cycle ends without spawning and the timer starts again. Clear "
                    + "mobs of this kind from the count box."));
        }
        if (check.countBasis() == CountBasis.MODDED) lines.add(muted("Counted by mob type; mods may count differently."));
    }

    private static void rules(Check check, List<Component> lines) {
        lines.add(muted(switch (check.rules()) {
            case DARK_MONSTER -> "Rules: dark enough for a monster, then light 11 or less to walk.";
            case ANY_LIGHT_MONSTER -> "Rules: any light to place, then light 11 or less to walk.";
            case SILVERFISH -> "Rules: no player within 5 blocks; light 11 or less unless on infestable stone.";
            case MAGMA_CUBE -> "Rules: any light; only Peaceful stops it.";
            case CUSTOM -> "Rules: the spawner's stored light ranges.";
            case NOT_MODELLED -> check.extraData() ? "Rules: not modelled for this mob with its stored data."
                    : "Rules: not modelled for this mob; blocks show only where its body fits.";
            case NO_ENTITY -> "The spawner has no next mob.";
        }));
        if (check.lightSampled() && check.rules() == Rules.DARK_MONSTER) {
            lines.add(muted("This dimension's light roll is estimated from samples."));
        }
    }

    private static void sites(Check check, ActivationCoverage.Plan plan, List<Component> lines) {
        if (check.sitesFound() < 2) return;
        lines.add(Component.literal(check.sitesFound() + " spawners found nearby"
                + (check.sites().size() < check.sitesFound() ? " · planning with the " + check.sites().size() + " nearest" : "")));
        if (plan == null || plan.nearest() == null) {
            lines.add(muted("No standing spot runs two of them at once."));
            return;
        }
        var spot = plan.nearest();
        String heights = plan.lowestY() == plan.highestY() ? "feet at Y " + plan.lowestY()
                : "feet Y " + plan.lowestY() + " to " + plan.highestY();
        lines.add(Component.literal("Best spot runs " + plan.best() + " of " + plan.total() + " · nearest at "
                + spot.x() + ", " + spot.y() + ", " + spot.z() + " · " + heights).withColor(
                        plan.best() == plan.total() ? PanelStyle.GOOD : PanelStyle.WHITE));
        if (plan.limited()) lines.add(muted("Very large player ranges were searched only near you."));
    }

    /** Legend rows for the kinds present, or all main kinds before a check. Counts are cells at shown heights. */
    static void legend(Check check, SpawnerClient.Heights heights, List<Component> lines) {
        int[] counts = new int[Kind.values().length];
        if (check != null) {
            for (Cell cell : check.cells()) {
                if (heights.includes(cell.y() - check.block().y())) counts[cell.kind().ordinal()]++;
            }
        }
        for (Kind kind : LEGEND) {
            int count = counts[kind.ordinal()];
            if (check != null && count == 0) continue;
            if (check == null && kind.ordinal() > Kind.TOO_BRIGHT.ordinal() && kind != Kind.UNKNOWN) continue;
            lines.add(Component.literal("■ ").withColor(SpawnerOverlay.color(kind))
                    .append(Component.literal(kindName(kind)).withColor(PanelStyle.WHITE))
                    .append(check == null ? Component.empty() : Component.literal(" · " + count).withColor(PanelStyle.MUTED)));
        }
        WorldLegendText.colorLegend(lines, OverlayRenderer.SPAWNER_ATTEMPT_COLOR, "Attempt volume and spawner");
        WorldLegendText.colorLegend(lines, SpawnerOverlay.COUNT_COLOR, "Count box and mobs counted");
        WorldLegendText.colorLegend(lines, OverlayRenderer.SPAWNER_ACTIVATION_COLOR, "Player range at your feet");
        WorldLegendText.colorLegend(lines, SpawnerOverlay.BEST_SPOT_COLOR, "Where you'd run the most spawners");
    }

    /** The aimed-column readout: each shown feet height and the share of attempts landing in the column. */
    static String aimed(Check check, int spawnRange, int x, int z) {
        int dx = x - check.block().x(), dz = z - check.block().z();
        var parts = new ArrayList<String>();
        for (int dy = AttemptSpread.LOWEST; dy <= AttemptSpread.HIGHEST; dy++) {
            Cell cell = cellAt(check, dx, dy, dz);
            if (cell == null) continue;
            parts.add((dy < 0 ? "below " : dy == 0 ? "level " : "above ") + cellWord(cell));
        }
        if (parts.isEmpty()) return null;
        double lands = AttemptSpread.cellShare(dx, spawnRange) * AttemptSpread.cellShare(dz, spawnRange);
        return "Spawner column " + x + ", " + z + " · " + String.join(" · ", parts) + " · gets " + percent(lands)
                + " of attempts";
    }

    /**
     * The live activation line for the player's exact position: distance to the checked spawner and how many
     * of the listed spawners this spot runs.
     */
    static String live(Check check, double px, double py, double pz) {
        var block = check.block();
        var sphere = ActivationCoverage.Sphere.ofBlock(block.x(), block.y(), block.z(), check.range());
        String own;
        if (sphere.anyDistance()) {
            own = "Spawner runs at any distance";
        } else {
            double distance = ActivationCoverage.distance(sphere, px, py, pz);
            own = "Spawner " + decimal(distance) + " of " + check.range() + " blocks · "
                    + (ActivationCoverage.active(sphere, px, py, pz) ? "running" : "move " + decimal(distance - check.range()) + " closer");
        }
        if (check.sites().size() < 2) return own;
        int running = 0;
        for (Site site : check.sites()) {
            if (ActivationCoverage.active(sphere(site), px, py, pz)) running++;
        }
        return own + " · here " + running + " of " + check.sites().size() + " run";
    }

    static ActivationCoverage.Sphere sphere(Site site) {
        return ActivationCoverage.Sphere.ofBlock(site.x(), site.y(), site.z(), site.range());
    }

    /** The cell at an offset from the spawner, or null outside the checked square. */
    static Cell cellAt(Check check, int dx, int dy, int dz) {
        int radius = check.cellRadius();
        if (Math.abs(dx) > radius || Math.abs(dz) > radius || dy < AttemptSpread.LOWEST || dy > AttemptSpread.HIGHEST) {
            return null;
        }
        int width = 2 * radius + 1;
        int index = (dy + 1) * width * width + (dz + radius) * width + dx + radius;
        return index < check.cells().size() ? check.cells().get(index) : null;
    }

    /** The kind most attempts are lost to, by attempt share, or null when nothing is lost. */
    static Kind worstLoss(Check check, int spawnRange) {
        double[] lost = new double[Kind.values().length];
        for (Cell cell : check.cells()) {
            Kind kind = cell.kind() == Kind.PARTIAL ? cell.limit() : cell.kind();
            if (kind == Kind.PASSES || kind == Kind.PARTIAL) continue;
            lost[kind.ordinal()] += AttemptSpread.blockShare(cell.x() - check.block().x(), cell.y() - check.block().y(),
                    cell.z() - check.block().z(), spawnRange);
        }
        Kind worst = null;
        for (Kind kind : Kind.values()) {
            if (lost[kind.ordinal()] > 0 && (worst == null || lost[kind.ordinal()] > lost[worst.ordinal()])) worst = kind;
        }
        return worst;
    }

    static String percent(double share) {
        double value = share * 100;
        if (value > 0 && value < 0.1) return "<0.1%";
        if (value > 0 && value < 1) return String.format(Locale.ROOT, "%.1f%%", value);
        return Math.round(value) + "%";
    }

    private static String decimal(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
