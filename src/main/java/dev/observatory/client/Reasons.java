package dev.observatory.client;

import net.minecraft.network.chat.Component;

/**
 * Why a panel control is unavailable. Each method returns null when its condition does not block
 * the control, so callers can chain checks with {@code ||}-style fallbacks.
 */
final class Reasons {
    static final Component PAUSED = key("paused");
    static final Component NOT_FRESH = key("not_fresh");
    static final Component SAVING = key("saving");
    static final Component NO_ROW = key("no_row");
    static final Component NO_SELECTION = key("no_selection");
    static final Component UNOBSERVED = key("unobserved");
    static final Component NOT_GROUND = key("not_ground");
    static final Component RECORDING = key("recording");
    static final Component NOT_RECORDING = key("not_recording");
    static final Component NO_RECORDING = key("no_recording");
    static final Component NO_VILLAGER = key("no_villager");
    static final Component NO_WORLD_LAYER = key("no_world_layer");
    static final Component NO_ENCLOSURE = key("no_enclosure");
    static final Component ENCLOSURE_PENDING = key("enclosure_pending");
    static final Component NO_ANIMAL = key("no_animal");
    static final Component NO_MATES = key("no_mates");
    private static String restrictionText;
    private static Component restriction;

    private Reasons() {}

    private static Component key(String name) { return Component.translatable("observatory_debug.reason." + name); }

    /** Server tools are missing or denied; the wording matches the session status tooltip. */
    static Component serverTools() {
        if (ClientState.serverToolsAvailable()) return null;
        String text = ClientState.serverToolsRestriction();
        if (!text.equals(restrictionText)) {
            restrictionText = text;
            restriction = Component.literal(text);
        }
        return restriction;
    }

    /** Inspection is paused or the latest observation is stale. */
    static Component live() {
        if (!ClientState.enabled) return PAUSED;
        return ClientState.isFresh() ? null : NOT_FRESH;
    }

    /** No mob is selected, or the selected one is not in the latest observation. */
    static Component selection() {
        if (ClientState.selected() == null) return NO_SELECTION;
        return ClientState.selectedView() == null ? UNOBSERVED : null;
    }
}
