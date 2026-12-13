package dev.observatory.client;

import dev.observatory.client.VillageClient.Layer;
import dev.observatory.client.VillageText.Line;
import dev.observatory.client.VillageText.Tone;
import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.DetailPane;
import dev.observatory.client.gui.IconButton;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.gui.Tooltips;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.VillageData.Purpose;
import dev.observatory.model.VillageData.Scope;
import dev.observatory.model.VillageData.Status;
import dev.observatory.model.VillageData.View;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.Items;

/**
 * Village: a rules check of where villagers would walk, from a picked bell or one selected
 * villager. The header and the details keep what is seen now, the walk area and the planned
 * routes apart; the layer toggles choose what the world shows.
 */
final class VillageSection extends AbstractSection {
    private static final Tooltip PICK_HELP = Tooltip.create(Component.literal(
            "Return to the world to click a village bell"));
    private static final Tooltip RESCAN_HELP = Tooltip.create(Component.literal(
            "Check again, for example after changing paths, doors or beds"));
    private static final Tooltip CLEAR_HELP = Tooltip.create(Component.literal("Hide the village check and its markers"));
    private static final Tooltip VILLAGE_HELP = Tooltip.create(Component.literal(
            "Check every loaded villager around the picked bell"));
    private static final Tooltip VILLAGER_HELP = Tooltip.create(Component.literal(
            "Check only the villager selected in Observatory"));
    private static final Tooltip WANDER_HELP = Tooltip.create(Component.literal(
            "Show where the selected villager's random strolls are likely to take it, in the Inspector"));
    private static final Component RUNNING = Component.translatable("observatory_debug.reason.village_running");
    private static final Component NO_TARGET = Component.translatable("observatory_debug.reason.no_village_target");
    private static final Component NO_BELL = Component.translatable("observatory_debug.reason.no_bell");
    private static final int SUMMARY_TOP = 12;
    private static final int MODES_TOP = 26;
    private static final int LAYERS_TOP = 50;
    private static final int DETAILS_TOP = 75;
    private final List<IconButton> layerButtons = new ArrayList<>();
    private final List<Tooltip> layerHelp = new ArrayList<>();
    private IconButton villageButton, villagerButton, pickButton;
    private Button rescanButton, clearButton, wanderButton;
    private DetailPane details;
    // Header text, rebuilt only when what it describes changes.
    private View shownView;
    private boolean shownPending, shownPicked, shownReady;
    private Scope shownScope;
    private String shownRestriction;
    private String title = "", summary = "";
    private int titleColor = PanelStyle.WHITE, summaryColor = PanelStyle.MUTED;

    VillageSection(PanelHost host, PanelLayout layout) { super(host, layout); }

    @Override public void init() {
        int half = (innerWidth() - GAP) / 2;
        villageButton = host.place(new IconButton("Whole village", Items.BELL, innerLeft(), contentTop() + MODES_TOP, half,
                VillageClient::checkVillage, false));
        villagerButton = host.place(new IconButton("Selected villager", Items.VILLAGER_SPAWN_EGG, innerLeft() + half + GAP,
                contentTop() + MODES_TOP, innerWidth() - half - GAP, VillageClient::checkSelected, false));

        Layer[] layers = Layer.values();
        int gap = 3;
        int each = (innerWidth() - (layers.length - 1) * gap) / layers.length;
        for (Layer layer : layers) {
            int x = innerLeft() + layer.ordinal() * (each + gap);
            int width = layer.ordinal() == layers.length - 1 ? innerRight() - x : each;
            var toggle = new IconButton(layerName(layer), Items.AIR, x, contentTop() + LAYERS_TOP, width,
                    () -> toggle(layer), VillageClient.shown(layer), false).asToggle();
            layerHelp.add(Tooltip.create(Component.literal(layerHelp(layer))));
            toggle.setTooltip(layerHelp.get(layer.ordinal()));
            layerButtons.add(host.place(toggle));
        }

        int detailTop = contentTop() + DETAILS_TOP;
        details = host.place(new DetailPane(font, innerLeft(), detailTop, innerWidth() - 8, Component.literal("Village check")));
        details.setHeight(Math.max(17, footer() - 4 - detailTop));

        int actionWidth = (innerWidth() - 72 - 4 * GAP) / 4;
        int step = actionWidth + GAP;
        pickButton = host.place(new IconButton("Pick bell", Items.BELL, innerLeft(), footer(), actionWidth,
                ClientPanel::pickInWorld, false));
        rescanButton = host.place(button("Rescan", innerLeft() + step, footer(), actionWidth, VillageClient::refresh));
        clearButton = host.place(button("Clear", innerLeft() + 2 * step, footer(), actionWidth, VillageClient::clear));
        wanderButton = host.place(button("Wander", innerLeft() + 3 * step, footer(), actionWidth, ClientPanel::wanderSelected));
        shownReady = false;
    }

    @Override public void tick(Snapshot snapshot, boolean changed) {
        View view = VillageClient.view();
        boolean pending = VillageClient.pending();
        boolean picked = VillageClient.hasTarget();
        Scope scope = VillageClient.scope();
        String restriction = ClientState.clientOnly() ? ClientState.serverToolsRestriction() : null;
        if (!shownReady || view != shownView || pending != shownPending || picked != shownPicked || scope != shownScope
                || !Objects.equals(restriction, shownRestriction)) {
            // Snapshots carry a new but often equal view; only a real change rewrites the text.
            boolean same = shownReady && Objects.equals(view, shownView) && pending == shownPending
                    && picked == shownPicked && scope == shownScope && Objects.equals(restriction, shownRestriction);
            shownView = view;
            shownPending = pending;
            shownPicked = picked;
            shownScope = scope;
            shownRestriction = restriction;
            if (!same) update(view, pending, picked, scope, restriction);
            shownReady = true;
        }
        updateActions(view, pending);
    }

