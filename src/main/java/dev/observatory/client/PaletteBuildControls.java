package dev.observatory.client;

import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.buildmode.BuildInput;
import dev.observatory.client.palette.buildmode.BuildMode;
import dev.observatory.client.palette.buildmode.BuildMode.Anchor;
import dev.observatory.client.palette.buildmode.BuildMode.SpanKind;
import dev.observatory.client.palette.buildmode.InstantReplace;
import dev.observatory.client.palette.buildmode.PanelPlans;
import dev.observatory.api.ObservatoryPalette.Phase;
import dev.observatory.palette.GradientSpan;
import dev.observatory.palette.GradientSpan.Direction;
import java.util.Arrays;
import java.util.Locale;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * The Palette tab's build-mode controls: a row in Variation and Gradient with Build and Replace,
 * and in Gradient where the gradient lies in the world. Build mode itself lives in
 * {@link BuildMode}; these widgets only start, stop and configure it.
 */
final class PaletteBuildControls {
    private static final int GAP = PanelStyle.GAP, HEIGHT = PanelStyle.BUTTON_HEIGHT;
    private final PanelHost host;
    private final Font font;
    private Button buildButton, replaceButton, startButton, endButton;
    private ThicknessSlider thicknessSlider;
    private int noteX, noteY = -1, noteWidth;

    PaletteBuildControls(PanelHost host) {
        this.host = host;
        this.font = host.font();
    }

    /**
     * The build row: Build and Replace at its right end, and to their left where a gradient lies
     * ({@code span}) or a short note about what Build does.
     */
    void addRow(int left, int right, int y, boolean span) {
        int replaceWidth = widest("observatory_debug.palette.replace.on", "observatory_debug.palette.replace.off");
        int buildWidth = widest("observatory_debug.palette.build.on", "observatory_debug.palette.build.off");
        int replaceX = right - replaceWidth, buildX = replaceX - GAP - buildWidth;
        buildButton = host.place(Button.builder(Component.translatable("observatory_debug.palette.build.on"), b -> press())
                .bounds(buildX, y, buildWidth, HEIGHT).build());
        replaceButton = host.place(Button.builder(Component.translatable("observatory_debug.palette.replace.off"),
                b -> InstantReplace.setEnabled(!InstantReplace.enabled())).bounds(replaceX, y, replaceWidth, HEIGHT).build());
        noteY = -1;
        if (span) {
            addSpan(left, buildX - GAP, y);
        } else {
            noteX = left;
            noteY = y + (HEIGHT - 8) / 2;
            noteWidth = buildX - GAP - left;
        }
    }

    /** The note left of the buttons in Variation's build row. */
    void render(GuiGraphics graphics) {
        if (noteY < 0) return;
        String note = BuildMode.active() && BuildMode.plan() != null ? "Building " + BuildMode.plan().name()
                : "Build places this mix from your inventory";
        graphics.drawString(font, font.plainSubstrByWidth(note, noteWidth), noteX, noteY, PanelStyle.MUTED);
    }

    private int widest(String... keys) {
        return Arrays.stream(keys).mapToInt(key -> font.width(Component.translatable(key))).max().orElse(30) + 12;
    }

    private void press() {
        if (BuildMode.active()) {
            BuildMode.stop();
            return;
        }
        var plan = PanelPlans.current();
        if (plan == null) return;
        BuildMode.arm(plan);
        // A gradient without its blocks marked stays in the panel, where the marking buttons are.
        if (BuildMode.missing() == null) host.closePanel();
    }

