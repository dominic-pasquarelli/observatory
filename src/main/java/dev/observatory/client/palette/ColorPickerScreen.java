package dev.observatory.client.palette;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.ColorMath;
import dev.observatory.palette.Hsv;
import dev.observatory.palette.SwatchIndex.Match;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * A color picker over the world: a saturation and brightness square beside a hue bar, a slider for
 * each of red, green, blue, hue, saturation and value, a hex box, and the blocks closest to the
 * color as it changes. The color is applied while it is picked, so the Palette tab behind it is up
 * to date when the picker closes. Client-only; reads only the block color catalog.
 */
public final class ColorPickerScreen extends Screen {
    /** What the picker changes. */
    public interface Target {
        /** Uses a color, while it is picked and once more when the picker closes. */
        void color(int rgb);

        /** Uses one of the closest blocks instead of the color. */
        void block(String block);

        /** Puts back what was there before the picker opened. */
        void restore();

        /** Called last, however the picker closed. */
        void closed();
    }

    private static final int WIDTH = 320, HEIGHT = 240, PAD = 8, SQUARE = 128, HUE_WIDTH = 12, ROW = 22, TRACK = 10;
    private static final int CLOSEST = 10, TILE = 20;
    /** A color is applied at most this often while dragging, in ticks, and always on release. */
    private static final int APPLY_TICKS = 3;
    private static final String[] SLIDERS = {"R", "G", "B", "H", "S", "V"};

    private final Target target;
    private final Face face;
    private final int original;
    private Hsv color;
    private int applied;
    private boolean dirty;
    private int sinceApply;
    private int shownRgb = -1;
    private List<Match> closest = List.of();
    private EditBox hexField;
    private boolean syncingField;
    /** What is being dragged: -2 the square, -1 the hue bar, 0 to 5 a slider, or {@link Integer#MIN_VALUE} for nothing. */
    private int dragging = Integer.MIN_VALUE;
    private boolean finished;
    private int left, top;

    public ColorPickerScreen(Component title, int rgb, Face face, Target target) {
        super(title);
        this.target = Objects.requireNonNull(target, "target");
        this.face = Objects.requireNonNull(face, "face");
        this.original = rgb & 0xFFFFFF;
        this.color = Hsv.of(original);
        this.applied = original;
    }

    @Override protected void init() {
        left = (width - WIDTH) / 2;
        top = (height - HEIGHT) / 2;
        int rowY = top + 26 + SQUARE + 6;
        hexField = addRenderableWidget(new EditBox(font, left + PAD, rowY, 70, 18, Component.translatable("observatory_debug.palette.picker.hex")));
        hexField.setMaxLength(9);
        hexField.setValue(ColorMath.hex(color.rgb()));
        hexField.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.picker.hex.tooltip")));
        hexField.setResponder(text -> {
            if (syncingField) return;
            ColorMath.parseHex(text).ifPresent(rgb -> {
                if (rgb != color.rgb()) change(Hsv.of(rgb), false);
            });
        });
        int buttonY = top + HEIGHT - PAD - 20;
        addRenderableWidget(Button.builder(Component.translatable("observatory_debug.palette.picker.cancel"), b -> cancel())
                .bounds(left + WIDTH - PAD - 70, buttonY, 70, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("observatory_debug.palette.picker.done"), b -> done())
                .bounds(left + WIDTH - PAD - 70 - 4 - 70, buttonY, 70, 20).build());
        refreshClosest();
    }

    /** The color now shown, for scripted checks. */
    public int rgb() { return color.rgb(); }

    /** Sets the color as if picked by hand. */
    public void pick(int rgb) { change(Hsv.of(rgb & 0xFFFFFF), true); }

    /** The closest blocks shown now. */
    public List<Match> closest() { return closest; }

    private void change(Hsv next, boolean updateField) {
        color = next;
        dirty = true;
        if (updateField && hexField != null) {
            syncingField = true;
            hexField.setValue(ColorMath.hex(color.rgb()));
            syncingField = false;
        }
    }

