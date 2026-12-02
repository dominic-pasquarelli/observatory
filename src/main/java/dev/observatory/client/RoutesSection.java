package dev.observatory.client;

import static dev.observatory.client.PanelText.duration;
import static dev.observatory.client.PanelText.titleCase;

import dev.observatory.api.ClientDisplay.RouteDisplay;
import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.ConfirmButton;
import dev.observatory.client.gui.DetailPane;
import dev.observatory.client.gui.Tooltips;
import dev.observatory.model.InspectionData.MobView;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.RouteHistory;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Routes: record one mob's observed movement and scrub through the samples. */
final class RoutesSection extends AbstractSection {
    private static final Tooltip RECORD_HELP = Tooltip.create(Component.literal("Capture positions from the selected mob."));
    private static final Tooltip STOP_HELP = Tooltip.create(Component.literal("Finish recording and keep the captured route."));
    private static final Component RECORD = Component.literal("Record");
    private static final Component REPLACE = Component.literal("Replace");
    private static final Component CLEAR = Component.literal("Clear");
    private static final Component CONFIRM_REPLACE = Component.translatable("observatory_debug.routes.replace.confirm");
    private static final Component CONFIRM_CLEAR = Component.translatable("observatory_debug.routes.clear.confirm");
    private static final long CONFIRM_SECONDS = ConfirmButton.WINDOW_MILLIS / 1000;
    private RouteSlider routeSlider;
    private CycleButton<RouteDisplay> routeDisplayButton;
    private DetailPane routeDetails;
    private ConfirmButton routeStartButton, routeClearButton;
    private Button routeStopButton;
    private UUID shownSelection;
    private RouteHistory.Status displayedRouteStatus;
    private boolean displayedRouteFresh;
    private int shownRoutePlayback;

    RoutesSection(PanelHost host, PanelLayout layout) { super(host, layout); }

    @Override public void init() {
        shownRoutePlayback = ClientState.routePlaybackIndex;
        int modeWidth = 84;
        routeSlider = host.place(new RouteSlider(innerLeft(), contentTop(), innerWidth() - modeWidth - GAP));
        routeDisplayButton = host.place(CycleButton.builder((RouteDisplay value) -> Component.literal(titleCase(value.name())))
                .withValues(RouteDisplay.values()).withInitialValue(routeDisplay()).displayOnlyValue()
                .create(innerRight() - modeWidth, contentTop(), modeWidth, BUTTON_HEIGHT, Component.literal("Recorded route display"),
                        (button, value) -> {
                            ClientState.setRouteDisplay(value);
                            updateRoutes();
                        }));
        routeDisplayButton.setTooltip(Tooltip.create(Component.literal("Choose a trail, a visit heatmap, or no recorded route overlay.")));

        int detailTop = contentTop() + 24;
        routeDetails = host.place(new DetailPane(font, innerLeft(), detailTop, innerWidth() - 8,
                Component.literal("Route recording details")));
        routeDetails.setHeight(Math.max(1, footer() - detailTop - GAP));

        int actionWidth = (innerWidth() - 3 * GAP - 72) / 3;
        routeStartButton = host.place(new ConfirmButton(innerLeft(), footer(), actionWidth, RECORD, () -> {
            ClientState.startRouteRecording();
            routeDetails.scrollToTop();
            updateRoutes();
        }));
        routeStopButton = host.place(button("Stop", innerLeft() + actionWidth + GAP, footer(), actionWidth, () -> {
            ClientState.stopRouteRecording();
            updateRoutes();
        }));
        routeClearButton = host.place(new ConfirmButton(innerLeft() + 2 * (actionWidth + GAP), footer(), actionWidth, CLEAR,
                () -> {
                    ClientState.clearRouteRecording();
                    updateRoutes();
                }));
        routeStopButton.setTooltip(STOP_HELP);
    }

    @Override public void tick(Snapshot snapshot, boolean changed) {
        if (changed || displayedRouteStatus != ClientState.routeHistory().status()
                || displayedRouteFresh != ClientState.isFresh() || shownRoutePlayback != ClientState.routePlaybackIndex
                || routeDisplayButton.getValue() != routeDisplay() || !Objects.equals(shownSelection, ClientState.selected())) {
            updateRoutes();
        }
    }

    @Override public GuiEventListener initialFocus() {
        return routeSlider.active ? routeSlider : routeStartButton.active ? routeStartButton : null;
    }