    /** How a gradient's steps lie in the world: between two marked blocks, or from a start with a thickness. */
    private void addSpan(int left, int right, int y) {
        Component ends = Component.translatable("observatory_debug.palette.build.span.ends");
        Component thick = Component.translatable("observatory_debug.palette.build.span.thickness");
        int kindWidth = Math.max(font.width(ends), font.width(thick)) + 12;
        int x = left;
        host.place(CycleButton.<SpanKind>builder(kind -> kind == SpanKind.ENDS ? ends : thick).withValues(SpanKind.values())
                .displayOnlyValue().withInitialValue(BuildMode.spanKind())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.build.span.tooltip")))
                .create(x, y, kindWidth, HEIGHT, Component.translatable("observatory_debug.palette.build.span"),
                        (button, value) -> BuildMode.setSpanKind(value)));
        x += kindWidth + GAP;
        Component start = Component.translatable("observatory_debug.palette.build.start");
        int startWidth = font.width(start) + 12;
        startButton = host.place(Button.builder(start, b -> BuildInput.markInWorld(Anchor.START)).bounds(x, y, startWidth, HEIGHT).build());
        x += startWidth + GAP;
        if (BuildMode.spanKind() == SpanKind.ENDS) {
            Component end = Component.translatable("observatory_debug.palette.build.end");
            int endWidth = font.width(end) + 12;
            endButton = host.place(Button.builder(end, b -> BuildInput.markInWorld(Anchor.END)).bounds(x, y, endWidth, HEIGHT).build());
            return;
        }
        int directionWidth = Arrays.stream(Direction.values()).mapToInt(direction -> font.width(directionLabel(direction))).max().orElse(30) + 12;
        host.place(CycleButton.<Direction>builder(PaletteBuildControls::directionLabel).withValues(Direction.values())
                .displayOnlyValue().withInitialValue(BuildMode.direction())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.build.direction.tooltip")))
                .create(x, y, directionWidth, HEIGHT, Component.translatable("observatory_debug.palette.build.direction"),
                        (button, value) -> BuildMode.setDirection(value)));
        x += directionWidth + GAP;
        // The slider takes what is left, within reason; its label shortens to fit.
        thicknessSlider = host.place(new ThicknessSlider(x, y, Math.max(40, Math.min(140, right - x))));
    }

    static Component directionLabel(Direction direction) {
        return Component.translatable("observatory_debug.palette.build.direction." + direction.name().toLowerCase(Locale.ROOT));
    }

    /** The state that decides which widgets exist; a change rebuilds the tab. */
    static Object layoutKey() { return BuildMode.spanKind(); }

    void update(boolean ready) {
        if (buildButton != null) {
            boolean building = BuildMode.active();
            buildButton.setMessage(Component.translatable(building ? "observatory_debug.palette.build.off" : "observatory_debug.palette.build.on"));
            Component reason = building ? null : !ready ? Component.translatable("observatory_debug.palette.reason.not_ready")
                    : PanelPlans.current() == null ? Component.translatable("observatory_debug.palette.reason.no_row") : null;
            Availability.apply(buildButton, reason, Tooltip.create(Component.translatable(building
                    ? "observatory_debug.palette.build.off.tooltip" : "observatory_debug.palette.build.on.tooltip")));
        }
        if (replaceButton != null) {
            replaceButton.setMessage(Component.translatable(InstantReplace.enabled()
                    ? "observatory_debug.palette.replace.on" : "observatory_debug.palette.replace.off"));
            replaceButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.replace.tooltip")));
        }
        if (startButton != null) startButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.build.start.tooltip")));
        if (endButton != null) endButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.build.end.tooltip")));
        if (thicknessSlider != null) thicknessSlider.sync();
    }

    /** One line for the header about build mode, or null when it has nothing to say for this mode. */
    static String headerNote() {
        if (!BuildMode.active() || BuildMode.plan() == null) return null;
        String missing = BuildMode.missing();
        return missing != null ? "Building · needs " + missing : "Building " + BuildMode.plan().name();
    }

    /** Where the gradient lies, for the details line, or a hint. */
    static String spanDetails() {
        String text = BuildInput.spanText();
        if (text != null) return "Build: " + text;
        return BuildMode.spanKind() == SpanKind.ENDS ? "Build: mark its start and end" : "Build: mark its start";
    }

    static boolean ready() { return BlockColorCatalog.status().phase() == Phase.READY; }

    private static final class ThicknessSlider extends AbstractSliderButton {
        ThicknessSlider(int x, int y, int width) {
            super(x, y, width, HEIGHT, Component.empty(), 0);
            sync();
            setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.build.thickness.tooltip")));
        }

        void sync() {
            value = (BuildMode.thickness() - 1) / (double) (GradientSpan.MAX_THICKNESS - 1);
            updateMessage();
        }

        @Override protected void updateMessage() {
            setMessage(Component.translatable("observatory_debug.palette.build.thickness", BuildMode.thickness()));
        }

        @Override protected void applyValue() {
            BuildMode.setThickness(1 + (int) Math.round(value * (GradientSpan.MAX_THICKNESS - 1)));
            updateMessage();
        }
    }
}
