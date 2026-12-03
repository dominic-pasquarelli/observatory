package dev.observatory.client;

import dev.observatory.network.NavigationSnapshotPayload;
import dev.observatory.network.NavigationSnapshotPayload.Pin;
import dev.observatory.network.NavigationSnapshotPayload.RouteChoice;
import dev.observatory.network.NavigationSnapshotPayload.Status;
import dev.observatory.network.NavigationSnapshotPayload.Zone;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

final class NavigationScreen extends Screen {
    private static final int WHITE = 0xFFFFFF;
    private static final int MUTED = 0xB8B8B8;
    private static final int ACCENT = 0x69DDC8;
    private static final int WARNING = 0xFFCE74;
    private final Screen parent;
    private int left, right, top, bottom;
    private Page page = Page.APPROACHES;
    private ChartList rows;
    private Button previous, next, clear;
    private CycleButton<NavigationClient.Display> display;
    private NavigationSnapshotPayload shown;
    private boolean closing;

    NavigationScreen(Screen parent) {
        super(Component.literal("Navigation"));
        this.parent = parent;
    }

    @Override protected void init() {
        int panelWidth = Math.min(396, width - 12);
        int panelHeight = Math.min(252, height - 12);
        left = (width - panelWidth) / 2;
        right = left + panelWidth;
        top = (height - panelHeight) / 2;
        bottom = top + panelHeight;
        int x = left + 8, room = panelWidth - 16;
        int tabWidth = Math.min(94, (room - 120) / 3);
        for (Page tab : Page.values()) {
            Button button = addRenderableWidget(Button.builder(Component.literal(tab.label), pressed -> switchPage(tab))
                    .bounds(x + tab.ordinal() * (tabWidth + 4), top + 24, tabWidth, 20).build());
            button.active = page != tab;
        }
        display = addRenderableWidget(CycleButton.builder(NavigationScreen::displayLabel)
                .withValues(NavigationClient.availableDisplays()).withInitialValue(NavigationClient.display())
                .displayOnlyValue().create(right - 108, top + 24, 100, 20, Component.literal("Navigation display"),
                        (button, mode) -> NavigationClient.setDisplay(mode)));
        display.setTooltip(Tooltip.create(Component.literal("Choose where to show pins and the active gate.")));
        int footer = bottom - 27;
        int listBottom = footer - (page == Page.APPROACHES ? 38 : 16);
        rows = addRenderableWidget(new ChartList(x, room, top + 51, Math.max(12, listBottom - top - 51)));
        if (page == Page.APPROACHES) {
            int buttonWidth = Math.min(78, (room - 71) / 3);
            previous = addRenderableWidget(Button.builder(Component.literal("Previous"), button -> NavigationClient.changeGate(-1))
                    .bounds(x, footer, buttonWidth, 20).build());
            next = addRenderableWidget(Button.builder(Component.literal("Next gate"), button -> NavigationClient.changeGate(1))
                    .bounds(x + buttonWidth + 4, footer, buttonWidth, 20).build());
            clear = addRenderableWidget(Button.builder(Component.literal("Clear"), button -> NavigationClient.select(""))
                    .bounds(x + 2 * (buttonWidth + 4), footer, buttonWidth, 20).build());
            clear.setTooltip(Tooltip.create(Component.literal("Clear the active approach.")));
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> onClose())
                .bounds(right - 68, footer, 60, 20).build());
        shown = null;
        refresh();
    }

    private void switchPage(Page selected) {
        page = selected;
        rebuildWidgets();
    }

    /** Approaches can be selected. Pins and landing zones are listed for reference. */
    private enum Page {
        APPROACHES("Approaches"), PINS("Pins"), ZONES("Zones");

        final String label;

        Page(String label) { this.label = label; }
    }

    private static Component displayLabel(NavigationClient.Display mode) {
        return Component.literal(switch (mode) {
            case OFF -> "HUD off";
            case OBSERVATORY -> "Radar";
            case JOURNEYMAP -> "JourneyMap";
        });
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { closing = true; }
    @Override public void tick() { refresh(); }

    private void refresh() {
        var snapshot = NavigationClient.current();
        if (snapshot != shown) {
            switch (page) {
                case PINS -> {
                    List<Pin> pins = snapshot == null ? List.of() : snapshot.pins();
                    if (shown == null || !shown.pins().equals(pins)) rows.updatePins(pins);
                }
                case ZONES -> {
                    List<Zone> zones = snapshot == null ? List.of() : snapshot.zones();
                    if (shown == null || !shown.zones().equals(zones)) rows.updateZones(zones);
                }
                case APPROACHES -> {
                    List<RouteChoice> choices = snapshot == null ? List.of() : snapshot.approaches();
                    if (shown == null || !shown.approaches().equals(choices)) rows.updateApproaches(choices);
                }
            }
            shown = snapshot;
        }
        display.active = snapshot != null && snapshot.status() == Status.READY;
        if (display.getValue() != NavigationClient.display()) display.setValue(NavigationClient.display());
        if (page == Page.APPROACHES) {
            var route = NavigationClient.currentRoute();
            previous.active = route != null && NavigationClient.gateIndex() > 0;
            next.active = route != null && NavigationClient.gateIndex() + 1 < route.gates().size();
            clear.active = !NavigationClient.approachId().isEmpty();
            rows.markSelected();
        }
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(left - 1, top - 1, right + 1, bottom + 1, 0xDD111111);
        renderMenuBackground(graphics, left, top, right - left, bottom - top);
        graphics.drawString(font, getTitle(), left + 8, top + 8, WHITE);
        String status = status();
        graphics.drawString(font, status, right - 8 - font.width(status), top + 8,
                shown != null && shown.status() == Status.READY ? ACCENT : WARNING);
        if (shown == null || shown.status() != Status.READY) return;
        if (page == Page.PINS) {
            if (shown.pinsTruncated()) drawLine(graphics, "Showing the 128 closest pins", bottom - 40, MUTED);
            return;
        }
        if (page == Page.ZONES) {
            if (shown.zonesTruncated()) drawLine(graphics, "Showing the 64 closest landing zones", bottom - 40, MUTED);
            return;
        }
        var route = NavigationClient.currentRoute();
        if (route == null) return;
        var gate = NavigationClient.activeGate();
        drawLine(graphics, (NavigationClient.gateIndex() + 1) + " / " + route.gates().size()
                + "    " + gate.name(), bottom - 61, WARNING);
        drawLine(graphics, String.format(Locale.ROOT, "X %.1f  Y %.1f  Z %.1f    Nose %03d°",
                gate.point().x(), gate.point().y(), gate.point().z(), NavigationHud.displayHeading(gate.headingDegrees())),
                bottom - 47, MUTED);
    }

    private String status() {
        if (!NavigationClient.connected()) return "Server support required";
        if (shown == null) return "Waiting for chart…";
        return switch (shown.status()) {
            case READY -> "Current dimension";
            case DENIED -> "Permission required";
            case UNAVAILABLE -> "Chart unavailable";
        };
    }

    private void drawLine(GuiGraphics graphics, String text, int y, int color) {
        graphics.drawString(font, font.plainSubstrByWidth(text, right - left - 16), left + 8, y, color);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        if (closing && minecraft != null && minecraft.screen == this) minecraft.setScreen(parent);
    }

    private final class ChartList extends ObjectSelectionList<ChartRow> {
        ChartList(int x, int width, int y, int height) {
            super(NavigationScreen.this.minecraft, width, height, y, 23);
            setX(x);
            centerListVertically = false;
        }

        @Override public int getRowWidth() { return getWidth() - 17; }
        @Override protected int getScrollbarPosition() { return getRight() - 6; }

        void updatePins(List<Pin> pins) {
            replaceEntries(pins.stream().map(pin -> new ChartRow(pin.name(), String.format(Locale.ROOT,
                    "X %.0f  Y %.0f  Z %.0f  ·  %s", pin.point().x(), pin.point().y(), pin.point().z(), pin.category()),
                    "", NavigationHud.pinColor(pin.category()))).toList());
            clampScrollAmount();
        }

        void updateZones(List<Zone> zones) {
            replaceEntries(zones.stream().map(zone -> new ChartRow(zone.name(), String.format(Locale.ROOT,
                    "X %.0f  Y %.0f  Z %.0f  ·  r %.1f  ·  %s%s", zone.center().x(), zone.center().y(), zone.center().z(),
                    zone.radius(), zone.category(), zone.headingDegrees() == null ? ""
                            : String.format(Locale.ROOT, "  ·  %03d°", NavigationHud.displayHeading(zone.headingDegrees()))),
                    "", NavigationHud.ZONE)).toList());
            clampScrollAmount();
        }

        void updateApproaches(List<RouteChoice> choices) {
            replaceEntries(choices.stream().map(route -> new ChartRow(route.name(), "", route.id(), WARNING)).toList());
            clampScrollAmount();
        }

        void markSelected() {
            setSelected(children().stream().filter(row -> row.routeId.equals(NavigationClient.approachId()))
                    .findFirst().orElse(null));
        }

        @Override protected void renderDecorations(GuiGraphics graphics, int mouseX, int mouseY) {
            if (!children().isEmpty()) return;
            String message = !NavigationClient.connected() ? "Connect to a server running Observatory."
                    : shown == null ? "Waiting for the server…"
                    : shown.status() == Status.DENIED ? "Ask the server operator for inspection access."
                    : shown.status() == Status.UNAVAILABLE ? "Navigation data could not be loaded."
                    : switch (page) {
                        case PINS -> "No pins in this dimension.";
                        case ZONES -> "No landing zones in this dimension.";
                        case APPROACHES -> "No approaches in this dimension.";
                    };
            graphics.drawCenteredString(font, font.plainSubstrByWidth(message, getWidth() - 12),
                    getX() + getWidth() / 2, getY() + 7, MUTED);
        }

        @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
            var focused = getFocused();
            if (focused != null && !focused.routeId.isEmpty()
                    && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER || key == GLFW.GLFW_KEY_SPACE)) {
                NavigationClient.select(focused.routeId);
                return true;
            }
            return super.keyPressed(key, scanCode, modifiers);
        }
    }

    private final class ChartRow extends ObjectSelectionList.Entry<ChartRow> {
        private final String title, subtitle, routeId;
        private final int color;

        ChartRow(String title, String subtitle, String routeId, int color) {
            this.title = title;
            this.subtitle = subtitle;
            this.routeId = routeId;
            this.color = color;
        }

        @Override public Component getNarration() {
            return Component.literal(routeId.isEmpty() ? title + ", " + subtitle : title + ". Press Enter to select.");
        }

        @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button != 0 || routeId.isEmpty()) return false;
            NavigationClient.select(routeId);
            return true;
        }

        @Override public void render(GuiGraphics graphics, int index, int y, int x, int width, int height,
                int mouseX, int mouseY, boolean hovered, float partialTick) {
            if (hovered && !routeId.isEmpty() && rows.getSelected() != this) {
                graphics.fill(x, y, x + width, y + height, 0x22FFFFFF);
            }
            int center = y + height / 2;
            NavigationHud.diamond(graphics, x + 7, center, color);
            graphics.drawString(font, font.plainSubstrByWidth(title, width - 18), x + 15,
                    subtitle.isEmpty() ? center - 4 : y, WHITE);
            if (!subtitle.isEmpty()) graphics.drawString(font, font.plainSubstrByWidth(subtitle, width - 18),
                    x + 15, y + 11, MUTED);
        }
    }
}
