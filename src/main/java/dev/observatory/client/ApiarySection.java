package dev.observatory.client;

import dev.observatory.client.ApiaryClient.Layer;
import dev.observatory.client.ApiaryText.Line;
import dev.observatory.client.ApiaryText.Tone;
import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.DetailPane;
import dev.observatory.client.gui.IconButton;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.gui.Tooltips;
import dev.observatory.model.ApiaryData.MarkerKind;
import dev.observatory.model.ApiaryData.Status;
import dev.observatory.model.ApiaryData.View;
import dev.observatory.model.InspectionData.Snapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.Items;

/**
 * Bees: a check of a picked hive. The header and the details keep what is seen now, the airspace
 * bees can reach, and the model's estimates apart; the layer toggles choose what the world shows.
 */
final class ApiarySection extends AbstractSection {
    private static final Tooltip PICK_HELP = Tooltip.create(Component.literal(
            "Return to the world to click a beehive or bee nest"));
    private static final Tooltip RESCAN_HELP = Tooltip.create(Component.literal(
            "Check this hive again, for example after changing the space around it"));
    private static final Tooltip CLEAR_HELP = Tooltip.create(Component.literal("Hide the bee check and its markers"));
    private static final Tooltip CURRENT_HELP = Tooltip.create(Component.literal(
            "Model the bees seen now, in and around each hive"));
    private static final Tooltip FULL_HELP = Tooltip.create(Component.literal(
            "Model every hive full of new bees, to plan a space before moving bees in"));
    private static final Component RUNNING = Component.translatable("observatory_debug.reason.apiary_running");
    private static final Component NO_HIVE = Component.translatable("observatory_debug.reason.no_hive");
    private static final int SUMMARY_TOP = 12;
    private static final int MODES_TOP = 26;
    private static final int LAYERS_TOP = 50;
    private static final int DETAILS_TOP = 75;
    private final List<IconButton> layerButtons = new ArrayList<>();
    private final List<Tooltip> layerHelp = new ArrayList<>();
    private IconButton currentButton, fullButton, pickButton;
    private Button rescanButton, clearButton;
    private DetailPane details;
    // Header text, rebuilt only when what it describes changes.
    private View shownView;
    private boolean shownPending, shownPicked, shownReady;
    private String shownRestriction;
    private String title = "", summary = "";
    private int titleColor = PanelStyle.WHITE, summaryColor = PanelStyle.MUTED;

    ApiarySection(PanelHost host, PanelLayout layout) { super(host, layout); }

    @Override public void init() {
        int half = (innerWidth() - GAP) / 2;
        currentButton = host.place(new IconButton("Bees seen now", Items.BEE_SPAWN_EGG, innerLeft(),
                contentTop() + MODES_TOP, half, () -> ApiaryClient.setFillHives(false), false));
        fullButton = host.place(new IconButton("Full hives", Items.HONEYCOMB, innerLeft() + half + GAP,
                contentTop() + MODES_TOP, innerWidth() - half - GAP, () -> ApiaryClient.setFillHives(true), false));

        Layer[] layers = Layer.values();
        int gap = 3;
        int each = (innerWidth() - (layers.length - 1) * gap) / layers.length;
        for (Layer layer : layers) {
            int x = innerLeft() + layer.ordinal() * (each + gap);
            int width = layer.ordinal() == layers.length - 1 ? innerRight() - x : each;
            var toggle = new IconButton(layerName(layer), Items.AIR, x, contentTop() + LAYERS_TOP, width,
                    () -> toggle(layer), ApiaryClient.shown(layer), false).asToggle();
            layerHelp.add(Tooltip.create(Component.literal(layerHelp(layer))));
            toggle.setTooltip(layerHelp.get(layer.ordinal()));
            layerButtons.add(host.place(toggle));
        }

        int detailTop = contentTop() + DETAILS_TOP;
        details = host.place(new DetailPane(font, innerLeft(), detailTop, innerWidth() - 8, Component.literal("Bee check")));
        details.setHeight(Math.max(17, footer() - 4 - detailTop));

        int actionWidth = (innerWidth() - 72 - 3 * GAP) / 3;
        int step = actionWidth + GAP;
        pickButton = host.place(new IconButton("Pick hive", Items.BEEHIVE, innerLeft(), footer(), actionWidth,
                ClientPanel::pickInWorld, false));
        rescanButton = host.place(button("Rescan", innerLeft() + step, footer(), actionWidth, ApiaryClient::refresh));
        clearButton = host.place(button("Clear", innerLeft() + 2 * step, footer(), actionWidth, ApiaryClient::clear));
        shownReady = false;
    }

