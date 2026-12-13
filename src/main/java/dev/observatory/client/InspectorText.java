package dev.observatory.client;

import static dev.observatory.client.PanelText.angerColor;
import static dev.observatory.client.PanelText.angerLabel;
import static dev.observatory.client.PanelText.clock;
import static dev.observatory.client.PanelText.coords;
import static dev.observatory.client.PanelText.duration;
import static dev.observatory.client.PanelText.heading;
import static dev.observatory.client.PanelText.muted;
import static dev.observatory.client.PanelText.targetName;
import static dev.observatory.client.PanelText.titleCase;
import static dev.observatory.client.PanelText.warning;

import dev.observatory.api.ObservatoryPanel.SchedulePreview;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.HorseBreeding;
import dev.observatory.model.InspectionData.AllayView;
import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.Destination;
import dev.observatory.model.InspectionData.HorseView;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.TradeItem;
import dev.observatory.model.InspectionData.TradeListing;
import dev.observatory.model.InspectionData.TradeOffer;
import dev.observatory.model.InspectionData.WardenView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;

/** Builds the Inspector's detail text for one mob. Pure functions of their arguments. */
final class InspectorText {
    private InspectorText() {}

    /**
     * Everything the Inspector shows about a selection.
     *
     * @param mob the selected mob's latest view, or null when nothing is selected or it is not observed
     * @param hasSelection whether a mob is selected at all, observed or not
     * @param horseMate the chosen mate among current candidates, or null
     * @param mateChosen whether a mate was chosen, even if it is no longer observed
     * @param itemName resolves a namespaced item ID to a display name
     */
    record Input(Snapshot snapshot, MobView mob, boolean hasSelection, boolean serverTools,
            Optional<SchedulePreview> schedule, MobView horseMate, boolean mateChosen,
            Function<String, Component> itemName) {}

    /** The detail lines and the index of the line that "jump to" actions reveal, or -1. */
    record Detail(List<Component> lines, int anchor) {}

    static Detail details(Input input) {
        MobView mob = input.mob();
        List<Component> lines = new ArrayList<>();
        int anchor = -1;
        if (mob == null) {
            lines.add(warning(input.hasSelection()
                    ? "The selected mob is unloaded or outside the inspection radius."
                    : "Choose a mob from Nearby or use Inspect click in the world."));
            Snapshot snapshot = input.snapshot();
            if (!"ok".equals(snapshot.status()) && !snapshot.message().isBlank()) lines.add(muted(snapshot.message()));
            return new Detail(lines, anchor);
        }
        if (mob.warden() != null) {
            describeWarden(mob.warden(), lines);
            lines.add(Component.empty());
        }
        if (mob.enderman() != null) {
            TeleportText.describe(mob.enderman(), lines);
            lines.add(Component.empty());
        }
        describeMovement(mob, !input.serverTools(), lines);
        if (input.serverTools()) {
            describeTerrain(mob, input.snapshot().scan(), lines);
            describeVillager(mob, input.snapshot().dimension(), input.schedule(), lines);
        }
        if (mob.allay() != null) {
            lines.add(Component.empty());
            describeAllay(mob.allay(), lines);
        }
        if (mob.horse() != null) {
            lines.add(Component.empty());
            anchor = lines.size();
            describeHorse(mob, input.horseMate(), input.mateChosen(), lines);
        }
        if (!mob.notes().isEmpty()) {
            lines.add(Component.empty());
            for (String note : mob.notes()) lines.add(muted(note));
        }
        if (mob.trades() != null) {
            lines.add(Component.empty());
            anchor = lines.size();
            describeTrades(mob.trades(), input.itemName(), lines);
        }
        return new Detail(lines, anchor);
    }

    static void describeHorse(MobView mob, MobView mate, boolean mateChosen, List<Component> lines) {
        HorseView horse = mob.horse();
        heading(lines, "Horse breeding");
        lines.add(Component.literal(String.format(Locale.ROOT, "Base health %.1f HP · speed %.3f · jump %.3f",
                horse.baseHealth(), horse.baseSpeed(), horse.baseJump())));
        lines.add(horseReadiness(mob));
        if (mate == null) {
            if (mob.age() >= 0) lines.add(muted(mateChosen
                    ? "The chosen horse is outside the current observations."
                    : "Choose a nearby adult horse to see potential foal stats."));
            return;
        }
        lines.add(Component.empty());
        heading(lines, "Pair with " + mate.name());
        lines.add(muted("Mate position  " + coords(mate.position())));
        HorseView other = mate.horse();
        lines.add(Component.literal(String.format(Locale.ROOT, "Base health %.1f HP · speed %.3f · jump %.3f",
                other.baseHealth(), other.baseSpeed(), other.baseJump())));
        lines.add(horseReadiness(mate));
        lines.add(muted("Estimated foal range and chance of exceeding the higher parent stat"));
        var breeding = HorseBreeding.compare(horse, other);
        describeOffspringStat(lines, "Health", breeding.health(), "%.1f", " HP");
        describeOffspringStat(lines, "Speed", breeding.speed(), "%.3f", "");
        describeOffspringStat(lines, "Jump", breeding.jump(), "%.3f", "");
    }

