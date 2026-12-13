package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel.NearbyCategory;
import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.EntityTarget;
import dev.observatory.model.InspectionData.Point;
import dev.observatory.model.InspectionData.WardenView;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

/** Formatting shared by the panel's text builders. Pure functions of their arguments. */
final class PanelText {
    private PanelText() {}

    static String shortId(String value) {
        int namespace = value.indexOf(':');
        return namespace < 0 ? value : value.substring(namespace + 1);
    }

    /** {@code minecraft:iron_golem} becomes {@code Iron golem}; a blank key becomes {@code Unknown}. */
    static String titleCase(String key) {
        String name = shortId(key).toLowerCase(Locale.ROOT).replace('_', ' ');
        return name.isBlank() ? "Unknown" : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    static String coords(Point point) {
        return (int) Math.floor(point.x()) + ", " + (int) Math.floor(point.y()) + ", " + (int) Math.floor(point.z());
    }

    static String coords(BlockPoint point) {
        return point.x() + ", " + point.y() + ", " + point.z();
    }

    /** Day time as a 24-hour clock where tick 0 is 06:00. */
    static String clock(int tick) {
        int minutes = Math.floorMod(tick + 6000, 24000) * 60 / 1000;
        return String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60);
    }

    static String duration(long ticks) {
        long seconds = ticks / 20;
        return seconds < 60 ? seconds + "s" : seconds / 60 + "m " + seconds % 60 + "s";
    }

    static String typeName(String type) {
        return Component.translatableWithFallback("entity." + type.replace(':', '.'), titleCase(type)).getString();
    }

    static String targetName(EntityTarget target) {
        return target.name().isBlank() ? typeName(target.type()) : target.name();
    }

    static String tabName(Tab tab) { return titleCase(tab.name()); }

    static Component categoryLabel(NearbyCategory category) {
        return Component.literal(switch (category) {
            case ALL -> "All";
            case VILLAGER -> "Villagers";
            case LIVESTOCK -> "Livestock";
            case HOSTILE -> "Hostiles";
            case OTHER -> "Other mobs";
            case SPAWNERS -> "Spawners";
        });
    }

    /** The category of a mob's reported category id; never the spawner category, which holds no mobs. */
    static NearbyCategory categoryFromId(String id) {
        for (NearbyCategory value : NearbyCategory.values()) {
            if (value != NearbyCategory.SPAWNERS && value.name().equalsIgnoreCase(id)) return value;
        }
        return NearbyCategory.OTHER;
    }

    static String angerLabel(WardenView warden) {
        return titleCase(warden.state()) + " · Anger " + warden.anger();
    }

    static int angerColor(WardenView warden) {
        return switch (warden.state()) {
            case "angry" -> OverlayRenderer.ATTACK_TARGET_COLOR;
            case "agitated" -> PanelStyle.WARNING;
            default -> PanelStyle.MUTED;
        };
    }

    static void heading(List<Component> lines, String title) {
        lines.add(Component.literal(title).withStyle(ChatFormatting.BOLD));
    }

    static Component muted(String text) { return Component.literal(text).withColor(PanelStyle.MUTED); }
    static Component warning(String text) { return Component.literal(text).withColor(PanelStyle.WARNING); }
}