    @Override public void tick(Snapshot snapshot, boolean changed) {
        View view = ApiaryClient.hasAnchor() ? snapshot.apiary() : null;
        boolean pending = ApiaryClient.pending();
        boolean picked = ApiaryClient.hasAnchor();
        String restriction = ClientState.clientOnly() ? ClientState.serverToolsRestriction() : null;
        if (!shownReady || view != shownView || pending != shownPending || picked != shownPicked
                || !Objects.equals(restriction, shownRestriction)) {
            // Snapshots carry a new but often equal view; only a real change rewrites the text.
            boolean same = shownReady && Objects.equals(view, shownView) && pending == shownPending
                    && picked == shownPicked && Objects.equals(restriction, shownRestriction);
            shownView = view;
            shownPending = pending;
            shownPicked = picked;
            shownRestriction = restriction;
            if (!same) update(view, pending, picked, restriction);
            shownReady = true;
        }
        updateActions(view, pending);
    }

    @Override public GuiEventListener initialFocus() { return ApiaryClient.hasAnchor() ? rescanButton : pickButton; }

    private void update(View view, boolean pending, boolean picked, String restriction) {
        String text = restriction != null && view == null ? restriction : ApiaryText.title(view, pending, picked);
        title = fit(text, innerWidth());
        titleColor = view == null ? PanelStyle.WHITE : switch (view.status()) {
            case READY -> PanelStyle.ACCENT;
            case SCANNING, SIMULATING -> PanelStyle.WHITE;
            case UNKNOWN, UNSUPPORTED -> PanelStyle.WARNING;
        };
        Line line = ApiaryText.summary(view);
        summary = line == null ? "" : fit(line.text(), innerWidth());
        summaryColor = line == null ? PanelStyle.MUTED : color(line.tone());

        var content = new ArrayList<Component>();
        if (view == null) {
            if (restriction == null) {
                content.add(Component.literal("Turn on Inspect, then left-click a beehive or bee nest. "
                        + "The check reads the loaded terrain around it, shows where bees can fly, and replays the "
                        + "vanilla bee rules many times to estimate where they get lost or die.")
                        .withColor(PanelStyle.MUTED));
            }
        } else {
            for (Line detail : ApiaryText.details(view)) {
                content.add(detail.text().isEmpty() ? Component.empty() : Component.literal(detail.text()).withColor(color(detail.tone())));
            }
            if (view.status() == Status.READY) {
                content.add(Component.empty());
                content.addAll(legend());
            }
        }
        details.setLines(content);
    }

    private void updateActions(View view, boolean pending) {
        Component restriction = Reasons.serverTools();
        boolean busy = pending || ApiaryClient.running();
        boolean picked = ApiaryClient.hasAnchor();
        Availability.apply(pickButton, restriction, PICK_HELP);
        Availability.apply(rescanButton, restriction != null ? restriction : !picked ? NO_HIVE : busy ? RUNNING : null,
                RESCAN_HELP);
        Availability.apply(clearButton, picked ? null : NO_HIVE, CLEAR_HELP);
        boolean full = ApiaryClient.fillHives();
        Availability.apply(currentButton, restriction, CURRENT_HELP);
        Availability.apply(fullButton, restriction, FULL_HELP);
        // The chosen mode is marked rather than clickable again.
        if (!full) currentButton.active = false;
        else fullButton.active = false;
        currentButton.setMarked(!full);
        fullButton.setMarked(full);
        for (Layer layer : Layer.values()) layerButtons.get(layer.ordinal()).setMarked(ApiaryClient.shown(layer));
        details.visible = view != null || !picked;
    }