    static Component horseReadiness(MobView mob) {
        HorseView horse = mob.horse();
        List<String> blockers = new ArrayList<>();
        if (mob.age() < 0) blockers.add("foal");
        if (mob.age() > 0) blockers.add("cooldown " + duration(mob.age()));
        if (!horse.tamed()) blockers.add("untamed");
        if (!horse.fullHealth()) blockers.add("needs full health");
        if (horse.mounted()) blockers.add("mounted");
        if (horse.loveTicks() <= 0 && mob.age() == 0) blockers.add("needs breeding food");
        return blockers.isEmpty()
                ? Component.literal("Ready to breed · in love for " + duration(horse.loveTicks()) + " more").withColor(PanelStyle.GOOD)
                : warning("Waiting · " + String.join(" · ", blockers));
    }

    private static void describeOffspringStat(List<Component> lines, String label, HorseBreeding.Prediction stat,
            String format, String unit) {
        String range = String.format(Locale.ROOT, format + "–" + format, stat.minimum(), stat.maximum());
        double chance = 100 * stat.chanceAboveBetterParent();
        String odds = chance > 0 && chance < 0.1 ? "<0.1%" : String.format(Locale.ROOT, "%.1f%%", chance);
        lines.add(Component.literal(label + " " + range + unit + " · " + odds));
    }

    private static void describeAllay(AllayView allay, List<Component> lines) {
        heading(lines, "Allay duplication");
        String state = allay.cooldownTicks() > 0 ? "Cooldown " + duration(allay.cooldownTicks())
                : !allay.canDuplicate() ? "Duplication unavailable" : !allay.dancing() ? "Waiting for a dance"
                : "Ready to duplicate";
        lines.add(Component.literal((allay.dancing() ? "Dancing" : "Idle") + " · " + state)
                .withColor(allay.dancing() && allay.canDuplicate() ? PanelStyle.GOOD : PanelStyle.MUTED));
        lines.add(muted("Use an amethyst shard on a dancing allay when duplication is ready."));
        lines.add(muted("Outpost cages and mansion jail rooms can contain allays from world generation."));
    }

    private static void describeMovement(MobView mob, boolean clientOnly, List<Component> lines) {
        if (clientOnly) {
            heading(lines, "Observed mob");
            lines.add(muted("Position  " + coords(mob.position())));
            lines.add(Component.literal(String.format(Locale.ROOT, "Health  %.1f HP%s", mob.health(),
                    mob.age() < 0 ? " · Young" : "")));
            return;
        }
        heading(lines, "Movement");
        lines.add(Component.literal(mob.intent().isBlank() ? "No active movement target" : mob.intent()));
        if (mob.targetBlock() != null) {
            lines.add(Component.literal("Target block  " + coords(mob.targetBlock())).withColor(OverlayRenderer.MOVE_TARGET_COLOR));
        } else if (mob.target() != null) {
            lines.add(Component.literal("Move target  " + coords(mob.target())).withColor(OverlayRenderer.MOVE_TARGET_COLOR));
        }
        lines.add(Component.literal(mob.path().isEmpty() ? "No active route"
                : "Live route  " + Math.max(0, mob.path().size() - mob.pathIndex()) + " nodes remaining"));
        if (mob.attackTarget() != null) {
            var target = mob.attackTarget();
            lines.add(Component.literal("Attack target  " + targetName(target) + " · " + coords(target.position()))
                    .withColor(OverlayRenderer.ATTACK_TARGET_COLOR));
        } else if (mob.warden() != null || "hostile".equals(mob.category())) {
            lines.add(muted("No active attack target"));
        }
        lines.add(muted("Position  " + coords(mob.position())));
        String age = mob.age() < 0 ? " · matures in " + (-(long) mob.age() + 19) / 20 + "s"
                : mob.age() > 0 ? " · breeding cooldown " + ((long) mob.age() + 19) / 20 + "s" : "";
        lines.add(Component.literal(String.format(Locale.ROOT, "Health  %.1f / %.1f%s", mob.health(), mob.maxHealth(), age)));
    }

    private static void describeWarden(WardenView warden, List<Component> lines) {
        heading(lines, "Warden anger");
        lines.add(Component.literal(angerLabel(warden) + " · Angry at " + warden.angryThreshold())
                .withColor(angerColor(warden)));
        if (warden.suspect() != null) {
            var suspect = warden.suspect();
            lines.add(Component.literal("Leading suspect  " + targetName(suspect) + " · " + coords(suspect.position())));
        }
        if (warden.disturbance() != null) {
            lines.add(muted("Remembered disturbance  " + coords(warden.disturbance())));
        }
    }

