package dev.observatory.client;

import dev.observatory.model.InspectionData.Destination;
import dev.observatory.model.InspectionData.ScheduleEntry;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.VillagerView;
import dev.observatory.network.ObservatoryNetwork;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** A non-pausing inspector. Preview controls never write world time or entity state. */
public final class ObservatoryScreen extends Screen {
    private static final int TEXT = 0xE5EEF4;
    private static final int MUTED = 0x99ADBA;
    private static final int ACCENT = 0x8DE2D4;
    private static final int WARNING = 0xFFD187;
    private static final int LEFT = 12;
    private static final int CONTROL_WIDTH = 124;
    private static final int BODY_X = 148;
    private static final int BODY_TOP = 68;
    private boolean details;
    private int scroll;
    private int previewTick = 6000;
    private Button pinButton;
    private Button scanButton;
    private PreviewSlider slider;

    public ObservatoryScreen() {
        super(Component.literal("Observatory"));
        details = ClientState.selected() != null;
    }

    @Override
    protected void init() {
        addRenderableWidget(Button.builder(Component.literal("Close"), button -> onClose())
                .bounds(width - 60, 8, 48, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Nearby"), button -> { details = false; scroll = 0; updateWidgets(); })
                .bounds(BODY_X, 34, 62, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Inspector"), button -> { details = true; scroll = 0; updateWidgets(); })
                .bounds(BODY_X + 66, 34, 76, 18).build());

        addToggle("Overlays", 36, () -> ClientState.enabled, ClientState::setEnabled);
        addToggle("Inspect click", 54, () -> ClientState.inspect, ClientState::setInspect);
        addToggle("All nearby", 72, () -> ClientState.showAll, value -> ClientState.showAll = value);
        addRenderableWidget(Button.builder(Component.literal("Radius: " + ClientState.radius), button -> {
            ClientState.radius = switch (ClientState.radius) { case 16 -> 32; case 32 -> 48; case 48 -> 64; default -> 16; };
            button.setMessage(Component.literal("Radius: " + ClientState.radius));
            ClientState.request(false);
        }).bounds(LEFT, 90, CONTROL_WIDTH, 18).build());
        addToggle("Live paths", 108, () -> ClientState.paths, value -> ClientState.paths = value);
        addToggle("Bed / work / bell", 126, () -> ClientState.destinations, value -> ClientState.destinations = value);
        addToggle("POI markers", 144, () -> ClientState.pois, value -> ClientState.pois = value);
        addToggle("Terrain estimate", 162, () -> ClientState.terrain, value -> ClientState.terrain = value);
        addToggle("Scan curtains", 180, () -> ClientState.curtains, value -> ClientState.curtains = value);

        int bottom = Math.max(198, height - 42);
        scanButton = addRenderableWidget(Button.builder(Component.literal("Scan selected"), button -> {
            if (!ClientState.enabled) ClientState.setEnabled(true);
            ClientState.request(true);
        }).bounds(LEFT, bottom, CONTROL_WIDTH, 18).build());
        pinButton = addRenderableWidget(Button.builder(Component.literal("Pin selected"), button -> {
            ClientState.togglePin();
            updateWidgets();
        }).bounds(BODY_X, height - 42, Math.max(80, Math.min(136, width - BODY_X - 12)), 18).build());
        slider = addRenderableWidget(new PreviewSlider(BODY_X, height - 65,
                Math.max(80, width - BODY_X - 12), 18));
        updateWidgets();
    }

    private void addToggle(String label, int y, BooleanSupplier getter, Consumer<Boolean> setter) {
        addRenderableWidget(Button.builder(toggleLabel(label, getter.getAsBoolean()), button -> {
            setter.accept(!getter.getAsBoolean());
            button.setMessage(toggleLabel(label, getter.getAsBoolean()));
            updateWidgets();
        }).bounds(LEFT, y, CONTROL_WIDTH, 18).build());
    }

    private static Component toggleLabel(String label, boolean value) {
        return Component.literal((value ? "✓ " : "○ ") + label);
    }

    @Override
    public void tick() { updateWidgets(); }

    private void updateWidgets() {
        if (pinButton == null) return;
        boolean selected = ClientState.selected() != null;
        pinButton.visible = details;
        pinButton.active = selected;
        pinButton.setMessage(Component.literal(selected && ClientState.pinned().contains(ClientState.selected())
                ? "Unpin selected" : "Pin selected"));
        slider.visible = details;
        slider.active = ClientState.selectedView() != null;
        scanButton.active = selected && ObservatoryNetwork.canQuery();
        scanButton.setMessage(Component.literal(ClientState.scanPending() ? "Scan queued" : "Scan selected"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(6, 5, width - 6, 29, 0xEC101D28);
        graphics.fill(6, 32, 142, height - 22, 0xDA101D28);
        graphics.fill(144, 32, width - 6, height - 22, 0xD9101923);
        graphics.drawString(font, "OBSERVATORY", 13, 12, ACCENT, false);
        String connection = !ClientState.enabled ? "OFF" : !ObservatoryNetwork.canQuery() ? "SERVER UNAVAILABLE"
                : ClientState.statusLabel();
        int statusX = width - 70 - font.width(connection);
        if (statusX > 135) graphics.drawString(font, connection, statusX, 13,
                ClientState.isFresh() ? ACCENT : WARNING, false);

        int contentBottom = details ? height - 72 : height - 30;
        graphics.enableScissor(BODY_X, BODY_TOP - 12, width - 12, Math.max(BODY_TOP, contentBottom));
        if (details) renderDetails(graphics, contentBottom);
        else renderNearby(graphics, mouseX, mouseY, contentBottom);
        graphics.disableScissor();

        String footer = ClientState.inspect
                ? "Inspect click enabled · close panel and left-click a villager · I exits"
                : "O opens panel · I toggles inspect click · overlays continue after closing";
        graphics.drawString(font, font.plainSubstrByWidth(footer, width - 22), 11, height - 14, MUTED, false);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void renderNearby(GuiGraphics graphics, int mouseX, int mouseY, int contentBottom) {
        Snapshot snapshot = ClientState.snapshot();
        graphics.drawString(font, snapshot.villagers().size() + " observed villagers · " + age(), BODY_X, 56, MUTED, false);
        int rowHeight = 29;
        int visible = Math.max(1, (contentBottom - BODY_TOP) / rowHeight);
        int max = Math.max(0, snapshot.villagers().size() - visible);
        scroll = Math.clamp(scroll, 0, max);
        if (snapshot.villagers().isEmpty()) {
            drawWrapped(graphics, snapshot.message(), BODY_X, BODY_TOP + 6, width - BODY_X - 18, WARNING);
            return;
        }
        for (int i = scroll; i < Math.min(snapshot.villagers().size(), scroll + visible + 1); i++) {
            VillagerView view = snapshot.villagers().get(i);
            int y = BODY_TOP + (i - scroll) * rowHeight;
            boolean hover = mouseX >= BODY_X && mouseX < width - 12 && mouseY >= y && mouseY < y + rowHeight - 2;
            boolean selected = view.id().equals(ClientState.selected());
            graphics.fill(BODY_X, y, width - 12, y + rowHeight - 2, selected ? 0xA52C665D : hover ? 0xAA2A3E4E : 0x88304450);
            String name = (ClientState.pinned().contains(view.id()) ? "★ " : "") + view.name();
            graphics.drawString(font, fit(name, width - BODY_X - 24), BODY_X + 5, y + 4, TEXT, false);
            graphics.drawString(font, fit(shortId(view.profession()) + " · " + shortId(view.activity()), width - BODY_X - 24),
                    BODY_X + 5, y + 15, MUTED, false);
        }
    }

    private void renderDetails(GuiGraphics graphics, int contentBottom) {
        VillagerView view = ClientState.selectedView();
        List<Line> lines = new ArrayList<>();
        if (view == null) {
            lines.add(new Line(ClientState.selected() == null ? "Select a villager from Nearby." : "Selected villager unavailable.", WARNING));
            lines.add(new Line("It may be unloaded or outside the inspection radius.", MUTED));
            lines.add(new Line(ClientState.snapshot().message(), MUTED));
        } else {
            lines.add(new Line(view.name(), ACCENT));
            lines.add(new Line(shortId(view.profession()) + " · " + view.id().toString().substring(0, 8), MUTED));
            lines.add(new Line("Live activity: " + shortId(view.activity()), TEXT));
            lines.add(new Line("Position: " + Math.round(view.position().x()) + ", " + Math.round(view.position().y()) + ", " + Math.round(view.position().z()), TEXT));
            lines.add(new Line("Age: " + (view.age() < 0 ? "baby" : "adult"), TEXT));
            if (view.age() != 0) lines.add(new Line((view.age() < 0 ? "Matures in " : "Breeding cooldown ") + Math.abs(view.age()) / 20 + " s", MUTED));
            lines.add(new Line("Inventory food units: " + view.inventoryFoodUnits(), TEXT));
            lines.add(new Line("Sleeping: " + yesNo(view.sleeping()), TEXT));
            lines.add(new Line("Breeding readiness: " + yesNo(view.canBreed()), TEXT));
            lines.add(new Line("A reachable free bed and partner are checked separately.", MUTED));
            lines.add(new Line("Current path: " + view.path().size() + " nodes · index " + view.pathIndex(), TEXT));
            lines.add(new Line("", MUTED));
            lines.add(new Line("REMEMBERED DESTINATIONS", ACCENT));
            if (view.destinations().isEmpty()) lines.add(new Line("No remembered destination in this snapshot.", MUTED));
            for (Destination destination : view.destinations()) {
                lines.add(new Line(shortId(destination.kind()) + ": " + destination.x() + ", " + destination.y() + ", " + destination.z(), destinationColor(destination.kind())));
                if (!destination.dimension().equals(ClientState.snapshot().dimension())) lines.add(new Line(destination.dimension(), WARNING));
            }
            lines.add(new Line("", MUTED));
            String preview = scheduledActivity(view.schedule());
            lines.add(new Line("SCHEDULE PREVIEW · " + clock(previewTick), ACCENT));
            lines.add(new Line("Scheduled: " + shortId(preview), TEXT));
            String destination = preview.contains("rest") ? "home" : preview.contains("work") ? "work" : preview.contains("meet") ? "meeting" : "";
            if (!destination.isEmpty()) {
                view.destinations().stream().filter(point -> point.kind().equals(destination)).findFirst().ifPresentOrElse(
                        point -> lines.add(new Line("Current assignment: " + point.x() + ", " + point.y() + ", " + point.z(), destinationColor(point.kind()))),
                        () -> lines.add(new Line("Relevant assignment unavailable.", WARNING)));
            }
            lines.add(new Line("Schedule only; events and AI can interrupt it.", MUTED));
            lines.add(new Line("World time is unchanged.", MUTED));
            if (ClientState.snapshot().scan() != null && ClientState.snapshot().scan().villager().equals(view.id())) {
                lines.add(new Line("", MUTED));
                lines.add(new Line("TERRAIN ESTIMATE", ACCENT));
                lines.add(new Line(ClientState.snapshot().scan().tiles().size() + " inspected tiles · radius " + ClientState.snapshot().scan().radius(), TEXT));
                lines.add(new Line(ClientState.snapshot().scan().note(), MUTED));
                lines.add(new Line("Green: connected estimate; red: blocked; amber: unknown.", MUTED));
                lines.add(new Line("Blue curtains: scan bounds, not a wander limit.", MUTED));
                if (ClientState.snapshot().scan().truncated()) lines.add(new Line("Scan limit reached; remaining terrain unknown.", WARNING));
            }
            lines.add(new Line("", MUTED));
            lines.add(new Line("NOTES", ACCENT));
            for (String note : view.notes()) lines.add(new Line(note, MUTED));
            lines.add(new Line("Snapshot " + age() + "; loaded terrain only.", MUTED));
        }
        int wrapWidth = Math.max(30, width - BODY_X - 18);
        List<Line> wrapped = new ArrayList<>();
        for (Line line : lines) {
            if (line.text().isEmpty()) wrapped.add(line);
            else for (var part : font.split(Component.literal(line.text()), wrapWidth)) {
                // split returns formatted sequences; keep those in the renderer below.
                wrapped.add(new Line(null, line.color(), part));
            }
        }
        int visible = Math.max(1, (contentBottom - BODY_TOP) / 12);
        scroll = Math.clamp(scroll, 0, Math.max(0, wrapped.size() - visible));
        int y = BODY_TOP;
        for (int i = scroll; i < Math.min(wrapped.size(), scroll + visible + 1); i++) {
            Line line = wrapped.get(i);
            if (line.formatted() != null) graphics.drawString(font, line.formatted(), BODY_X + 2, y, line.color(), false);
            else graphics.drawString(font, line.text(), BODY_X + 2, y, line.color(), false);
            y += 12;
        }
        graphics.drawString(font, "Live " + age() + " · scroll for details", BODY_X, 56, ClientState.isFresh() ? MUTED : WARNING, false);
    }

    private String scheduledActivity(List<ScheduleEntry> entries) {
        String result = "unknown";
        int bestTick = -1;
        for (ScheduleEntry entry : entries) {
            if (entry.tick() <= previewTick && entry.tick() > bestTick) { result = entry.activity(); bestTick = entry.tick(); }
        }
        if (bestTick < 0 && !entries.isEmpty()) result = entries.getLast().activity();
        return result;
    }

    private void drawWrapped(GuiGraphics graphics, String text, int x, int y, int maxWidth, int color) {
        for (var line : font.split(Component.literal(text), Math.max(20, maxWidth))) {
            graphics.drawString(font, line, x, y, color, false);
            y += 12;
        }
    }

    private String fit(String value, int maxWidth) { return font.plainSubstrByWidth(value, Math.max(20, maxWidth)); }
    private static String shortId(String value) { return value.replace("minecraft:", "").replace('_', ' '); }
    private static String yesNo(boolean value) { return value ? "yes" : "no"; }
    private static String clock(int tick) {
        int minutes = Math.floorMod(tick + 6000, 24000) * 60 / 1000;
        return String.format(java.util.Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60);
    }
    private static int destinationColor(String kind) {
        return kind.contains("home") ? 0x99BFFF : kind.contains("job") || kind.contains("work") ? 0xFFD187 : 0xE4A4F5;
    }
    private static String age() {
        long age = ClientState.ageMillis();
        return age < 0 ? "waiting" : age < 1000 ? "<1 s ago" : age / 1000 + " s ago";
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (!details && button == 0 && x >= BODY_X && x < width - 12 && y >= BODY_TOP && y < height - 30) {
            int index = scroll + ((int) y - BODY_TOP) / 29;
            if (index >= 0 && index < ClientState.snapshot().villagers().size()) {
                ClientState.select(ClientState.snapshot().villagers().get(index).id());
                details = true;
                scroll = 0;
                updateWidgets();
                return true;
            }
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (x >= BODY_X) { scroll = Math.max(0, scroll - (int) Math.signum(vertical) * (details ? 3 : 1)); return true; }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    @Override
    public boolean isPauseScreen() { return false; }

    /** Keep the world visible; Screen's default background would blur and cover our panels. */
    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {}

    private record Line(String text, int color, net.minecraft.util.FormattedCharSequence formatted) {
        Line(String text, int color) { this(text, color, null); }
    }

    private final class PreviewSlider extends AbstractSliderButton {
        PreviewSlider(int x, int y, int width, int height) {
            super(x, y, width, height, Component.empty(), previewTick / 23999.0);
            updateMessage();
        }
        @Override protected void updateMessage() { setMessage(Component.literal("Schedule preview " + clock(previewTick))); }
        @Override protected void applyValue() { previewTick = (int) Math.round(value * 23999); }
    }
}
