package dev.observatory.map;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

/**
 * The chat lines that hand out a browser map link. A player who can run {@code /observatory_map} gets the
 * editing link, because the command already requires the same rights as {@code manage}, along with a
 * view-only link to copy for sharing. The console and RCON get the view-only link unless they ask for
 * {@code manage}, so a routine {@code start} doesn't write the management key to the server log.
 */
final class MapLinkMessage {
    private MapLinkMessage() {}

    /** A clickable part of a line: it opens {@code url}, or copies it to the clipboard. */
    record Link(String text, String url, boolean copy, String hover) {}

    /** One chat line: {@code before}, then an optional link, then {@code after}. */
    record Line(String before, Link link, String after) {
        /** The line as plain text, as the console shows it. */
        String text() {
            return before + (link == null ? "" : link.text()) + after;
        }

        Component component() {
            MutableComponent line = Component.literal(before);
            if (link != null) {
                line.append(Component.literal(link.text()).withStyle(style -> style.withColor(ChatFormatting.AQUA)
                        .withUnderlined(true)
                        .withClickEvent(new ClickEvent(link.copy() ? ClickEvent.Action.COPY_TO_CLIPBOARD : ClickEvent.Action.OPEN_URL,
                                link.url()))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(link.hover())))));
            }
            return after.isEmpty() ? line : line.append(after);
        }
    }

    /** Whether a request opens the map with editing: always for a player, and for the console only on {@code manage}. */
    static boolean editing(boolean player, boolean manageRequested) {
        return player || manageRequested;
    }

    /**
     * @param viewUrl the map link that can only view
     * @param editUrl the management link
     * @param editing whether to hand out the management link, see {@link #editing}
     * @param player whether the lines go to a player, who gets a copy action for the view-only link
     * @param dedicated whether the map runs on a dedicated server, which needs a forwarded port remotely
     * @param port the listener's loopback port
     */
    static List<Line> lines(String viewUrl, String editUrl, boolean editing, boolean player, boolean dedicated, int port) {
        List<Line> lines = new ArrayList<>();
        String url = editing ? editUrl : viewUrl;
        lines.add(new Line("Observatory World Map ", new Link(url, url, false,
                editing ? "Open the map with editing" : "Open the view-only map"), ""));
        if (editing) {
            String warning = "This private link can edit waypoints, routes and airships, and activate browser updates.";
            lines.add(player
                    ? new Line(warning + " To share a view-only map, copy the ",
                            new Link("view-only link", viewUrl, true, "Copy a link that can only view the map"), ".")
                    : new Line(warning + " Use observatory_map link for a view-only link.", null, ""));
        } else {
            lines.add(new Line("For editing, run observatory_map manage.", null, ""));
        }
        if (dedicated) {
            lines.add(new Line("For access from another computer, forward server loopback port " + port
                    + " to the same local port.", null, ""));
        }
        return lines;
    }
}