    private static void describeTerrain(MobView mob, AreaScan scan, List<Component> lines) {
        lines.add(Component.empty());
        heading(lines, "Terrain estimate");
        if (!"ground".equals(mob.navigation())) {
            lines.add(muted("Terrain scans are available for ground navigation."));
            return;
        }
        if (scan == null || !mob.id().equals(scan.mob())) {
            lines.add(muted("Scan terrain around this mob or compare with nearby fence gates open."));
            return;
        }
        lines.add(Component.literal(scan.connected() + " connected surfaces · " + scan.radius() + "-block scan"));
        if ("open_gates".equals(scan.mode())) {
            if (!scan.complete()) {
                lines.add(warning("Comparing…"));
            } else if (scan.comparisonAvailable()) {
                lines.add(Component.literal("+" + scan.additional() + " with gates open · "
                        + scan.gates() + " newly passable gates").withColor(0x68E5F8));
            } else {
                lines.add(warning("Gate comparison unavailable"));
            }
        } else if (!scan.complete()) {
            lines.add(warning("Scanning…"));
        }
        if (scan.complete() && scan.truncated()) {
            lines.add(warning("Some terrain is unknown or outside the scan."));
        }
        if (!scan.note().isBlank()) lines.add(muted(scan.note()));
        lines.add(muted("Rescan after changing gates, paths, or trenches."));
    }

    private static void describeVillager(MobView mob, String dimension, Optional<SchedulePreview> preview,
            List<Component> lines) {
        if (!"villager".equals(mob.category())) return;
        lines.add(Component.empty());
        heading(lines, "Villager");
        lines.add(Component.literal("Activity  " + titleCase(mob.activity())));
        lines.add(Component.literal("Carried food points  " + mob.inventoryFoodUnits()
                + " · " + (mob.sleeping() ? "Sleeping" : "Awake")));
        lines.add(Component.literal("Individual breeding check  " + (mob.canBreed() ? "Passed" : "Waiting")));
        if (mob.bell() != null) {
            lines.add(muted("Meeting bell  " + coords(mob.bell().center()) + " · "
                    + Math.round(mob.bell().hearingRadius()) + "-block nominal hearing range"));
        }
        if (!mob.destinations().isEmpty()) {
            lines.add(Component.empty());
            heading(lines, "Remembered destinations");
            for (Destination destination : mob.destinations()) {
                String dim = destination.dimension().equals(dimension) ? "" : " · " + destination.dimension();
                lines.add(Component.literal(titleCase(destination.kind()) + "  "
                        + destination.x() + ", " + destination.y() + ", " + destination.z() + dim));
            }
        }
        preview.ifPresent(schedule -> {
            lines.add(Component.empty());
            heading(lines, "Schedule preview");
            lines.add(Component.literal(clock(schedule.tick()) + "  " + titleCase(schedule.activity())));
            schedule.destination().ifPresent(destination -> lines.add(Component.literal("Current "
                    + destination.kind() + " assignment  " + destination.x() + ", " + destination.y() + ", " + destination.z())));
            lines.add(muted("Hourly schedule sample. Live events can interrupt it."));
        });
    }

    private static void describeTrades(TradeListing trades, Function<String, Component> itemName, List<Component> lines) {
        heading(lines, "Trades");
        lines.add(Component.literal("Level " + trades.level() + " · " + trades.experience() + " experience"));
        if (trades.offers().isEmpty()) {
            lines.add(muted(trades.generated() ? "This villager has no stored offers."
                    : "The game hasn't generated offers for this villager yet."));
            return;
        }
        lines.add(muted("Base prices. Demand and player discounts can change the trading screen price."));
        for (TradeOffer offer : trades.offers()) {
            lines.add(Component.empty());
            MutableComponent row = Component.literal("• ").append(tradeItem(offer.first(), itemName));
            if (offer.second() != null) {
                row.append(Component.literal(" + ").withColor(PanelStyle.MUTED)).append(tradeItem(offer.second(), itemName));
            }
            row.append(Component.literal(" → ").withColor(PanelStyle.MUTED))
                    .append(tradeItem(offer.result(), itemName).withColor(PanelStyle.GOOD));
            lines.add(row);
            String stock = offer.outOfStock() ? "Out of stock" : (offer.maxUses() - offer.uses()) + " remaining";
            lines.add(Component.literal(stock + " · " + offer.uses() + "/" + offer.maxUses() + " used")
                    .withColor(offer.outOfStock() ? PanelStyle.WARNING : PanelStyle.MUTED));
        }
        if (trades.truncated()) lines.add(warning("Additional offers were omitted from this sample."));
    }

    private static MutableComponent tradeItem(TradeItem item, Function<String, Component> itemName) {
        MutableComponent label = Component.literal(item.count() + " × ").append(itemName.apply(item.item()));
        if (!item.detail().isBlank()) label.append(Component.literal(" (" + item.detail() + ")").withColor(PanelStyle.MUTED));
        return label;
    }

    /** The registered item's display name, or the raw ID for unknown items. */
    static Component registryItemName(String item) {
        ResourceLocation id = ResourceLocation.tryParse(item);
        return id == null ? Component.literal(item)
                : BuiltInRegistries.ITEM.getOptional(id).map(Item::getDescription)
                        .orElseGet(() -> Component.literal(item));
    }
}
