package dev.observatory.client;

import dev.observatory.api.ObservatoryPanel.Tab;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.chat.Component;

/**
 * How the panel's tabs are grouped and ordered for a reader. This display order, not the
 * {@link Tab} declaration order that the SDK keeps stable, drives the navigation column, the
 * number keys and Ctrl+Tab.
 */
final class PanelTabs {
    /** A labelled run of tabs in the navigation column. */
    record Group(String key, List<Tab> tabs) {
        Component title() { return Component.translatable("observatory_debug.tabs.group." + key); }
    }

    static final List<Group> GROUPS = List.of(
            new Group("mobs", List.of(Tab.NEARBY, Tab.INSPECTOR, Tab.ROUTES)),
            new Group("checks", List.of(Tab.WORLD, Tab.ENCLOSURE, Tab.BEES, Tab.VILLAGE)),
            new Group("display", List.of(Tab.OVERLAYS, Tab.PALETTE, Tab.SITE)));

    /** Every tab once, in the order the navigation column shows them. */
    static final List<Tab> ORDER = order();

    private PanelTabs() {}

    private static List<Tab> order() {
        var tabs = new ArrayList<Tab>();
        for (Group group : GROUPS) tabs.addAll(group.tabs());
        if (tabs.size() != Tab.values().length || !tabs.containsAll(List.of(Tab.values()))) {
            throw new IllegalStateException("Every panel tab must appear in exactly one group");
        }
        return List.copyOf(tabs);
    }

    /** The tab a number key opens: 1 for the first tab shown. Null when no tab has that number. */
    static Tab byNumber(int number) {
        return number >= 1 && number <= ORDER.size() ? ORDER.get(number - 1) : null;
    }

    static int numberOf(Tab tab) { return ORDER.indexOf(tab) + 1; }

    /** The tab {@code steps} places after {@code from} in display order, wrapping at both ends. */
    static Tab step(Tab from, int steps) {
        return ORDER.get(Math.floorMod(ORDER.indexOf(from) + steps, ORDER.size()));
    }

    /** One line saying what the tab is for, shown beside its name in the title row. */
    static Component purpose(Tab tab) {
        return Component.translatable("observatory_debug.tabs.purpose." + switch (tab) {
            case NEARBY -> "nearby";
            case INSPECTOR -> "inspector";
            case ROUTES -> "routes";
            case WORLD -> "world";
            case ENCLOSURE -> "enclosure";
            case BEES -> "bees";
            case VILLAGE -> "village";
            case OVERLAYS -> "overlays";
            case PALETTE -> "palette";
            case SITE -> "site";
        });
    }
}
