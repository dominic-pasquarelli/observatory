package dev.observatory.client;

import dev.observatory.api.ObservatoryPalette.CopyFormat;
import dev.observatory.api.ObservatoryPalette.Mode;
import dev.observatory.api.ObservatoryPalette.Phase;
import dev.observatory.api.ObservatoryPalette.View;
import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.ConfirmButton;
import dev.observatory.client.gui.FittedText;
import dev.observatory.client.gui.IconButton;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.gui.RowList;
import dev.observatory.client.gui.TileGrid;
import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.BlockTiles;
import dev.observatory.client.palette.BlockWall;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.client.palette.VariationMix;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.ColorChoice;
import dev.observatory.palette.ColorMath;
import dev.observatory.palette.EffortFlags.Effort;
import dev.observatory.palette.Gradients;
import dev.observatory.palette.Harmony;
import dev.observatory.palette.PaletteBook;
import dev.observatory.palette.SwatchFilter;
import dev.observatory.palette.SwatchFilter.Pool;
import dev.observatory.palette.SwatchFilter.Texture;
import dev.observatory.palette.SwatchIndex;
import dev.observatory.palette.SwatchIndex.Match;
import dev.observatory.palette.Variation;
import dev.observatory.palette.Variation.Look;
import dev.observatory.palette.Variation.Material;
import dev.observatory.palette.Variation.Spread;
import dev.observatory.palette.WallPattern.Style;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Palette: find blocks by color, build gradients, texture mixes and color schemes from blocks, and
 * keep named palettes. Results show as texture tiles or as a list, and Gradient, Variation, Harmony
 * and Palettes can preview their blocks as a wall. Reads only the client's own block textures; see
 * {@link BlockColorCatalog}.
 */
final class PaletteSection extends AbstractSection {
    private static final int RESULT_LIMIT = 40;
    private static final int NAME_LIMIT = 60;
    private static final int HARMONY_CHOICES = 3;
    private static final int STRIP_HEIGHT = 18;
    private static final int CHIP_WIDTH = 22;
    private static final int TILE = 24;
    private static final int MEMBER_TILE = 22;
    private static final int WALL_CELL = 16;
    private static final int TEXTURE_STRIP = 16;
    private static final int DETAILS_HEIGHT = 11;
    private static final Component PICK = Component.translatable("observatory_debug.palette.pick");
    private static final Tooltip PICK_HELP = Tooltip.create(Component.translatable("observatory_debug.palette.pick.tooltip"));
    private static final Tooltip ADD_HELP = Tooltip.create(Component.translatable("observatory_debug.palette.add.tooltip"));
    private static final Tooltip SOURCE_HELP = Tooltip.create(Component.translatable("observatory_debug.palette.use_source.tooltip"));
    private static final Tooltip SEARCH_HELP = Tooltip.create(Component.translatable("observatory_debug.palette.search.tooltip"));
    private static final Component NO_ROW = Component.translatable("observatory_debug.palette.reason.no_row");
    private static final Component NOT_READY = Component.translatable("observatory_debug.palette.reason.not_ready");
    private static final Tooltip EFFORT_HELP = Tooltip.create(Component.translatable("observatory_debug.palette.effort.tooltip"));
    /** Corner marks on tiles of flagged blocks: amber for avoided, red for hidden. */
    private static final int AVOID_MARK = 0xFFB347, HIDE_MARK = 0xFF6B6B;

    private EditBox searchField;
    private EditBox nameField;
    private Results results;
    private ResultTiles members;
    private BlockWall wall;
    private BlockWall textureStrip;
    private Button addButton;
    private Button secondButton;
    private Button removeButton, upButton, downButton, copyHexButton, copyIdsButton;
    private Button lessButton, moreButton, swapButton, addMixButton, shuffleButton;
    private ConfirmButton deleteButton;
    private Button addStopButton, removeStopButton;
    private Button effortButton;
    /** A message that replaces the header until another block is selected, such as after hiding one. */
    private String notice;
    private int noticeColor;
    private String noticeBlock;
    /** The block Flag last changed. Flag keeps acting on it while its notice shows, even once it leaves the results. */
    private String flagged;
    private StepsSlider stepsSlider;
    private int inputY = -1, headerY, headerRight, previewY = -1, stripY = -1, detailsY = -1;
    private Layout layoutShown;
    private int shownRevision = -1;
    private SwatchIndex shownIndex;
    private Phase shownPhase;
    private String header = "";
    private int headerColor = PanelStyle.MUTED;
    private String emptyMessage = "";
    private Gradients.Result gradient;
    private List<PaletteResult> harmonyHeads = List.of();

    PaletteSection(PanelHost host, PanelLayout layout) { super(host, layout); }

    // Layout

    @Override public void init() {
        BlockColorCatalog.request();
        notice = null;
        layoutShown = Layout.current();
        Mode mode = PalettePanel.mode();
        boolean showsWall = PalettePanel.showsWall();
        int row = BUTTON_HEIGHT + GAP;
        int y = contentTop();
        addModeButtons(y);
        y += row;
        switch (mode) {
            case MATCH -> {
                addInputRow(y);
                y += row;
            }
            case GRADIENT -> {
                addStopRow(y);
                y += row;
                addInputRow(y);
                y += row;
            }
            case VARIATION -> {
                addInputRow(y);
                y += row;
                addMixRow(y);
                y += row;
            }
            case HARMONY -> {
                addInputRow(y);
                y += row;
                addSchemeButtons(y);
                y += row;
            }
            case PALETTES -> {
                addPaletteRow(y);
                y += row;
            }
        }
        headerY = y;
        headerRight = innerRight();
        int top = y + 12;
        if (showsWall && mode != Mode.VARIATION) {
            headerRight = addWallControls(y) - GAP;
            headerY = y + 6;
            top = y + BUTTON_HEIGHT + 4;
        }
        if (mode == Mode.GRADIENT) {
            // The ideal colors as a thin bar, then the chosen blocks' textures edge to edge.
            previewY = top - 1;
            textureStrip = host.place(new BlockWall(innerLeft(), previewY + 6, innerWidth(), TEXTURE_STRIP, TEXTURE_STRIP,
                    this::describeEntry).tooltips(host::showTooltip).onClick(entry -> highlightBlock(entry.block())));
            top = previewY + 6 + TEXTURE_STRIP + 4;
        }
        if (mode == Mode.VARIATION) {
            members = host.place(new ResultTiles(top, MEMBER_TILE + 6, MEMBER_TILE));
            top += MEMBER_TILE + 8;
            detailsY = top;
            top += DETAILS_HEIGHT + 2;
        }
        boolean filters = mode != Mode.PALETTES;
        boolean tiles = !showsWall && PalettePanel.view() == View.TILES;
        int bottom = footer() - 4;
        int filterRow = BUTTON_HEIGHT + 4;
        int details = tiles ? DETAILS_HEIGHT + 2 : 0;
        // Show the palette strip whenever it leaves room for at least two rows of results.
        boolean strip = bottom - STRIP_HEIGHT - 4 - (filters ? filterRow : 0) - details - top >= 2 * RowList.ROW_HEIGHT;
        if (strip) {
            stripY = bottom - STRIP_HEIGHT;
            bottom = stripY - 4;
        }
        if (filters) {
            addFilterRow(bottom - BUTTON_HEIGHT);
            bottom -= filterRow;
        }
        if (tiles) {
            detailsY = bottom - DETAILS_HEIGHT + 2;
            bottom -= details;
        }
        if (showsWall) {
            wall = host.place(new BlockWall(innerLeft(), top, innerWidth(), bottom - top, WALL_CELL, this::describeEntry)
                    .tooltips(host::showTooltip).onClick(entry -> highlightBlock(entry.block())));
        } else if (tiles) {
            results = host.place(new ResultTiles(top, bottom - top, TILE));
        } else {
            results = host.place(new SwatchList(top, bottom - top));
        }
        if (mode == Mode.VARIATION) results = members;
        if (strip) host.place(new PaletteStrip(innerLeft(), stripY, innerWidth()));
        addFooter(mode);
        refreshResults();
    }