    private void toggle(Layer layer) {
        ApiaryClient.setShown(layer, !ApiaryClient.shown(layer));
        IconButton button = layerButtons.get(layer.ordinal());
        button.setMarked(ApiaryClient.shown(layer));
        Tooltips.set(button, layerHelp.get(layer.ordinal()));
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, title, innerLeft(), contentTop(), titleColor);
        if (!summary.isEmpty()) graphics.drawString(font, summary, innerLeft(), contentTop() + SUMMARY_TOP, summaryColor);
    }

    private static List<Component> legend() {
        var lines = new ArrayList<Component>();
        lines.add(Component.literal("Legend").withColor(PanelStyle.WHITE));
        lines.add(Component.empty().append(swatch(ApiaryOverlay.REACH_COLOR)).append(label(" reachable air  "))
                .append(swatch(ApiaryOverlay.UNKNOWN_COLOR)).append(label(" unknown  "))
                .append(swatch(ApiaryOverlay.HEAT_LOW_COLOR)).append(swatch(ApiaryOverlay.HEAT_HIGH_COLOR))
                .append(label(" modelled time, low to high")));
        lines.add(Component.empty().append(swatch(ApiaryOverlay.color(MarkerKind.FLOWER))).append(label(" flower  "))
                .append(swatch(ApiaryOverlay.color(MarkerKind.WITHER_ROSE))).append(label(" wither rose  "))
                .append(swatch(ApiaryOverlay.color(MarkerKind.CACTUS))).append(label(" cactus  "))
                .append(swatch(ApiaryOverlay.color(MarkerKind.FIRE))).append(label(" fire  "))
                .append(swatch(ApiaryOverlay.color(MarkerKind.LAVA))).append(label(" lava  "))
                .append(swatch(ApiaryOverlay.color(MarkerKind.POWDER_SNOW))).append(label(" powder snow")));
        lines.add(Component.empty().append(swatch(ApiaryOverlay.color(MarkerKind.LOST))).append(label(" forgot hive  "))
                .append(swatch(ApiaryOverlay.color(MarkerKind.ROUTE_FAILED))).append(label(" no route home  "))
                .append(swatch(ApiaryOverlay.color(MarkerKind.LEFT_AREA))).append(label(" left area  "))
                .append(swatch(ApiaryOverlay.color(MarkerKind.DEATH))).append(label(" death")));
        lines.add(Component.empty().append(swatch(ApiaryOverlay.TRAIL_COLOR)).append(label(" modelled flights  "))
                .append(swatch(ApiaryOverlay.WANDER_RING_COLOR)).append(label(" 22 blocks: wandering turns home  "))
                .append(swatch(ApiaryOverlay.FORGET_RING_COLOR)).append(label(" 32 blocks: hive forgotten")));
        return lines;
    }

    private static MutableComponent swatch(int rgb) { return Component.literal("■").withColor(rgb); }
    private static MutableComponent label(String text) { return Component.literal(text).withColor(PanelStyle.MUTED); }

    private static int color(Tone tone) {
        return switch (tone) {
            case PLAIN -> PanelStyle.WHITE;
            case MUTED -> PanelStyle.MUTED;
            case HEADING -> PanelStyle.ACCENT;
            case GOOD -> PanelStyle.GOOD;
            case WARNING -> PanelStyle.WARNING;
            case LOSS -> ApiaryOverlay.LOST_COLOR;
            case MODEL -> 0xD9C6FF;
        };
    }

    private static String layerName(Layer layer) {
        return switch (layer) {
            case REACH -> "Reach";
            case HEAT -> "Heat";
            case FLOWERS -> "Flowers";
            case HAZARDS -> "Hazards";
            case RINGS -> "Rings";
            case LOSSES -> "Losses";
            case TRAILS -> "Trails";
        };
    }

    private static String layerHelp(Layer layer) {
        return switch (layer) {
            case REACH -> "Ground under the airspace bees can reach from the hive fronts; amber where chunks aren't ticking";
            case HEAT -> "Model: where simulated bees spent their time, from violet to gold";
            case FLOWERS -> "Flowers bees can reach; brighter where simulated bees fed";
            case HAZARDS -> "Wither roses, cactus, fire, lava and powder snow bees can reach";
            case RINGS -> "22 blocks from the picked hive, where wandering turns home, and 32, where a bee forgets its hive";
            case LOSSES -> "Model: where simulated bees forgot their hive, found no route home, left the area or died";
            case TRAILS -> "Model: a few simulated flights";
        };
    }
}
