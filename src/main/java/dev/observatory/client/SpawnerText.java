package dev.observatory.client;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.SpawnerRow;
import net.minecraft.network.chat.Component;

/**
 * Words for a monster spawner's Nearby row and for a chosen spawner in the World tab. Pure
 * functions of their arguments; each key carries its English text as a fallback.
 */
final class SpawnerText {
    private SpawnerText() {}

    /** "Zombie spawner", or a plain label when the next entry stores no type. */
    static String name(SpawnerRow row) {
        if (row.entityId().isBlank()) {
            return text("observatory_debug.nearby.spawner.unknown", "Spawner · mob type unavailable");
        }
        return text("observatory_debug.nearby.spawner.name", "%s spawner", PanelText.typeName(row.entityId()));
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
    static String info(SpawnerRow row) { return status(row) + " · " + PanelText.coords(row.block()); }

    /** How the World tab names a spawner the player chose, in place of "the nearest". */
    static String chosen(BlockPoint target) { return "the spawner you chose at " + PanelText.coords(target); }

    private static String text(String key, String english, Object... arguments) {
        return Component.translatableWithFallback(key, english, arguments).getString();
    }
}