    /** Left and Right step through samples and Home and End jump to the ends, wherever focus is. */
    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        int count = ClientState.routeHistory().samples().size();
        if (count < 2) return false;
        int current = RouteText.sampleIndex(ClientState.routePlaybackIndex, count);
        int target = switch (key) {
            case GLFW.GLFW_KEY_LEFT -> current - 1;
            case GLFW.GLFW_KEY_RIGHT -> current + 1;
            case GLFW.GLFW_KEY_HOME -> 0;
            case GLFW.GLFW_KEY_END -> count - 1;
            default -> Integer.MIN_VALUE;
        };
        if (target == Integer.MIN_VALUE) return false;
        routeSlider.selectSample(Math.clamp(target, 0, count - 1), count);
        routeSlider.sync(ClientState.routeHistory());
        return true;
    }

    private static RouteDisplay routeDisplay() {
        return !ClientState.routeTrace ? RouteDisplay.OFF
                : ClientState.routeHeatmap ? RouteDisplay.HEATMAP : RouteDisplay.TRAIL;
    }

    private void updateRoutes() {
        shownRoutePlayback = ClientState.routePlaybackIndex;
        routeDisplayButton.setValue(routeDisplay());
        RouteHistory route = ClientState.routeHistory();
        MobView selected = ClientState.selectedView();
        displayedRouteStatus = route.status();
        displayedRouteFresh = ClientState.isFresh();
        boolean recording = displayedRouteStatus == RouteHistory.Status.RECORDING;
        boolean empty = displayedRouteStatus == RouteHistory.Status.EMPTY;
        shownSelection = ClientState.selected();
        // Replacing or clearing a capture throws away up to five minutes of samples, so both ask twice.
        String selectedName = selected == null ? "" : selected.name();
        boolean replaces = !empty && !recording;
        routeStartButton.configure(replaces ? REPLACE : RECORD, replaces, CONFIRM_REPLACE,
                Tooltips.of(Component.translatable("observatory_debug.routes.replace.armed", CONFIRM_SECONDS, route.name())));
        Component recordBlocked = recording ? Reasons.RECORDING : Reasons.selection();
        if (recordBlocked == null && !displayedRouteFresh) recordBlocked = Reasons.NOT_FRESH;
        Availability.apply(routeStartButton, recordBlocked, !replaces ? RECORD_HELP : Tooltips.of(Component.translatable(
                "observatory_debug.routes.replace.tooltip", selectedName, route.name(), duration(route.elapsedTicks()))));
        Availability.apply(routeStopButton, recording ? null : Reasons.NOT_RECORDING, STOP_HELP);
        routeClearButton.configure(CLEAR, !empty, CONFIRM_CLEAR,
                Tooltips.of(Component.translatable("observatory_debug.routes.clear.armed", CONFIRM_SECONDS, route.name())));
        Availability.apply(routeClearButton, empty ? Reasons.NO_RECORDING : null,
                Tooltips.of(Component.translatable("observatory_debug.routes.clear.tooltip", route.name())));

        routeSlider.sync(route);
        Snapshot snapshot = ClientState.snapshot();
        routeDetails.setLines(RouteText.details(new RouteText.Input(route, selected, shownSelection != null, displayedRouteFresh,

                ClientState.routePlaybackIndex, ClientState.routeTrace, ClientState.routeHeatmap, snapshot.mobs(),
                snapshot.message())));
    }

    private final class RouteSlider extends AbstractSliderButton {
        RouteSlider(int x, int y, int width) {
            super(x, y, width, BUTTON_HEIGHT, Component.literal("Recording timeline"), 1);
            setTooltip(Tooltip.create(Component.translatable("observatory_debug.routes.timeline.tooltip")));
        }

        void sync(RouteHistory route) {
            int count = route.samples().size();
            active = count > 1;
            int index = RouteText.sampleIndex(ClientState.routePlaybackIndex, count);
            value = active ? (double) index / (count - 1) : 1;
            if (count == 0) {
                setMessage(Component.literal("Recording timeline"));
            } else {
                String label = ClientState.routePlaybackIndex < 0 ? "Latest" : "Sample " + (index + 1);
                setMessage(Component.literal(label + " · " + duration(route.samples().get(index).tick())));
            }
        }

        @Override protected void updateMessage() { sync(ClientState.routeHistory()); }

        @Override protected void applyValue() {
            int count = ClientState.routeHistory().samples().size();
            if (count > 1) selectSample((int) Math.round(value * (count - 1)), count);
        }

        private void selectSample(int index, int count) {
            int playback = index == count - 1 ? -1 : index;
            if (ClientState.routePlaybackIndex == playback) return;
            ClientState.setRoutePlayback(playback);
            updateRoutes();
        }
    }
}