    @Override public GuiEventListener initialFocus() { return VillageClient.hasTarget() ? rescanButton : pickButton; }

    private void update(View view, boolean pending, boolean picked, Scope scope, String restriction) {
        String text = restriction != null && view == null ? restriction : VillageText.title(view, pending, picked, scope);
        title = fit(text, innerWidth());
        titleColor = view == null ? PanelStyle.WHITE : switch (view.status()) {
            case READY -> PanelStyle.ACCENT;
            case SCANNING, ROUTING -> PanelStyle.WHITE;
            case UNKNOWN, UNSUPPORTED -> PanelStyle.WARNING;
        };
        Line line = VillageText.summary(view);
        summary = line == null ? "" : fit(line.text(), innerWidth());
        summaryColor = line == null ? PanelStyle.MUTED : color(line.tone());

        var content = new ArrayList<Component>();
        if (view == null) {
            if (restriction == null) {
                content.add(Component.literal("Turn on Inspect, then left-click a village bell to check every villager "
                        + "around it, or select a villager and choose Selected villager. The check maps the ground "
                        + "villagers can walk on and plans the routes their own path search would take to their beds, "
                        + "workstations and bell, now and through the day.").withColor(PanelStyle.MUTED));
            }
        } else {
            for (Line detail : VillageText.details(view)) {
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
        boolean busy = pending || VillageClient.running();
        boolean picked = VillageClient.hasTarget();
        UUID selectedVillager = VillageClient.selectedVillager();
        Availability.apply(pickButton, restriction, PICK_HELP);
        Availability.apply(rescanButton, restriction != null ? restriction : !picked ? NO_TARGET : busy ? RUNNING : null,
                RESCAN_HELP);
        Availability.apply(clearButton, picked ? null : NO_TARGET, CLEAR_HELP);
        Availability.apply(villageButton, restriction != null ? restriction : VillageClient.bell() == null ? NO_BELL
                : busy ? RUNNING : null, VILLAGE_HELP);
        Availability.apply(villagerButton, restriction != null ? restriction : selectedVillager == null ? Reasons.NO_VILLAGER
                : busy ? RUNNING : null, VILLAGER_HELP);
        Availability.apply(wanderButton, restriction != null ? restriction : selectedVillager == null ? Reasons.NO_VILLAGER
                : ClientState.isFresh() ? null : Reasons.NOT_FRESH, WANDER_HELP);
        boolean village = picked && VillageClient.scope() == Scope.VILLAGE;
        boolean villager = picked && VillageClient.scope() == Scope.VILLAGER;
        // The scope in use is marked; it stays clickable only when clicking would check something new.
        if (village) villageButton.active = false;
        if (villager && Objects.equals(selectedVillager, VillageClient.villager())) villagerButton.active = false;
        villageButton.setMarked(village);
        villagerButton.setMarked(villager);
        for (Layer layer : Layer.values()) layerButtons.get(layer.ordinal()).setMarked(VillageClient.shown(layer));
        details.visible = view != null || !picked;
    }

    private void toggle(Layer layer) {
        VillageClient.setShown(layer, !VillageClient.shown(layer));
        IconButton button = layerButtons.get(layer.ordinal());
        button.setMarked(VillageClient.shown(layer));
        Tooltips.set(button, layerHelp.get(layer.ordinal()));
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, title, innerLeft(), contentTop(), titleColor);
        if (!summary.isEmpty()) graphics.drawString(font, summary, innerLeft(), contentTop() + SUMMARY_TOP, summaryColor);
    }

    private static List<Component> legend() {
        var lines = new ArrayList<Component>();
        lines.add(Component.literal("Legend").withColor(PanelStyle.WHITE));
        lines.add(Component.empty().append(swatch(VillageOverlay.AREA_COLOR)).append(label(" walk area  "))
                .append(swatch(VillageOverlay.color(Purpose.HOME))).append(label(" to bed  "))
                .append(swatch(VillageOverlay.color(Purpose.WORK))).append(label(" to work  "))
                .append(swatch(VillageOverlay.color(Purpose.MEET))).append(label(" to the bell")));
        lines.add(label("Routes at foot height start where each villager stands now; fainter, higher routes link "
                + "its places through the day. Other villagers' routes dim while one is selected."));
        lines.add(Component.empty().append(swatch(VillageOverlay.SHORT_COLOR)).append(label(" route stops short, or a place "
                + "nothing reaches  ")).append(swatch(VillageOverlay.EXIT_COLOR)).append(label(" ground leaves the box  "))
                .append(swatch(VillageOverlay.UNKNOWN_COLOR)).append(label(" not loaded")));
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
            case SHORT -> VillageOverlay.SHORT_COLOR;
        };
    }

    private static String layerName(Layer layer) {
        return switch (layer) {
            case AREA -> "Area";
            case PLACES -> "Places";
            case NOW -> "Now";
            case DAY -> "Day";
            case MARKS -> "Marks";
        };
    }

    private static String layerHelp(Layer layer) {
        return switch (layer) {
            case AREA -> "Standing spots the villagers' walking rules connect, within the checked box; not a wander limit";
            case PLACES -> "Beds, workstations and bells; outlined red where no walkable spot is close enough to use them";
            case NOW -> "Routes from where each villager stands now to its bed, workstation and bell";
            case DAY -> "Routes between each villager's places in its schedule's order through a day";
            case MARKS -> "Red pins where routes stop short; violet where walkable ground leaves the checked box";
        };
    }
}