    @Override public void tick() {
        sinceApply++;
        if (dirty && (dragging == Integer.MIN_VALUE || sinceApply >= APPLY_TICKS)) apply();
        if (shownRgb != color.rgb() || BlockColorCatalog.index() == null) refreshClosest();
    }

    private void apply() {
        dirty = false;
        sinceApply = 0;
        if (color.rgb() == applied) return;
        applied = color.rgb();
        target.color(applied);
    }

    private void refreshClosest() {
        shownRgb = color.rgb();
        var index = BlockColorCatalog.index();
        closest = index == null ? List.of() : index.nearest(shownRgb, PalettePanel.filter(), CLOSEST, Set.of());
    }

    private void done() {
        apply();
        finish();
    }

    private void cancel() {
        if (applied != original) target.restore();
        finish();
    }

    private void finish() {
        if (finished) return;
        finished = true;
        target.closed();
    }

    @Override public void onClose() { cancel(); }

    @Override public void removed() {
        // Closed some other way, such as by the game: keep what was picked.
        if (!finished) {
            apply();
            finished = true;
        }
        super.removed();
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)) {
            done();
            return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    // Regions

    private int squareX() { return left + PAD; }
    private int squareY() { return top + 26; }
    private int hueX() { return squareX() + SQUARE + 6; }
    private int slidersX() { return hueX() + HUE_WIDTH + 10; }
    private int trackX() { return slidersX() + 12; }
    private int trackWidth() { return left + WIDTH - PAD - 30 - trackX(); }
    private int sliderY(int row) { return squareY() + row * ROW + 3; }
    private int closestY() { return top + 26 + SQUARE + 6 + 24 + 12; }

    private int regionAt(double x, double y) {
        if (x >= squareX() && x < squareX() + SQUARE && y >= squareY() && y < squareY() + SQUARE) return -2;
        if (x >= hueX() && x < hueX() + HUE_WIDTH && y >= squareY() && y < squareY() + SQUARE) return -1;
        for (int row = 0; row < SLIDERS.length; row++) {
            if (x >= trackX() - 2 && x < trackX() + trackWidth() + 2 && y >= sliderY(row) - 2 && y < sliderY(row) + TRACK + 2) return row;
        }
        return Integer.MIN_VALUE;
    }

    private void dragTo(int region, double x, double y) {
        double across = Math.max(0, Math.min(1, (x - squareX()) / (SQUARE - 1)));
        double down = Math.max(0, Math.min(1, (y - squareY()) / (SQUARE - 1)));
        double along = Math.max(0, Math.min(1, (x - trackX()) / (double) (trackWidth() - 1)));
        Hsv next = switch (region) {
            case -2 -> color.withSaturation(across).withValue(1 - down);
            case -1 -> color.withHue(Math.min(359.999, down * 360));
            case 0 -> color.withChannel(16, (int) Math.round(along * 255));
            case 1 -> color.withChannel(8, (int) Math.round(along * 255));
            case 2 -> color.withChannel(0, (int) Math.round(along * 255));
            case 3 -> color.withHue(Math.min(359.999, along * 360));
            case 4 -> color.withSaturation(along);
            case 5 -> color.withValue(along);
            default -> color;
        };
        change(next, true);
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (super.mouseClicked(x, y, button)) return true;
        if (button != 0) return false;
        int region = regionAt(x, y);
        if (region != Integer.MIN_VALUE) {
            dragging = region;
            dragTo(region, x, y);
            return true;
        }
        int tile = tileAt(x, y);
        if (tile >= 0) {
            target.block(closest.get(tile).swatch().block());
            finished = true;
            target.closed();
            return true;
        }
        return false;
    }

    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (dragging != Integer.MIN_VALUE) {
            dragTo(dragging, x, y);
            return true;
        }
        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override public boolean mouseReleased(double x, double y, int button) {
        if (dragging != Integer.MIN_VALUE) {
            dragging = Integer.MIN_VALUE;
            apply();
            return true;
        }
        return super.mouseReleased(x, y, button);
    }

    @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        int region = regionAt(x, y);
        if (region < 0) return super.mouseScrolled(x, y, horizontal, vertical);
        // A notch nudges a slider by one step: a channel by 1, the hue by a degree, saturation and value by 1%.
        double step = Math.signum(vertical);
        int rgb = color.rgb();
        change(switch (region) {
            case 0 -> color.withChannel(16, (rgb >> 16 & 0xFF) + (int) step);
            case 1 -> color.withChannel(8, (rgb >> 8 & 0xFF) + (int) step);
            case 2 -> color.withChannel(0, (rgb & 0xFF) + (int) step);
            case 3 -> color.withHue(color.hue() + step);
            case 4 -> color.withSaturation(color.saturation() + step / 100);
            default -> color.withValue(color.value() + step / 100);
        }, true);
        return true;
    }

    private int tileAt(double x, double y) {
        if (y < closestY() || y >= closestY() + TILE) return -1;
        int index = (int) Math.floor((x - left - PAD) / (TILE + 2));
        if (x < left + PAD || index >= closest.size() || x - left - PAD - index * (TILE + 2) >= TILE) return -1;
        return index;
    }

    // Drawing

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawString(font, title, left + PAD, top + 8, PanelStyle.WHITE);
        drawSquare(graphics);
        drawHueBar(graphics);
        for (int row = 0; row < SLIDERS.length; row++) drawSlider(graphics, row);
        int rowY = top + 26 + SQUARE + 6;
        int swatchX = left + PAD + 76;
        graphics.fill(swatchX, rowY, swatchX + 50, rowY + 18, 0xFF000000);
        graphics.fill(swatchX + 1, rowY + 1, swatchX + 25, rowY + 17, 0xFF000000 | original);
        graphics.fill(swatchX + 25, rowY + 1, swatchX + 49, rowY + 17, 0xFF000000 | color.rgb());
        if (mouseX >= swatchX && mouseX < swatchX + 50 && mouseY >= rowY && mouseY < rowY + 18) {
            setTooltipForNextRenderPass(Component.literal("Before " + ColorMath.hex(original) + " · now " + ColorMath.hex(color.rgb())));
        }
        graphics.drawString(font, String.format(Locale.ROOT, "ΔE %.1f from before", ColorMath.deltaE(original, color.rgb())),
                swatchX + 56, rowY + 5, PanelStyle.MUTED);
        drawClosest(graphics, mouseX, mouseY);
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderTransparentBackground(graphics);
        graphics.fill(left - 1, top - 1, left + WIDTH + 1, top + HEIGHT + 1, PanelStyle.FRAME_EDGE);
        graphics.fill(left, top, left + WIDTH, top + HEIGHT, PanelStyle.PANEL_FILL);
    }

    private void drawSquare(GuiGraphics graphics) {
        int x0 = squareX(), y0 = squareY();
        graphics.fill(x0 - 1, y0 - 1, x0 + SQUARE + 1, y0 + SQUARE + 1, 0xFF000000);
        // RGB scales with value, so each column is a straight blend from full value at the top to black.
        for (int column = 0; column < SQUARE; column++) {
            int topColor = new Hsv(color.hue(), column / (double) (SQUARE - 1), 1).rgb();
            graphics.fillGradient(x0 + column, y0, x0 + column + 1, y0 + SQUARE, 0xFF000000 | topColor, 0xFF000000);
        }
        int markX = x0 + (int) Math.round(color.saturation() * (SQUARE - 1));
        int markY = y0 + (int) Math.round((1 - color.value()) * (SQUARE - 1));
        ring(graphics, markX, markY);
    }

    private void drawHueBar(GuiGraphics graphics) {
        int x0 = hueX(), y0 = squareY();
        graphics.fill(x0 - 1, y0 - 1, x0 + HUE_WIDTH + 1, y0 + SQUARE + 1, 0xFF000000);
        for (int segment = 0; segment < 6; segment++) {
            int from = y0 + segment * SQUARE / 6, to = y0 + (segment + 1) * SQUARE / 6;
            graphics.fillGradient(x0, from, x0 + HUE_WIDTH, to, 0xFF000000 | new Hsv(segment * 60, 1, 1).rgb(),
                    0xFF000000 | new Hsv(segment * 60 + 59.999, 1, 1).rgb());
        }
        int markY = y0 + (int) Math.round(color.hue() / 360 * (SQUARE - 1));
        graphics.fill(x0 - 2, markY - 1, x0 + HUE_WIDTH + 2, markY + 2, 0xFF000000);
        graphics.fill(x0 - 1, markY, x0 + HUE_WIDTH + 1, markY + 1, 0xFFFFFFFF);
    }

    private void drawSlider(GuiGraphics graphics, int row) {
        int y = sliderY(row), x0 = trackX(), width = trackWidth();
        graphics.drawString(font, SLIDERS[row], slidersX(), y + 1, PanelStyle.MUTED);
        graphics.fill(x0 - 1, y - 1, x0 + width + 1, y + TRACK + 1, 0xFF000000);
        int rgb = color.rgb();
        for (int column = 0; column < width; column += 2) {
            double t = column / (double) (width - 1);
            int shade = switch (row) {
                case 0 -> rgb & 0x00FFFF | (int) Math.round(t * 255) << 16;
                case 1 -> rgb & 0xFF00FF | (int) Math.round(t * 255) << 8;
                case 2 -> rgb & 0xFFFF00 | (int) Math.round(t * 255);
                case 3 -> new Hsv(t * 360, Math.max(color.saturation(), 0.6), Math.max(color.value(), 0.6)).rgb();
                case 4 -> color.withSaturation(t).rgb();
                default -> color.withValue(t).rgb();
            };
            graphics.fill(x0 + column, y, Math.min(x0 + width, x0 + column + 2), y + TRACK, 0xFF000000 | shade);
        }
        double position = switch (row) {
            case 0 -> (rgb >> 16 & 0xFF) / 255.0;
            case 1 -> (rgb >> 8 & 0xFF) / 255.0;
            case 2 -> (rgb & 0xFF) / 255.0;
            case 3 -> color.hue() / 360;
            case 4 -> color.saturation();
            default -> color.value();
        };
        int markX = x0 + (int) Math.round(position * (width - 1));
        graphics.fill(markX - 2, y - 2, markX + 2, y + TRACK + 2, 0xFF000000);
        graphics.fill(markX - 1, y - 1, markX + 1, y + TRACK + 1, 0xFFFFFFFF);
        String value = switch (row) {
            case 0 -> String.valueOf(rgb >> 16 & 0xFF);
            case 1 -> String.valueOf(rgb >> 8 & 0xFF);
            case 2 -> String.valueOf(rgb & 0xFF);
            case 3 -> Math.round(color.hue()) + "°";
            case 4 -> Math.round(color.saturation() * 100) + "%";
            default -> Math.round(color.value() * 100) + "%";
        };
        graphics.drawString(font, value, left + WIDTH - PAD - font.width(value), y + 1, PanelStyle.WHITE);
    }

    private void drawClosest(GuiGraphics graphics, int mouseX, int mouseY) {
        int y = closestY();
        graphics.drawString(font, closest.isEmpty() ? "Block colors are still being read…" : "Closest blocks · click one to use it",
                left + PAD, y - 11, PanelStyle.MUTED);
        int hovered = tileAt(mouseX, mouseY);
        try (var batch = new BlockTiles.Batch(graphics)) {
            for (int i = 0; i < closest.size(); i++) {
                Match match = closest.get(i);
                batch.add(match.swatch().block(), face, match.shownColor(), left + PAD + i * (TILE + 2), y, TILE, null);
            }
        }
        if (hovered >= 0) {
            Match match = closest.get(hovered);
            setTooltipForNextRenderPass(Component.literal(BlockColorCatalog.name(match.swatch().block()) + "\n"
                    + ColorMath.hex(match.shownColor()) + String.format(Locale.ROOT, " · ΔE %.1f", match.deltaE())));
        }
    }

    private static void ring(GuiGraphics graphics, int x, int y) {
        graphics.fill(x - 3, y - 3, x + 4, y + 4, 0xFF000000);
        graphics.fill(x - 2, y - 2, x + 3, y + 3, 0xFFFFFFFF);
        graphics.fill(x - 1, y - 1, x + 2, y + 2, 0xFF000000);
    }
}