    private void addModeButtons(int y) {
        Mode[] modes = Mode.values();
        int viewWidth = 2 * BUTTON_HEIGHT + 2;
        int width = (innerWidth() - viewWidth - modes.length * GAP) / modes.length;
        int x = innerLeft();
        for (Mode mode : modes) {
            boolean current = PalettePanel.mode() == mode;
            var button = host.place(new IconButton(modeName(mode), modeIcon(mode), x, y, width,
                    () -> PalettePanel.setMode(mode), current, true));
            button.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.mode."
                    + mode.name().toLowerCase(Locale.ROOT) + ".tooltip")));
            button.active = !current;
            x += width + GAP;
        }
        x = innerRight() - viewWidth;
        for (View view : View.values()) {
            boolean current = PalettePanel.view() == view;
            String key = "observatory_debug.palette.view." + view.name().toLowerCase(Locale.ROOT);
            var button = host.place(new IconButton(Component.translatable(key), view == View.TILES ? Items.ITEM_FRAME : Items.WRITABLE_BOOK,
                    x, y, BUTTON_HEIGHT, () -> PalettePanel.setView(view), current, true).iconOnly());
            button.setTooltip(Tooltip.create(Component.translatable(key + ".tooltip")));
            button.active = !current;
            x += BUTTON_HEIGHT + 2;
        }
    }

    /** A color swatch, then the search field, then the pick button. */
    private void addInputRow(int y) {
        inputY = y;
        int pickWidth = font.width(PICK) + IconButton.ICON_SPACE + 12;
        int fieldLeft = innerLeft() + BUTTON_HEIGHT + GAP;
        int fieldRight = innerRight() - pickWidth - GAP;
        boolean stop = PalettePanel.mode() == Mode.GRADIENT;
        searchField = host.place(new EditBox(font, fieldLeft, y, fieldRight - fieldLeft, BUTTON_HEIGHT,
                Component.translatable(stop ? "observatory_debug.palette.stop.field" : "observatory_debug.palette.search.field")));
        searchField.setMaxLength(PalettePanel.MAX_QUERY_LENGTH);
        searchField.setHint(Component.translatable("observatory_debug.palette.search.hint"));
        searchField.setValue(stop ? PalettePanel.stopQuery() : PalettePanel.query());
        searchField.setResponder(value -> {
            if (PalettePanel.mode() == Mode.GRADIENT) PalettePanel.setStopQuery(value);
            else PalettePanel.setQuery(value);
        });
        searchField.setTooltip(SEARCH_HELP);
        var pick = host.place(new IconButton(PICK, Items.SPYGLASS, innerRight() - pickWidth, y, pickWidth,
                PalettePanel::pickInWorld, false, true));
        pick.setTooltip(PICK_HELP);
    }

    private void addSchemeButtons(int y) {
        Harmony[] schemes = Harmony.values();
        int width = (innerWidth() - (schemes.length - 1) * GAP) / schemes.length;
        int x = innerLeft();
        for (Harmony scheme : schemes) {
            String key = "observatory_debug.palette.harmony." + scheme.name().toLowerCase(Locale.ROOT);
            var button = host.place(Button.builder(Component.translatable(key), b -> PalettePanel.setHarmony(scheme))
                    .bounds(x, y, width, BUTTON_HEIGHT).build());
            button.setTooltip(Tooltip.create(Component.translatable(key + ".tooltip")));
            button.active = PalettePanel.harmony() != scheme;
            x += width + GAP;
        }
    }

    /** How many blocks, how far they may stray, which materials and looks, the wall pattern, and a new layout. */
    private void addMixRow(int y) {
        VariationMix mix = PalettePanel.mix();
        Component shuffle = Component.translatable("observatory_debug.palette.shuffle");
        var sizes = IntStream.rangeClosed(Variation.MIN_BLOCKS, Variation.MAX_BLOCKS).boxed().toList();
        int[] widths = shareWidths(innerWidth(),
                widest(sizes.stream().map(PaletteSection::blocksLabel)),
                widest(Arrays.stream(Spread.values()).map(PaletteSection::spreadLabel)),
                widest(Arrays.stream(Material.values()).map(PaletteSection::materialLabel)),
                widest(Arrays.stream(Look.values()).map(PaletteSection::lookLabel)),
                widest(PalettePanel.wallStyles(Mode.VARIATION).stream().map(PaletteSection::styleLabel)),
                widest(Stream.of(shuffle)));
        int x = innerLeft();
        host.place(CycleButton.<Integer>builder(PaletteSection::blocksLabel)
                .withValues(sizes).displayOnlyValue().withInitialValue(mix.count())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.mix.blocks.tooltip")))
                .create(x, y, widths[0], BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.mix.blocks"),
                        (button, value) -> PalettePanel.mix().setCount(value)));
        x += widths[0] + GAP;
        host.place(CycleButton.<Spread>builder(PaletteSection::spreadLabel).withValues(Spread.values()).displayOnlyValue()
                .withInitialValue(mix.spread())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.spread.tooltip",
                        String.format(Locale.ROOT, "%.0f", value.deltaE()))))
                .create(x, y, widths[1], BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.spread"),
                        (button, value) -> PalettePanel.mix().setSpread(value)));
        x += widths[1] + GAP;
        host.place(CycleButton.<Material>builder(PaletteSection::materialLabel).withValues(Material.values()).displayOnlyValue()
                .withInitialValue(mix.material())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.material."
                        + value.name().toLowerCase(Locale.ROOT) + ".tooltip")))
                .create(x, y, widths[2], BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.material"),
                        (button, value) -> PalettePanel.mix().setMaterial(value)));
        x += widths[2] + GAP;
        host.place(CycleButton.<Look>builder(PaletteSection::lookLabel).withValues(Look.values()).displayOnlyValue()
                .withInitialValue(mix.look())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.look."
                        + value.name().toLowerCase(Locale.ROOT) + ".tooltip")))
                .create(x, y, widths[3], BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.look"),
                        (button, value) -> PalettePanel.mix().setLook(value)));
        x += widths[3] + GAP;
        addStyleButton(x, y, widths[4], Mode.VARIATION);
        x += widths[4] + GAP;
        shuffleButton = host.place(Button.builder(shuffle, b -> PalettePanel.shuffle())
                .bounds(x, y, innerRight() - x, BUTTON_HEIGHT).build());
        shuffleButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.shuffle.tooltip")));
    }

    /** The wall pattern and shuffle buttons at the right of the header line; returns their left edge. */
    private int addWallControls(int y) {
        Mode mode = PalettePanel.mode();
        Component shuffle = Component.translatable("observatory_debug.palette.shuffle");
        int shuffleWidth = font.width(shuffle) + 16;
        int styleWidth = PalettePanel.wallStyles(mode).stream().mapToInt(style -> font.width(styleLabel(style))).max().orElse(40) + 16;
        int x = innerRight() - shuffleWidth;
        shuffleButton = host.place(Button.builder(shuffle, b -> PalettePanel.shuffle()).bounds(x, y, shuffleWidth, BUTTON_HEIGHT).build());
        shuffleButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.shuffle.tooltip")));
        shuffleButton.active = PalettePanel.wallStyle(mode) != Style.BANDS;
        x -= styleWidth + GAP;
        addStyleButton(x, y, styleWidth, mode);
        return x;
    }

    private void addStyleButton(int x, int y, int width, Mode mode) {
        host.place(CycleButton.<Style>builder(PaletteSection::styleLabel).withValues(PalettePanel.wallStyles(mode))
                .displayOnlyValue().withInitialValue(PalettePanel.wallStyle(mode))
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.pattern."
                        + value.name().toLowerCase(Locale.ROOT) + ".tooltip")))
                .create(x, y, width, BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.pattern"),
                        (button, value) -> PalettePanel.setWallStyle(mode, value)));
    }

    /** Stop chips, add and remove, the step count and the repeat choice. */
    private void addStopRow(int y) {
        List<ColorChoice> stops = PalettePanel.stops();
        int x = innerLeft();
        for (int i = 0; i < stops.size(); i++) {
            host.place(new StopChip(x, y, i));
            x += CHIP_WIDTH + 2;
        }
        x += GAP - 2;
        addStopButton = host.place(button("+", x, y, BUTTON_HEIGHT, PalettePanel::addStop));
        addStopButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.stop.add.tooltip")));
        addStopButton.active = stops.size() < Gradients.MAX_STOPS;
        x += BUTTON_HEIGHT + 2;
        removeStopButton = host.place(button("−", x, y, BUTTON_HEIGHT, PalettePanel::removeStop));
        removeStopButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.stop.remove.tooltip")));
        removeStopButton.active = stops.size() > Gradients.MIN_STOPS;
        x += BUTTON_HEIGHT + GAP;
        Component once = Component.translatable("observatory_debug.palette.each_once.on");
        Component repeats = Component.translatable("observatory_debug.palette.each_once.off");
        int toggleWidth = Math.max(font.width(once), font.width(repeats)) + 12;
        int sliderWidth = innerRight() - x - toggleWidth - GAP;
        if (sliderWidth >= 60) {
            stepsSlider = host.place(new StepsSlider(x, y, sliderWidth));
            x += sliderWidth + GAP;
        } else {
            toggleWidth = innerRight() - x;
        }
        host.place(CycleButton.booleanBuilder(once, repeats).displayOnlyValue()
                .withInitialValue(PalettePanel.eachOnce())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.each_once.tooltip")))
                .create(x, y, toggleWidth, BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.each_once"),
                        (button, value) -> PalettePanel.setEachOnce(value)));
    }

    private void addPaletteRow(int y) {
        PaletteBook book = PalettePanel.book();
        Component create = Component.translatable("observatory_debug.palette.new");
        Component delete = Component.translatable("observatory_debug.palette.delete");
        int newWidth = font.width(create) + 12, deleteWidth = font.width(delete) + 12;
        int x = innerLeft();
        var previous = host.place(button("<", x, y, BUTTON_HEIGHT, () -> PalettePanel.update(b -> b.select(b.active() - 1))));
        previous.active = book.active() > 0;
        previous.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.previous.tooltip")));
        x += BUTTON_HEIGHT + 2;
        int fieldRight = innerRight() - newWidth - deleteWidth - BUTTON_HEIGHT - 2 * GAP - 2;
        nameField = host.place(new EditBox(font, x, y, fieldRight - x, BUTTON_HEIGHT,
                Component.translatable("observatory_debug.palette.name.field")));
        nameField.setMaxLength(PaletteBook.MAX_NAME_LENGTH);
        nameField.setValue(book.current().name());
        nameField.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.name.tooltip")));
        x = fieldRight + 2;
        var next = host.place(button(">", x, y, BUTTON_HEIGHT, () -> PalettePanel.update(b -> b.select(b.active() + 1))));
        next.active = book.active() < book.palettes().size() - 1;
        next.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.next.tooltip")));
        x += BUTTON_HEIGHT + GAP;
        var created = host.place(Button.builder(create, b -> PalettePanel.update(PaletteBook::create))
                .bounds(x, y, newWidth, BUTTON_HEIGHT).build());
        created.active = book.palettes().size() < PaletteBook.MAX_PALETTES;
        created.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.new.tooltip")));
        x += newWidth + GAP;
        deleteButton = host.place(new ConfirmButton(x, y, deleteWidth, delete, () -> PalettePanel.update(PaletteBook::delete)));
        deleteButton.configure(delete, !book.current().entries().isEmpty(),
                Component.translatable("observatory_debug.palette.delete.confirm"),
                Tooltip.create(Component.translatable("observatory_debug.palette.delete.confirm.tooltip")));
        deleteButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.delete.tooltip")));
    }

    private void addFilterRow(int y) {
        Component vanilla = Component.translatable("observatory_debug.palette.mods.vanilla");
        Component allMods = Component.translatable("observatory_debug.palette.mods.all");
        Component flagsOn = Component.translatable("observatory_debug.palette.flags.on");
        Component flagsOff = Component.translatable("observatory_debug.palette.flags.off");
        int[] widths = shareWidths(innerWidth(),
                widest(Arrays.stream(Face.values()).map(PaletteSection::faceLabel)),
                widest(Arrays.stream(Pool.values()).map(PaletteSection::poolLabel)),
                widest(Arrays.stream(Texture.values()).map(PaletteSection::textureLabel)),
                widest(Stream.of(vanilla, allMods)),
                widest(Stream.of(flagsOn, flagsOff)));
        int x = innerLeft();
        SwatchFilter filter = PalettePanel.filter();
        host.place(CycleButton.<Face>builder(PaletteSection::faceLabel).withValues(Face.values()).displayOnlyValue()
                .withInitialValue(filter.face())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.face.tooltip")))
                .create(x, y, widths[0], BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.face"),
                        (button, value) -> PalettePanel.setFilter(PalettePanel.filter().withFace(value))));
        x += widths[0] + GAP;
        host.place(CycleButton.<Pool>builder(PaletteSection::poolLabel).withValues(Pool.values()).displayOnlyValue()
                .withInitialValue(filter.pool())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.pool."
                        + value.name().toLowerCase(Locale.ROOT) + ".tooltip")))
                .create(x, y, widths[1], BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.pool"),
                        (button, value) -> PalettePanel.setFilter(PalettePanel.filter().withPool(value))));
        x += widths[1] + GAP;
        host.place(CycleButton.<Texture>builder(PaletteSection::textureLabel).withValues(Texture.values()).displayOnlyValue()
                .withInitialValue(filter.texture())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.texture.tooltip")))
                .create(x, y, widths[2], BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.texture"),
                        (button, value) -> PalettePanel.setFilter(PalettePanel.filter().withTexture(value))));
        x += widths[2] + GAP;
        host.place(CycleButton.booleanBuilder(vanilla, allMods).displayOnlyValue()
                .withInitialValue(BlockSwatch.VANILLA.equals(filter.namespace()))
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.mods.tooltip")))
                .create(x, y, widths[3], BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.mods"),
                        (button, value) -> PalettePanel.setFilter(PalettePanel.filter().withNamespace(value ? BlockSwatch.VANILLA : null))));
        x += widths[3] + GAP;
        host.place(CycleButton.booleanBuilder(flagsOn, flagsOff).displayOnlyValue()
                .withInitialValue(filter.flagsOn())
                .withTooltip(value -> Tooltip.create(flagsHelp()))
                .create(x, y, innerRight() - x, BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.flags"),
                        (button, value) -> PalettePanel.setFlagsOn(value)));
    }

    private static Component flagsHelp() {
        var flags = PalettePanel.flags().blocks().values();
        long hidden = flags.stream().filter(effort -> effort == Effort.HIDE).count();
        var help = Component.translatable("observatory_debug.palette.flags.tooltip", flags.size() - hidden, hidden);
        String problem = PalettePanel.flagProblem();
        return problem == null ? help : help.copy().append("\n" + problem);
    }

    /** The widest label plus button padding. */
    private int widest(Stream<Component> labels) {
        return labels.mapToInt(font::width).max().orElse(0) + 12;
    }

    /**
     * Widths for a row of buttons with {@link #GAP} between them that fills {@code total}: each gets its
     * wanted width and an equal share of what is left, or a proportional part when they do not fit.
     */
    private static int[] shareWidths(int total, int... wanted) {
        int room = total - (wanted.length - 1) * GAP;
        int sum = IntStream.of(wanted).sum();
        int[] widths = new int[wanted.length];
        for (int i = 0; i < wanted.length; i++) {
            widths[i] = sum <= room ? wanted[i] + (room - sum) / wanted.length : wanted[i] * room / sum;
        }
        return widths;
    }

    private void addFooter(Mode mode) {
        int right = innerRight() - 72 - GAP;
        int x = innerLeft();
        Component preview = Component.translatable(PalettePanel.preview()
                ? "observatory_debug.palette.preview.off" : "observatory_debug.palette.preview.on");
        int previewWidth = Math.max(font.width(Component.translatable("observatory_debug.palette.preview.on")),
                font.width(Component.translatable("observatory_debug.palette.preview.off"))) + 12;
        switch (mode) {
            case PALETTES -> {
                Component remove = Component.translatable("observatory_debug.palette.remove");
                Component copyHex = Component.translatable("observatory_debug.palette.copy.hex");
                Component copyIds = Component.translatable("observatory_debug.palette.copy.ids");
                removeButton = host.place(Button.builder(remove, b -> removeHighlighted())
                        .bounds(x, footer(), font.width(remove) + 12, BUTTON_HEIGHT).build());
                x = removeButton.getRight() + GAP;
                upButton = host.place(button("↑", x, footer(), BUTTON_HEIGHT, () -> moveHighlighted(-1)));
                upButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.up.tooltip")));
                x += BUTTON_HEIGHT + 2;
                downButton = host.place(button("↓", x, footer(), BUTTON_HEIGHT, () -> moveHighlighted(1)));
                downButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.down.tooltip")));
                x += BUTTON_HEIGHT + GAP;
                int copyWidth = Math.min((right - x - previewWidth - 2 * GAP) / 2, Math.max(font.width(copyHex), font.width(copyIds)) + 12);
                copyHexButton = host.place(Button.builder(copyHex, b -> PalettePanel.copy(CopyFormat.HEX))
                        .bounds(x, footer(), copyWidth, BUTTON_HEIGHT).build());
                copyHexButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.copy.hex.tooltip")));
                x += copyWidth + GAP;
                copyIdsButton = host.place(Button.builder(copyIds, b -> PalettePanel.copy(CopyFormat.IDS))
                        .bounds(x, footer(), copyWidth, BUTTON_HEIGHT).build());
                copyIdsButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.copy.ids.tooltip")));
                x += copyWidth + GAP;
                addPreviewButton(x, previewWidth, preview);
            }
            case VARIATION -> {
                lessButton = host.place(button("−", x, footer(), BUTTON_HEIGHT, () -> changeWeight(-1)));
                lessButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.weight.less.tooltip")));
                x += BUTTON_HEIGHT + 2;
                moreButton = host.place(button("+", x, footer(), BUTTON_HEIGHT, () -> changeWeight(1)));
                moreButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.weight.more.tooltip")));
                x += BUTTON_HEIGHT + GAP;
                Component swap = Component.translatable("observatory_debug.palette.swap");
                swapButton = host.place(Button.builder(swap, b -> swapHighlighted())
                        .bounds(x, footer(), font.width(swap) + 16, BUTTON_HEIGHT).build());
                x = swapButton.getRight() + GAP;
                Component addAll = Component.translatable("observatory_debug.palette.add_mix");
                int effortWidth = effortWidth();
                addMixButton = host.place(Button.builder(addAll, b -> addMix())
                        .bounds(x, footer(), Math.min(right - x - effortWidth - GAP, font.width(addAll) + 16), BUTTON_HEIGHT).build());
                addEffortButton(addMixButton.getRight() + GAP, effortWidth);
            }
            default -> {
                Component add = Component.translatable("observatory_debug.palette.add");
                Component second = Component.translatable(mode == Mode.GRADIENT
                        ? "observatory_debug.palette.add_all" : "observatory_debug.palette.use_source");
                boolean previews = mode != Mode.MATCH;
                int effortWidth = effortWidth();
                int room = right - x - (previews ? previewWidth + GAP : 0) - effortWidth - GAP;
                int width = Math.min((room - GAP) / 2, Math.max(font.width(add), font.width(second)) + 16);
                addButton = host.place(Button.builder(add, b -> addHighlighted()).bounds(x, footer(), width, BUTTON_HEIGHT).build());
                secondButton = host.place(Button.builder(second, b -> {
                    if (PalettePanel.mode() == Mode.GRADIENT) addAllSteps();
                    else useHighlightedAsSource();
                }).bounds(x + width + GAP, footer(), width, BUTTON_HEIGHT).build());
                x += 2 * (width + GAP);
                if (previews) {
                    addPreviewButton(x, previewWidth, preview);
                    x += previewWidth + GAP;
                }
                addEffortButton(x, effortWidth);
            }
        }
    }

    private int effortWidth() { return widest(Stream.of((Effort) null, Effort.AVOID, Effort.HIDE).map(PaletteSection::effortLabel)); }

    /** Cycles the selected block's flag: none, avoid, hide. */
    private void addEffortButton(int x, int width) {
        effortButton = host.place(Button.builder(effortLabel(null), b -> cycleEffort()).bounds(x, footer(), width, BUTTON_HEIGHT).build());
    }

    private void addPreviewButton(int x, int width, Component label) {
        var button = host.place(Button.builder(label, b -> PalettePanel.setPreview(!PalettePanel.preview()))
                .bounds(x, footer(), width, BUTTON_HEIGHT).build());
        button.setTooltip(Tooltip.create(Component.translatable(PalettePanel.preview()
                ? "observatory_debug.palette.preview.off.tooltip" : "observatory_debug.palette.preview.on.tooltip")));
    }

    // Updates

    /** The panel state that decides which widgets exist; a change rebuilds the tab. */
    private record Layout(Mode mode, Harmony harmony, int stops, int selectedStop, int palette, int palettes, View view,
            boolean wall, Style style, int mixBlocks, Variation.Rules rules) {
        static Layout current() {
            Mode mode = PalettePanel.mode();
            var book = PalettePanel.book();
            boolean variation = mode == Mode.VARIATION;
            return new Layout(mode, mode == Mode.HARMONY ? PalettePanel.harmony() : null,
                    mode == Mode.GRADIENT ? PalettePanel.stops().size() : 0,
                    mode == Mode.GRADIENT ? PalettePanel.selectedStop() : 0,
                    mode == Mode.PALETTES ? book.active() : 0, mode == Mode.PALETTES ? book.palettes().size() : 0,
                    PalettePanel.view(), PalettePanel.showsWall(),
                    PalettePanel.showsWall() ? PalettePanel.wallStyle(mode) : null,
                    variation ? PalettePanel.mix().count() : 0, variation ? PalettePanel.mix().rules() : null);
        }
    }

    @Override public boolean needsRebuild() { return !Layout.current().equals(layoutShown); }

    @Override public void tick(Snapshot snapshot, boolean changed) {
        if (needsRebuild()) return;
        var status = BlockColorCatalog.status();
        if (PalettePanel.revision() != shownRevision || BlockColorCatalog.index() != shownIndex
                || status.phase() != shownPhase) {
            refreshResults();
        } else if (status.phase() == Phase.INDEXING) {
            updateHeader();
        }
        if (searchField != null) {
            String wanted = PalettePanel.mode() == Mode.GRADIENT ? PalettePanel.stopQuery() : PalettePanel.query();
            if (!searchField.getValue().equals(wanted)) searchField.setValue(wanted);
            // The help would cover the first results while the pointer rests on the field being typed in.
            Tooltip help = searchField.isFocused() ? null : SEARCH_HELP;
            if (searchField.getTooltip() != help) searchField.setTooltip(help);
        }
        if (nameField != null && !nameField.isFocused()) applyRename();
        if (stepsSlider != null) stepsSlider.sync();
        updateButtons();
    }

    private void refreshResults() {
        var status = BlockColorCatalog.status();
        SwatchIndex index = BlockColorCatalog.index();
        shownRevision = PalettePanel.revision();
        shownIndex = index;
        shownPhase = status.phase();
        gradient = null;
        harmonyHeads = List.of();
        var rows = new ArrayList<PaletteResult>();
        Face face = PalettePanel.filter().face();
        switch (PalettePanel.mode()) {
            case MATCH -> {
                if (PalettePanel.searchingNames()) nameRows(rows, PalettePanel.query());
                else {
                    ColorChoice source = PalettePanel.source();
                    Set<String> excluded = source.block() == null ? Set.of() : Set.of(source.block());
                    for (var match : index.nearest(source.color(face), PalettePanel.filter(), RESULT_LIMIT, excluded)) {
                        rows.add(PaletteResult.match(match.swatch().block(), match.swatch(), match.shownColor(), match.deltaE(), -1, ""));
                    }
                }
            }
            case VARIATION -> {
                if (PalettePanel.searchingNames()) nameRows(rows, PalettePanel.query());
                else mixRows(rows, index);
            }
            case HARMONY -> {
                if (PalettePanel.searchingNames()) nameRows(rows, PalettePanel.query());
                else harmonyRows(rows, index, face);
            }
            case GRADIENT -> {
                if (PalettePanel.searchingStopNames()) nameRows(rows, PalettePanel.stopQuery());
                else gradientRows(rows, index, face);
            }
            case PALETTES -> {
                var entries = PalettePanel.book().current().entries();
                for (int i = 0; i < entries.size(); i++) {
                    var entry = entries.get(i);
                    BlockSwatch swatch = index.find(entry.block()).orElse(null);
                    float[] scale = swatch == null || !swatch.has(Trait.TINTED) ? null
                            : BlockTiles.tintScale(entry.rgb(), swatch.color(face));
                    rows.add(new PaletteResult(i + ":" + entry.block(), entry.block(), swatch, entry.rgb(), Double.NaN, -1,
                            (i + 1) + ".", false, "", scale));
                }
            }
        }
        if (results != null) results.update(rows);
        updateWalls(rows, index, face);
        updateHeader();
        updateButtons();
    }

    /** Shows {@code text} in place of the header until a block other than {@code block} is selected. */
    private void notice(String text, int color, String block) {
        notice = text;
        noticeColor = color;
        noticeBlock = block;
        updateHeader();
    }

    private void nameRows(List<PaletteResult> rows, String query) {
        for (BlockSwatch swatch : BlockColorCatalog.search(query, NAME_LIMIT)) {
            rows.add(PaletteResult.named(swatch, swatch.color(PalettePanel.filter().face())));
        }
    }

    private void mixRows(List<PaletteResult> rows, SwatchIndex index) {
        VariationMix mix = PalettePanel.mix();
        mix.refresh(index, PalettePanel.source(), PalettePanel.filter());
        var list = mix.members();
        for (int i = 0; i < list.size(); i++) {
            Match match = list.get(i);
            rows.add(PaletteResult.match("mix:" + match.swatch().block(), match.swatch(), match.shownColor(), match.deltaE(), -1,
                    i == 0 ? "Base" : "").withBadge(mix.percent(i) + "%"));
        }
    }

    private void harmonyRows(List<PaletteResult> rows, SwatchIndex index, Face face) {
        ColorChoice source = PalettePanel.source();
        List<Integer> colors = PalettePanel.harmony().colors(source.color(face));
        Set<String> excluded = source.block() == null ? Set.of() : Set.of(source.block());
        boolean heads = PalettePanel.view() == View.TILES;
        var groupHeads = new ArrayList<PaletteResult>();
        // Index 0 is the base color itself, which Match already covers.
        for (int group = 1; group < colors.size(); group++) {
            int target = colors.get(group);
            PaletteResult head = PaletteResult.color("color:" + group, target);
            groupHeads.add(head);
            if (heads) rows.add(head);
            for (var match : index.nearest(target, PalettePanel.filter(), HARMONY_CHOICES, excluded)) {
                rows.add(PaletteResult.match(group + ":" + match.swatch().block(), match.swatch(), match.shownColor(),
                        match.deltaE(), target, ""));
            }
        }
        harmonyHeads = List.copyOf(groupHeads);
    }

    private void gradientRows(List<PaletteResult> rows, SwatchIndex index, Face face) {
        var stops = PalettePanel.stops().stream().map(stop -> stop.color(face)).toList();
        gradient = Gradients.match(index, stops, PalettePanel.steps(), PalettePanel.filter(), PalettePanel.eachOnce());
        for (int i = 0; i < gradient.steps().size(); i++) {
            var match = gradient.steps().get(i);
            rows.add(PaletteResult.match(i + ":" + match.swatch().block(), match.swatch(), match.shownColor(), match.deltaE(),
                    gradient.targets().get(i), (i + 1) + "."));
        }
    }

    /** Fills the texture strip and the preview wall from the current results. */
    private void updateWalls(List<PaletteResult> rows, SwatchIndex index, Face face) {
        Mode mode = PalettePanel.mode();
        if (textureStrip != null) {
            var steps = gradient == null ? List.<BlockWall.Entry>of() : gradient.steps().stream()
                    .map(match -> new BlockWall.Entry(match.swatch().block(), match.shownColor())).toList();
            textureStrip.setContent(steps, Collections.nCopies(steps.size(), 1), Style.BANDS, 0, face);
        }
        if (wall == null) return;
        var entries = new ArrayList<BlockWall.Entry>();
        var weights = new ArrayList<Integer>();
        switch (mode) {
            case GRADIENT -> {
                if (gradient != null) {
                    for (Match match : gradient.steps()) entries.add(new BlockWall.Entry(match.swatch().block(), match.shownColor()));
                }
            }
            case VARIATION -> {
                VariationMix mix = PalettePanel.mix();
                // Lighter to darker, so patches shade from one neighbor to the next.
                var order = IntStream.range(0, mix.members().size()).boxed()
                        .sorted(Comparator.comparingDouble(i -> -ColorMath.toOkLab(mix.members().get(i).shownColor()).l())).toList();
                for (int i : order) {
                    Match match = mix.members().get(i);
                    entries.add(new BlockWall.Entry(match.swatch().block(), match.shownColor()));
                    weights.add(mix.weights().get(i));
                }
            }
            case HARMONY -> {
                ColorChoice source = PalettePanel.source();
                BlockSwatch base = source.swatch() != null ? source.swatch()
                        : index.nearest(source.rgb(), PalettePanel.filter(), 1, Set.of()).stream().map(Match::swatch).findFirst().orElse(null);
                if (base != null) entries.add(new BlockWall.Entry(base.block(), base.color(face)));
                String group = null;
                for (PaletteResult row : rows) {
                    if (!row.isBlock()) continue;
                    String prefix = row.key().substring(0, row.key().indexOf(':'));
                    if (prefix.equals(group)) continue;
                    group = prefix;
                    entries.add(new BlockWall.Entry(row.block(), row.shown()));
                }
            }
            case PALETTES -> {
                for (PaletteResult row : rows) entries.add(new BlockWall.Entry(row.block(), row.shown(), row.tintScale()));
            }
            case MATCH -> {}
        }
        if (weights.isEmpty()) weights.addAll(Collections.nCopies(entries.size(), 1));
        wall.setContent(entries, weights, PalettePanel.wallStyle(mode), PalettePanel.wallSeed(), face);
    }

    private void updateHeader() {
        if (notice != null) {
            header = notice;
            headerColor = noticeColor;
            return;
        }
        var status = BlockColorCatalog.status();
        headerColor = PanelStyle.MUTED;
        Mode mode = PalettePanel.mode();
        if (status.phase() != Phase.READY && mode != Mode.PALETTES) {
            header = String.format(Locale.ROOT, "Reading block colors… %,d of %,d", status.done(), status.total());
            emptyMessage = "Block colors are read once from your textures and resource packs.";
            return;
        }
        Face face = PalettePanel.filter().face();
        emptyMessage = "No blocks pass these filters. Try All placeable, Any texture or All mods.";
        switch (mode) {
            case MATCH, HARMONY, VARIATION -> {
                if (PalettePanel.searchingNames()) {
                    header = "Blocks named “" + PalettePanel.query().strip() + "” · click one to use its color";
                    emptyMessage = "No block name or ID contains that text. A color needs # and 3 or 6 hex digits.";
                } else {
                    ColorChoice source = PalettePanel.source();
                    String color = ColorMath.hex(source.color(face));
                    String named = source.label() + (source.swatch() == null ? "" : " " + color);
                    if (mode == Mode.MATCH) header = "Closest to " + named;
                    else if (mode == Mode.VARIATION) mixHeader(named);
                    else {
                        header = schemeName(PalettePanel.harmony()) + " of " + named;
                        if (Harmony.nearlyGrey(source.color(face)) && PalettePanel.harmony() != Harmony.TINTS_AND_SHADES) {
                            header += " · nearly grey, so hues barely change";
                            headerColor = PanelStyle.WARNING;
                        }
                    }
                }
            }
            case GRADIENT -> {
                if (PalettePanel.searchingStopNames()) {
                    header = "Blocks named “" + PalettePanel.stopQuery().strip() + "” · click one for stop "
                            + (PalettePanel.selectedStop() + 1);
                    emptyMessage = "No block name or ID contains that text. A color needs # and 3 or 6 hex digits.";
                } else if (gradient != null && !gradient.steps().isEmpty() && PalettePanel.eachOnce() && !gradient.eachOnce()) {
                    header = "Too few blocks pass the filters to use each once, so some repeat";
                    headerColor = PanelStyle.WARNING;
                } else if (!Gradients.landsOnEveryStop(PalettePanel.stops().size(), PalettePanel.steps())) {
                    int segments = PalettePanel.stops().size() - 1;
                    int suggested = ((PalettePanel.steps() - 1 + segments - 1) / segments) * segments + 1;
                    header = "Middle stops fall between steps · " + Math.min(Gradients.MAX_STEPS, suggested)
                            + " steps would land on each";
                } else {
                    header = PalettePanel.steps() + " steps through " + PalettePanel.stops().size() + " stops · bar shows the ideal colors";
                }
            }
            case PALETTES -> {
                var book = PalettePanel.book();
                if (PalettePanel.saveProblem() != null) {
                    header = PalettePanel.saveProblem();
                    headerColor = PanelStyle.WARNING;
                } else {
                    header = String.format(Locale.ROOT, "%d of %d blocks · palette %d of %d · saved to observatory/palettes.json",
                            book.current().entries().size(), PaletteBook.MAX_ENTRIES, book.active() + 1, book.palettes().size());
                }
                emptyMessage = "Empty. Add blocks from Match, Gradient, Variation or Harmony.";
            }
        }
    }

    private void mixHeader(String named) {
        VariationMix mix = PalettePanel.mix();
        if (mix.members().isEmpty()) {
            header = "No block passes these filters";
            headerColor = PanelStyle.WARNING;
            return;
        }
        if (!mix.complete()) {
            header = "Only " + mix.members().size() + " of " + mix.count() + " blocks fit " + spreadLabel(mix.spread()).getString()
                    + " · try " + looser(mix);
            headerColor = PanelStyle.WARNING;
            return;
        }
        var colors = mix.members().stream().map(Match::shownColor).toList();
        header = "Mix for " + named + " · reads as " + ColorMath.hex(Variation.average(colors, mix.weights()));
    }

    /** The mix rules that could be loosened, as "a wider spread, any look or other filters". */
    private static String looser(VariationMix mix) {
        var tries = new ArrayList<String>();
        if (mix.spread() != Spread.BOLD) tries.add("a wider spread");
        if (mix.look() == Look.SIMILAR) tries.add("any look");
        if (mix.material() == Material.SAME) tries.add("any material");
        tries.add("other filters");
        String last = tries.removeLast();
        return tries.isEmpty() ? last : String.join(", ", tries) + " or " + last;
    }

    private void updateButtons() {
        boolean ready = BlockColorCatalog.status().phase() == Phase.READY;
        String highlighted = PalettePanel.highlighted();
        if (notice != null && highlighted != null && !highlighted.equals(noticeBlock)) {
            notice = null;
            updateHeader();
        }
        if (effortButton != null) {
            String target = flagTarget();
            Effort effort = target == null ? null : PalettePanel.flags().effort(target);
            effortButton.setMessage(effortLabel(effort));
            Availability.apply(effortButton, !ready ? NOT_READY : target == null ? NO_ROW : null, EFFORT_HELP);
        }
        PaletteBook book = PalettePanel.book();
        Component full = Component.translatable("observatory_debug.palette.reason.full", book.current().name());
        if (addButton != null) {
            Component reason = !ready ? NOT_READY : highlighted == null ? NO_ROW
                    : book.current().contains(highlighted) ? Component.translatable("observatory_debug.palette.reason.present", book.current().name())
                    : book.current().full() ? full
                    : null;
            Availability.apply(addButton, reason, ADD_HELP);
        }
        if (secondButton != null) {
            if (PalettePanel.mode() == Mode.GRADIENT) {
                boolean any = gradient != null && !gradient.steps().isEmpty();
                Availability.apply(secondButton, !ready ? NOT_READY : !any ? NO_ROW : book.current().full() ? full : null,
                        Tooltip.create(Component.translatable("observatory_debug.palette.add_all.tooltip")));
            } else {
                Availability.apply(secondButton, !ready ? NOT_READY : highlighted == null ? NO_ROW : null, SOURCE_HELP);
            }
        }
        if (lessButton != null) {
            VariationMix mix = PalettePanel.mix();
            int position = highlighted == null ? -1 : mix.position(highlighted);
            Component pick = Component.translatable("observatory_debug.palette.reason.no_member");
            lessButton.active = mix.canChangeWeight(position, -1);
            moreButton.active = mix.canChangeWeight(position, 1);
            Availability.apply(swapButton, position < 0 ? pick
                    : position == 0 ? Component.translatable("observatory_debug.palette.reason.base") : null,
                    Tooltip.create(Component.translatable("observatory_debug.palette.swap.tooltip")));
            Availability.apply(addMixButton, !ready ? NOT_READY : mix.members().isEmpty() ? NO_ROW : book.current().full() ? full : null,
                    Tooltip.create(Component.translatable("observatory_debug.palette.add_mix.tooltip")));
        }
        if (removeButton != null) {
            int index = highlightedIndex();
            Component none = Component.translatable("observatory_debug.palette.reason.no_entry");
            Availability.apply(removeButton, index < 0 ? none : null,
                    Tooltip.create(Component.translatable("observatory_debug.palette.remove.tooltip")));
            upButton.active = index > 0;
            downButton.active = index >= 0 && index < book.current().entries().size() - 1;
            boolean empty = book.current().entries().isEmpty();
            copyHexButton.active = !empty;
            copyIdsButton.active = !empty;
        }
        if (deleteButton != null && !deleteButton.armed()) {
            Component delete = Component.translatable("observatory_debug.palette.delete");
            deleteButton.configure(delete, !book.current().entries().isEmpty(),
                    Component.translatable("observatory_debug.palette.delete.confirm"),
                    Tooltip.create(Component.translatable("observatory_debug.palette.delete.confirm.tooltip")));
        }
    }

    // Actions

    private void addHighlighted() {
        String block = PalettePanel.highlighted();
        if (block != null) PalettePanel.addToPalette(block);
    }

    private void addAllSteps() {
        if (gradient == null) return;
        PalettePanel.addAllToPalette(gradient.steps().stream().map(match -> match.swatch().block()).toList());
    }

    private void addMix() {
        PalettePanel.addAllToPalette(PalettePanel.mix().members().stream().map(match -> match.swatch().block()).toList());
    }

    private void changeWeight(int delta) {
        String block = PalettePanel.highlighted();
        if (block != null) PalettePanel.mix().changeWeight(PalettePanel.mix().position(block), delta);
    }

    private void swapHighlighted() {
        String block = PalettePanel.highlighted();
        if (block == null) return;
        VariationMix mix = PalettePanel.mix();
        int position = mix.position(block);
        if (mix.swap(position)) PalettePanel.highlight(mix.members().get(position).swatch().block());
        else if (position > 0) notice("No other block fits this mix · try " + looser(mix), PanelStyle.WARNING, block);
    }

    /**
     * The block Flag acts on: the selected block, or else the block it just flagged. Avoiding or hiding a block can
     * push it out of the results, and Flag must still be able to take it to the next step or back.
     */
    private @Nullable String flagTarget() {
        String highlighted = PalettePanel.highlighted();
        if (highlighted != null) return highlighted;
        return notice != null && flagged != null && flagged.equals(noticeBlock) ? flagged : null;
    }

    private void cycleEffort() {
        String block = flagTarget();
        if (block == null) return;
        Effort next = switch (PalettePanel.flags().effort(block)) {
            case null -> Effort.AVOID;
            case AVOID -> Effort.HIDE;
            case HIDE -> null;
        };
        PalettePanel.setEffort(block, next);
        // Selected again if it is still, or once more, among the results.
        PalettePanel.highlight(block);
        flagged = block;
        String name = BlockColorCatalog.name(block);
        if (PalettePanel.flagProblem() != null) {
            notice(PalettePanel.flagProblem(), PanelStyle.WARNING, block);
        } else if (next == Effort.HIDE) {
            notice(PalettePanel.filter().flagsOn() ? "Hid " + name + " · click Flag again to clear it, or turn Flags off to see hidden blocks"
                    : name + " is hidden while flags are on", PanelStyle.WARNING, block);
        } else {
            notice(next == null ? name + " is no longer flagged"
                    : "Avoiding " + name + " · it ranks lower and joins mixes only when nothing else fits", PanelStyle.MUTED, block);
        }
        updateButtons();
    }

    private void useHighlightedAsSource() {
        String block = PalettePanel.highlighted();
        if (block == null) return;
        PalettePanel.chooseSource(block);
        if (PalettePanel.mode() == Mode.HARMONY) return;
        PalettePanel.setMode(Mode.MATCH);
    }

    /** Highlights a block clicked in a wall or strip, and its result if one is shown. */
    private void highlightBlock(String block) {
        PalettePanel.highlight(block);
        if (results != null) results.selectBlock(block);
        updateButtons();
    }

    private void choose(PaletteResult row) {
        if (PalettePanel.mode() == Mode.GRADIENT) PalettePanel.chooseStop(row.block());
        else PalettePanel.chooseSource(row.block());
    }

    /** What Enter or a double click does to a result. */
    private void activate(PaletteResult row) {
        if (row.chooses()) choose(row);
        else if (row.isBlock() && PalettePanel.mode() != Mode.PALETTES) addHighlighted();
    }

    private int highlightedIndex() {
        String key = results == null ? null : results.highlightedKey();
        if (key == null || PalettePanel.mode() != Mode.PALETTES) return -1;
        int colon = key.indexOf(':');
        try {
            int index = Integer.parseInt(key.substring(0, colon));
            return index < PalettePanel.book().current().entries().size() ? index : -1;
        } catch (RuntimeException exception) {
            return -1;
        }
    }

    private void removeHighlighted() {
        int index = highlightedIndex();
        if (index >= 0) PalettePanel.update(book -> book.remove(index));
    }

    private void moveHighlighted(int offset) {
        int index = highlightedIndex();
        if (index < 0) return;
        String block = PalettePanel.book().current().entries().get(index).block();
        if (PalettePanel.update(book -> book.move(index, offset))) {
            int moved = Math.max(0, Math.min(PalettePanel.book().current().entries().size() - 1, index + offset));
            results.setPendingKey(moved + ":" + block);
        }
    }

    private void applyRename() {
        if (nameField == null) return;
        String value = nameField.getValue();
        if (value.equals(PalettePanel.book().current().name())) return;
        PalettePanel.update(book -> book.rename(value));
        nameField.setValue(PalettePanel.book().current().name());
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (nameField != null && nameField.isFocused() && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER)) {
            applyRename();
            return true;
        }
        return false;
    }

    @Override public GuiEventListener initialFocus() {
        if (searchField != null) return searchField;
        return results instanceof GuiEventListener listener ? listener : null;
    }

    // Drawing

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY) {
        Face face = PalettePanel.filter().face();
        if (inputY >= 0) {
            int color = PalettePanel.mode() == Mode.GRADIENT
                    ? PalettePanel.stops().get(PalettePanel.selectedStop()).color(face) : PalettePanel.source().color(face);
            swatch(graphics, innerLeft(), inputY, BUTTON_HEIGHT, BUTTON_HEIGHT, color);
            if (mouseX >= innerLeft() && mouseX < innerLeft() + BUTTON_HEIGHT && mouseY >= inputY && mouseY < inputY + BUTTON_HEIGHT) {
                host.showTooltip(Component.literal(ColorMath.hex(color) + " · " + faceLabel(face).getString()));
            }
        }
        graphics.drawString(font, fit(header, headerRight - innerLeft()), innerLeft(), headerY, headerColor);
        if (previewY >= 0 && gradient != null && !gradient.steps().isEmpty() && textureStrip != null) {
            int steps = gradient.targets().size();
            int left = innerLeft() + (innerWidth() - textureStrip.columns() * stripCell()) / 2;
            int width = textureStrip.columns() * stripCell();
            for (int i = 0; i < steps; i++) {
                int from = left + i * width / steps, to = left + (i + 1) * width / steps;
                graphics.fill(from, previewY, to, previewY + 4, 0xFF000000 | gradient.targets().get(i));
            }
        }
        if (detailsY >= 0) {
            String details = detailsText();
            graphics.drawString(font, fit(details, innerWidth()), innerLeft(), detailsY, PanelStyle.MUTED);
        }
    }

    private int stripCell() {
        int columns = Math.max(1, textureStrip.columns());
        return Math.min(TEXTURE_STRIP, innerWidth() / columns);
    }

    /** One line about the highlighted tile, so tiles need no text of their own. */
    private String detailsText() {
        PaletteResult row = results == null ? null : results.highlighted();
        if (row == null) {
            if (PalettePanel.mode() == Mode.VARIATION) return "Click a block to change its share or swap it";
            return results instanceof ResultTiles grid && !grid.items().isEmpty() ? "Hover a tile for its name · click to select" : "";
        }
        if (!row.isBlock()) return "Ideal color " + ColorMath.hex(row.shown()) + " · the blocks after it are the closest to it";
        return (row.prefix().isEmpty() || !Character.isLetter(row.prefix().charAt(0)) ? "" : row.prefix() + " · ")
                + BlockColorCatalog.name(row.block()) + " · " + info(row);
    }

    static void swatch(GuiGraphics graphics, int x, int y, int width, int height, int rgb) {
        graphics.fill(x, y, x + width, y + height, 0xFF000000);
        graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, 0xFF000000 | rgb);
    }

    private Component describeEntry(BlockWall.Entry entry) {
        return Component.literal(BlockColorCatalog.name(entry.block()) + "\n" + ColorMath.hex(entry.rgb()) + " · " + entry.block());
    }

    /** Hex, distance, notes and, where blocks share names, the ID: the second line of a row. */
    private static String info(PaletteResult row) {
        String hex = ColorMath.hex(row.shown());
        String distance = Double.isNaN(row.deltaE()) ? "" : String.format(Locale.ROOT, " · ΔE %.1f", row.deltaE());
        String share = row.badge().isEmpty() ? "" : " · " + row.badge();
        String notes = traits(row.swatch());
        Effort effort = PalettePanel.flags().effort(row.block());
        if (effort != null) notes = (effort == Effort.HIDE ? "Hidden" : "Avoided") + (notes.isEmpty() ? "" : " · " + notes);
        String id = PalettePanel.mode() == Mode.PALETTES || row.chooses() || !row.block().startsWith(BlockSwatch.VANILLA + ":")
                ? " · " + row.block() : "";
        return hex + distance + share + (notes.isEmpty() ? "" : " · " + notes) + id;
    }

    // Labels

    private static Component modeName(Mode mode) {
        return Component.translatable("observatory_debug.palette.mode." + mode.name().toLowerCase(Locale.ROOT));
    }

    private static Item modeIcon(Mode mode) {
        return switch (mode) {
            case MATCH -> Items.SPYGLASS;
            case GRADIENT -> Items.MAGENTA_DYE;
            case VARIATION -> Items.MOSSY_COBBLESTONE;
            case HARMONY -> Items.NOTE_BLOCK;
            case PALETTES -> Items.CHEST;
        };
    }

    private static String schemeName(Harmony harmony) {
        return Component.translatable("observatory_debug.palette.harmony." + harmony.name().toLowerCase(Locale.ROOT)).getString();
    }

    static Component faceLabel(Face face) {
        return Component.translatable("observatory_debug.palette.face." + face.name().toLowerCase(Locale.ROOT));
    }

    static Component poolLabel(Pool pool) {
        return Component.translatable("observatory_debug.palette.pool." + pool.name().toLowerCase(Locale.ROOT));
    }

    static Component textureLabel(Texture texture) {
        return Component.translatable("observatory_debug.palette.texture." + texture.name().toLowerCase(Locale.ROOT));
    }

    static Component materialLabel(Material material) {
        return Component.translatable("observatory_debug.palette.material." + material.name().toLowerCase(Locale.ROOT));
    }

    static Component lookLabel(Look look) {
        return Component.translatable("observatory_debug.palette.look." + look.name().toLowerCase(Locale.ROOT));
    }

    static Component blocksLabel(int count) {
        return Component.translatable("observatory_debug.palette.mix.blocks.value", count);
    }

    static Component effortLabel(@Nullable Effort effort) {
        return Component.translatable("observatory_debug.palette.effort." + (effort == null ? "none" : effort.name().toLowerCase(Locale.ROOT)));
    }

    static Component spreadLabel(Spread spread) {
        return Component.translatable("observatory_debug.palette.spread." + spread.name().toLowerCase(Locale.ROOT));
    }

    static Component styleLabel(Style style) {
        return Component.translatable("observatory_debug.palette.pattern." + style.name().toLowerCase(Locale.ROOT));
    }

    /** Short notes about a block, such as its biome tint, for the second line of a row. */
    static String traits(@Nullable BlockSwatch swatch) {
        if (swatch == null) return "Not installed";
        var notes = new ArrayList<String>();
        if (swatch.has(Trait.TINTED)) notes.add("Biome tint");
        if (swatch.has(Trait.APPROXIMATE)) notes.add("Approximate");
        if (swatch.has(Trait.FALLS)) notes.add("Falls");
        if (swatch.has(Trait.LIGHT)) notes.add("Light");
        if (swatch.has(Trait.INFESTED)) notes.add("Infested");
        if (!swatch.has(Trait.ITEM)) notes.add("No item");
        else if (!swatch.has(Trait.FULL_BLOCK)) notes.add(swatch.has(Trait.CUBE) ? "See-through" : "Partial");
        return String.join(" · ", notes);
    }

    // Results

    /** The results as a list or as tiles; either keeps its selection by key across refreshes. */
    private interface Results {
        void update(List<PaletteResult> rows);

        @Nullable String highlightedKey();

        @Nullable PaletteResult highlighted();

        /** Selects this key after the next update, for example a palette entry that just moved. */
        void setPendingKey(String key);

        /** Selects the first result for {@code block}, without reporting a choice. */
        void selectBlock(String block);
    }

    /** After the view kept what it could by key: fall back to the highlighted block, then report. */
    private static void syncHighlight(List<PaletteResult> rows, @Nullable PaletteResult selected,
            java.util.function.Consumer<String> select) {
        if (selected == null && PalettePanel.highlighted() != null && PalettePanel.mode() != Mode.PALETTES) {
            for (PaletteResult row : rows) {
                if (row.block().equals(PalettePanel.highlighted()) && !row.chooses()) {
                    select.accept(row.key());
                    return;
                }
            }
        }
        if (selected == null) PalettePanel.highlight(null);
    }

    private final class ResultTiles extends TileGrid<PaletteResult> implements Results {
        private String pendingKey;

        ResultTiles(int y, int height, int tile) {
            super(font, innerLeft(), y, innerWidth(), height, tile, PaletteResult::key, null, PaletteSection.this::describe);
            startsLine(row -> !row.isBlock());
            onSelect(row -> {
                PalettePanel.highlight(row == null || !row.isBlock() || row.chooses() ? null : row.block());
                if (row != null && row.chooses()) choose(row);
                updateButtons();
            });
            onActivate(PaletteSection.this::activate);
            tooltips(host::showTooltip);
            emptyText(() -> emptyMessage);
        }

        @Override public void update(List<PaletteResult> rows) {
            setItems(rows);
            if (pendingKey != null) {
                select(pendingKey);
                pendingKey = null;
            }
            syncHighlight(rows, selected(), this::select);
            if (selected() != null && selected().isBlock() && !selected().chooses()) PalettePanel.highlight(selected().block());
        }

        @Override public @Nullable String highlightedKey() {
            Object key = selectedKey();
            return key == null ? null : key.toString();
        }

        @Override public @Nullable PaletteResult highlighted() { return selected(); }

        @Override public void setPendingKey(String key) { pendingKey = key; }

        @Override public void selectBlock(String block) {
            for (PaletteResult row : items()) {
                if (row.block().equals(block)) {
                    select(row.key());
                    return;
                }
            }
        }

        @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
            if (selected() != null && PalettePanel.mode() == Mode.PALETTES
                    && (key == GLFW.GLFW_KEY_DELETE || key == GLFW.GLFW_KEY_BACKSPACE)) {
                removeHighlighted();
                return true;
            }
            return super.keyPressed(key, scanCode, modifiers);
        }

        @Override protected void paint(GuiGraphics graphics, PaletteResult row, int x, int y, int size, boolean hovered) {
            paintTile(graphics, row, x, y, size);
        }
    }

    private Component describe(PaletteResult row) {
        if (!row.isBlock()) return Component.literal("Ideal color " + ColorMath.hex(row.shown()));
        String action = row.chooses() ? PalettePanel.mode() == Mode.GRADIENT
                ? "\nClick to use for stop " + (PalettePanel.selectedStop() + 1) : "\nClick to use its color" : "";
        return Component.literal(BlockColorCatalog.name(row.block()) + "\n" + info(row) + action);
    }

    private void paintTile(GuiGraphics graphics, PaletteResult row, int x, int y, int size) {
        Face face = PalettePanel.filter().face();
        if (!row.isBlock()) {
            swatch(graphics, x, y, size, size, row.shown());
            return;
        }
        BlockTiles.draw(graphics, row.block(), face, row.shown(), x, y, size, row.tintScale());
        if (row.target() >= 0) {
            graphics.fill(x, y + size - 4, x + size, y + size, 0xFF000000);
            graphics.fill(x, y + size - 3, x + size, y + size, 0xFF000000 | row.target());
        }
        if (PalettePanel.mode() != Mode.PALETTES && PalettePanel.book().current().contains(row.block())) {
            graphics.fill(x + size - 6, y, x + size, y + 6, 0xFF000000);
            graphics.fill(x + size - 5, y + 1, x + size - 1, y + 5, 0xFF000000 | PanelStyle.ACCENT);
        }
        Effort effort = PalettePanel.flags().effort(row.block());
        if (effort != null) {
            graphics.fill(x, y, x + 6, y + 6, 0xFF000000);
            graphics.fill(x + 1, y + 1, x + 5, y + 5, 0xFF000000 | (effort == Effort.HIDE ? HIDE_MARK : AVOID_MARK));
        }
        if (!row.badge().isEmpty()) {
            graphics.pose().pushPose();
            graphics.pose().translate(0, 0, 200);
            int width = font.width(row.badge());
            graphics.fill(x + size - width - 1, y + size - 9, x + size, y + size, 0xA0000000);
            graphics.drawString(font, row.badge(), x + size - width, y + size - 8, PanelStyle.WHITE, false);
            graphics.pose().popPose();
        }
    }

    private final class SwatchList extends RowList<SwatchRow> implements Results {
        private String pendingKey;
        private String highlightedKey;

        SwatchList(int y, int height) { super(minecraft(), innerLeft(), y, innerWidth(), height); }

        @Override protected Object keyOf(SwatchRow row) { return row.data.key(); }

        @Override protected void onChosen(SwatchRow row) {
            PalettePanel.highlight(row == null || !row.data.isBlock() ? null : row.data.block());
            highlightedKey = row == null ? null : row.data.key();
            updateButtons();
        }

        @Override public @Nullable String highlightedKey() { return highlightedKey; }

        @Override public @Nullable PaletteResult highlighted() { return getSelected() == null ? null : getSelected().data; }

        @Override public void setPendingKey(String key) { pendingKey = key; }

        @Override public void selectBlock(String block) {
            for (SwatchRow row : children()) {
                if (row.data.block().equals(block)) {
                    showSelected(row.data.key());
                    highlightedKey = row.data.key();
                    ensureVisible(row);
                    return;
                }
            }
        }

        @Override public void update(List<PaletteResult> rows) {
            reconcile(rows, PaletteResult::key, SwatchRow::new, (row, data) -> row.data = data);
            String keep = pendingKey != null ? pendingKey : highlightedKey;
            pendingKey = null;
            showSelected(keep);
            syncHighlight(rows, highlighted(), key -> showSelected(key));
            highlightedKey = getSelected() == null ? null : getSelected().data.key();
            clampScrollAmount();
        }

        void choose(SwatchRow row) {
            PaletteSection.this.choose(row.data);
            setScrollAmount(0);
        }

        @Override protected void renderDecorations(GuiGraphics graphics, int mouseX, int mouseY) {
            if (!children().isEmpty()) return;
            int y = getY() + 8;
            int center = getX() + getWidth() / 2;
            for (FormattedCharSequence line : font.split(Component.literal(emptyMessage), getWidth() - 12)) {
                if (y + 9 > getBottom()) return;
                graphics.drawCenteredString(font, line, center, y, PanelStyle.MUTED);
                y += 11;
            }
        }

        @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
            SwatchRow selected = getSelected();
            if (selected != null && (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER || key == GLFW.GLFW_KEY_SPACE)) {
                activate(selected.data);
                return true;
            }
            if (selected != null && PalettePanel.mode() == Mode.PALETTES
                    && (key == GLFW.GLFW_KEY_DELETE || key == GLFW.GLFW_KEY_BACKSPACE)) {
                removeHighlighted();
                return true;
            }
            return super.keyPressed(key, scanCode, modifiers);
        }
    }

    private final class SwatchRow extends ObjectSelectionList.Entry<SwatchRow> {
        private PaletteResult data;
        private long lastClick = -1;
        private final FittedText fittedName = new FittedText();
        private final FittedText fittedInfo = new FittedText();

        SwatchRow(PaletteResult data) { this.data = data; }

        private String name() { return BlockColorCatalog.name(data.block()); }

        @Override public Component getNarration() {
            return Component.literal(data.prefix() + " " + name() + ", " + info(data));
        }

        @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button != 0) return false;
            var list = (SwatchList) PaletteSection.this.results;
            long now = Util.getMillis();
            boolean twice = list.getSelected() == this && lastClick >= 0 && now - lastClick < 325;
            lastClick = now;
            list.setSelected(this);
            if (data.chooses()) list.choose(this);
            else if (twice && PalettePanel.mode() != Mode.PALETTES) addHighlighted();
            return true;
        }

        @Override public void render(GuiGraphics graphics, int index, int y, int x, int width, int height,
                int mouseX, int mouseY, boolean hovered, float partialTick) {
            var list = (SwatchList) PaletteSection.this.results;
            if (hovered && list.getSelected() != this) graphics.fill(x, y, x + width - 3, y + height, 0x32FFFFFF);
            int left = x + 1;
            if (!data.prefix().isEmpty()) {
                graphics.drawString(font, data.prefix(), left, y + 8, PanelStyle.MUTED);
                left += Math.max(font.width("00."), font.width(data.prefix())) + 2;
            }
            if (data.target() >= 0) {
                swatch(graphics, left, y + 2, 6, height - 4, data.target());
                left += 8;
            }
            BlockTiles.draw(graphics, data.block(), PalettePanel.filter().face(), data.shown(), left, y + 2, height - 4, data.tintScale());
            left += height - 1;
            boolean present = PalettePanel.mode() != Mode.PALETTES && PalettePanel.book().current().contains(data.block());
            int right = x + width - 6;
            if (present) {
                String mark = "In palette";
                graphics.drawString(font, mark, right - font.width(mark), y + 2, PanelStyle.ACCENT);
                right -= font.width(mark) + 6;
            }
            graphics.drawString(font, fittedName.fit(font, name(), right - left), left, y + 2, PanelStyle.WHITE);
            graphics.drawString(font, fittedInfo.fit(font, info(data), x + width - 6 - left), left, y + 13, PanelStyle.MUTED);
            if (hovered && mouseX >= x + 1 && mouseX < left && data.target() >= 0) {
                host.showTooltip(Component.literal("Ideal " + ColorMath.hex(data.target()) + " · block " + ColorMath.hex(data.shown())));
            }
        }
    }

    /** Small color buttons for the gradient stops; the selected one is outlined. */
    private final class StopChip extends AbstractButton {
        private final int index;

        StopChip(int x, int y, int index) {
            super(x, y, CHIP_WIDTH, BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.stop", index + 1));
            this.index = index;
            setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.stop.tooltip", index + 1,
                    PalettePanel.stops().get(index).label())));
        }

        @Override public void onPress() { PalettePanel.selectStop(index); }

        @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            int color = PalettePanel.stops().get(index).color(PalettePanel.filter().face());
            boolean selected = PalettePanel.selectedStop() == index;
            int frame = selected ? 0xFFFFFFFF : isHoveredOrFocused() ? 0xFFB8B8B8 : 0xFF000000;
            graphics.fill(getX(), getY(), getRight(), getBottom(), frame);
            graphics.fill(getX() + 2, getY() + 2, getRight() - 2, getBottom() - 2, 0xFF000000 | color);
            if (selected) graphics.fill(getX() + 2, getBottom() - 3, getRight() - 2, getBottom() - 2, 0xFF000000 | PanelStyle.ACCENT);
        }

        @Override protected void updateWidgetNarration(NarrationElementOutput output) { defaultButtonNarrationText(output); }
    }

    private final class StepsSlider extends AbstractSliderButton {
        StepsSlider(int x, int y, int width) {
            super(x, y, width, BUTTON_HEIGHT, Component.empty(), 0);
            sync();
            setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.steps.tooltip")));
        }

        private int minimum() { return PalettePanel.stops().size(); }

        void sync() {
            int range = Gradients.MAX_STEPS - minimum();
            value = range <= 0 ? 0 : (PalettePanel.steps() - minimum()) / (double) range;
            updateMessage();
        }

        @Override protected void updateMessage() {
            setMessage(Component.translatable("observatory_debug.palette.steps", PalettePanel.steps()));
        }

        @Override protected void applyValue() {
            PalettePanel.setSteps(minimum() + (int) Math.round(value * (Gradients.MAX_STEPS - minimum())));
            updateMessage();
        }
    }

    /** The active palette as a row of textures; clicking one uses it as the source or the selected stop. */
    private final class PaletteStrip extends AbstractWidget {
        PaletteStrip(int x, int y, int width) { super(x, y, width, STRIP_HEIGHT, Component.empty()); }

        private int labelWidth(String label) { return font.width(label) + 6; }

        private String label() {
            var palette = PalettePanel.book().current();
            return palette.name() + " (" + palette.entries().size() + ")";
        }

        @Override protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            graphics.fill(getX(), getY(), getRight(), getBottom(), 0x60000000);
            String label = fit(label(), getWidth() / 3);
            graphics.drawString(font, label, getX() + 3, getY() + 5, PanelStyle.MUTED);
            var entries = PalettePanel.book().current().entries();
            int x = getX() + labelWidth(label);
            int fits = Math.max(0, (getRight() - x - 22) / 18);
            Face face = PalettePanel.filter().face();
            String hovered = null;
            try (var batch = new BlockTiles.Batch(graphics)) {
                for (int i = 0; i < entries.size() && i < fits; i++) {
                    var entry = entries.get(i);
                    float[] scale = BlockColorCatalog.index().find(entry.block())
                            .filter(swatch -> swatch.has(Trait.TINTED))
                            .map(swatch -> BlockTiles.tintScale(entry.rgb(), swatch.color(face))).orElse(null);
                    batch.add(entry.block(), face, entry.rgb(), x, getY() + 1, 16, scale);
                    if (mouseX >= x && mouseX < x + 16 && mouseY >= getY() && mouseY < getBottom()) {
                        hovered = BlockColorCatalog.name(entry.block()) + " · " + ColorMath.hex(entry.rgb())
                                + (PalettePanel.mode() == Mode.PALETTES ? "" : PalettePanel.mode() == Mode.GRADIENT
                                        ? " · click to use for stop " + (PalettePanel.selectedStop() + 1) : " · click to use its color");
                    }
                    x += 18;
                }
            }
            if (hovered != null) host.showTooltip(Component.literal(hovered));
            if (entries.size() > fits) graphics.drawString(font, "+" + (entries.size() - fits), x + 2, getY() + 5, PanelStyle.MUTED);
            if (entries.isEmpty()) graphics.drawString(font, "Add blocks with Add to palette", x, getY() + 5, PanelStyle.MUTED);
        }

        @Override public void onClick(double mouseX, double mouseY) {
            var entries = PalettePanel.book().current().entries();
            int index = (int) ((mouseX - getX() - labelWidth(fit(label(), getWidth() / 3))) / 18);
            if (mouseX < getX() + labelWidth(fit(label(), getWidth() / 3)) || index < 0 || index >= entries.size()) return;
            String block = entries.get(index).block();
            switch (PalettePanel.mode()) {
                case GRADIENT -> PalettePanel.chooseStop(block);
                case PALETTES -> {
                    if (results != null) results.setPendingKey(index + ":" + block);
                    refreshResults();
                }
                default -> PalettePanel.chooseSource(block);
            }
        }

        @Override protected void updateWidgetNarration(NarrationElementOutput output) {
            output.add(NarratedElementType.TITLE, Component.literal(label()));
        }
    }

    @Override public String toString() { return "PaletteSection[" + Objects.toString(PalettePanel.mode()) + "]"; }
}
