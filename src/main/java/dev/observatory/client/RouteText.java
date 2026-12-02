package dev.observatory.client;

import static dev.observatory.client.PanelText.coords;
import static dev.observatory.client.PanelText.duration;
import static dev.observatory.client.PanelText.heading;
import static dev.observatory.client.PanelText.muted;
import static dev.observatory.client.PanelText.titleCase;
import static dev.observatory.client.PanelText.warning;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.model.InspectionData.MobView;

import dev.observatory.model.RouteHistory;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.chat.Component;

/** Builds the Routes tab's recording summary. Pure functions of their arguments. */
final class RouteText {
    private RouteText() {}

    /**
     * What the Routes tab knows about the recording.
     *
     * @param selected the selected mob's latest view, or null
     * @param hasSelection whether a mob is selected, observed or not
     * @param playbackIndex the chosen sample, or -1 to follow the latest
     * @param mobs the mobs in the latest snapshot
     */
    record Input(RouteHistory route, MobView selected, boolean hasSelection, boolean fresh, int playbackIndex, boolean trace,
            boolean heatmap, List<MobView> mobs, String snapshotMessage) {}

    /** The sample shown for a playback index: the latest for -1, otherwise clamped to the recording. */
    static int sampleIndex(int playbackIndex, int count) {
        int last = count - 1;
        return playbackIndex < 0 ? last : Math.min(last, playbackIndex);
    }

    static List<Component> details(Input input) {
        RouteHistory route = input.route();
        MobView selected = input.selected();
        RouteHistory.Status status = route.status();
        boolean recording = status == RouteHistory.Status.RECORDING;
        boolean empty = status == RouteHistory.Status.EMPTY;

        List<Component> lines = new ArrayList<>();
        if (empty) {
            if (selected != null) {
                lines.add(Component.literal("Selected mob  " + selected.name()));
            } else if (input.hasSelection()) {
                lines.add(Component.translatable("observatory_debug.reason.unobserved").withColor(PanelStyle.WARNING));
            } else {
                lines.add(Component.literal("Select a mob from Nearby or with Inspect click."));
            }
            lines.add(muted("Record up to five minutes of observed movement for one mob."));
        } else {
            heading(lines, "Recording for " + route.name());
            String label = switch (status) {
                case RECORDING -> "Recording";
                case STOPPED -> "Stopped";
                case LIMIT_REACHED -> "Capture limit reached";
                case EMPTY -> "No recording";
            };
            List<RouteHistory.Sample> samples = route.samples();
            lines.add(Component.literal(label + " · " + duration(route.elapsedTicks()) + " · "
                    + samples.size() + (samples.size() == 1 ? " sample" : " samples") + " · " + route.gaps()
                    + (route.gaps() == 1 ? " gap" : " gaps")));
            if (recording && (!input.fresh() || input.mobs().stream()
                    .noneMatch(mob -> mob.id().equals(route.target())))) {
                lines.add(warning("Waiting for a new observation of this mob."));
            }
            if (!samples.isEmpty()) {
                int index = sampleIndex(input.playbackIndex(), samples.size());
                RouteHistory.Sample sample = samples.get(index);
                lines.add(Component.empty());
                String title = input.playbackIndex() < 0 ? "Latest sample" : "Sample " + (index + 1);
                heading(lines, title + " · " + duration(sample.tick()));
                lines.add(Component.literal("Position  " + coords(sample.position())));
                if (!sample.activity().isBlank()) {
                    lines.add(Component.literal("Activity  " + titleCase(sample.activity())));
                }
                if (index > 0 && !sample.connectedToPrevious()) {
                    lines.add(warning("Gap before this position"));
                }
            }
        }
        if (!empty && input.trace()) {
            lines.add(Component.empty());
            if (input.heatmap()) {
                var heatmap = route.visitHeatmap(input.playbackIndex());
                heading(lines, "Visit heatmap");
                lines.add(Component.literal(heatmap.cells().size() + " blocks sampled · " + heatmap.peakSamples()
                        + " at the busiest block"));
                var low = Component.literal("Low").withColor(OverlayRenderer.VISITS_LOW_COLOR);
                var high = Component.literal("High").withColor(OverlayRenderer.VISITS_HIGH_COLOR);
                lines.add(low.append(muted(" → ")).append(high).append(muted(" observation count")));
                lines.add(muted("Includes samples through the selected point on the timeline."));
            } else {
                lines.add(Component.literal("White trace joins sampled positions. Breaks mark gaps in observation.")
                        .withColor(OverlayRenderer.ROUTE_COLOR));
            }
        }
        if (!input.fresh() && !input.snapshotMessage().isBlank()) lines.add(muted(input.snapshotMessage()));
        return lines;
    }
}
