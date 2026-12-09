package dev.observatory.client;

import dev.observatory.api.ObservatoryPalette.CopyFormat;
import dev.observatory.api.ObservatoryPalette.Mode;
import dev.observatory.api.ObservatoryPalette.Phase;
import dev.observatory.client.gui.Availability;
import dev.observatory.client.gui.ConfirmButton;
import dev.observatory.client.gui.FittedText;
import dev.observatory.client.gui.IconButton;
import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.gui.RowList;
import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.BlockSwatch.Face;
import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.ColorChoice;
import dev.observatory.palette.ColorMath;
import dev.observatory.palette.Gradients;
import dev.observatory.palette.Harmony;
import dev.observatory.palette.PaletteBook;
import dev.observatory.palette.SwatchFilter;
import dev.observatory.palette.SwatchFilter.Pool;
import dev.observatory.palette.SwatchFilter.Texture;
import dev.observatory.palette.SwatchIndex;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/**
 * Palette: find blocks by color, build gradients and color schemes from blocks, and keep named
 * palettes. Reads only the client's own block textures; see {@link BlockColorCatalog}.
 */
final class PaletteSection extends AbstractSection {
    private static final int RESULT_LIMIT = 40;
    private static final int NAME_LIMIT = 60;
    private static final int HARMONY_CHOICES = 3;
    private static final int STRIP_HEIGHT = 18;
    private static final int CHIP_WIDTH = 22;
    private static final Component PICK = Component.translatable("observatory_debug.palette.pick");
    private static final Tooltip PICK_HELP = Tooltip.create(Component.translatable("observatory_debug.palette.pick.tooltip"));
    private static final Tooltip ADD_HELP = Tooltip.create(Component.translatable("observatory_debug.palette.add.tooltip"));
    private static final Tooltip SOURCE_HELP = Tooltip.create(Component.translatable("observatory_debug.palette.use_source.tooltip"));
    private static final Tooltip SEARCH_HELP = Tooltip.create(Component.translatable("observatory_debug.palette.search.tooltip"));
    private static final Component NO_ROW = Component.translatable("observatory_debug.palette.reason.no_row");
    private static final Component NOT_READY = Component.translatable("observatory_debug.palette.reason.not_ready");

    private EditBox searchField;
    private EditBox nameField;
    private SwatchList list;
    private Button addButton;
    private Button secondButton;
    private Button removeButton, upButton, downButton, copyHexButton, copyIdsButton;
    private ConfirmButton deleteButton;
    private Button addStopButton, removeStopButton;
    private StepsSlider stepsSlider;
    private final Map<String, ItemStack> icons = new HashMap<>();
    private int inputY = -1, headerY, previewY = -1, stripY = -1;
    private Layout layoutShown;
    private int shownRevision = -1;
    private SwatchIndex shownIndex;
    private Phase shownPhase;
    private String header = "";
    private int headerColor = PanelStyle.MUTED;
    private String emptyMessage = "";
    private Gradients.Result gradient;

    PaletteSection(PanelHost host, PanelLayout layout) { super(host, layout); }

    // Layout

    @Override public void init() {
        BlockColorCatalog.request();
        layoutShown = Layout.current();
        Mode mode = PalettePanel.mode();
        int y = contentTop();
        addModeButtons(y);
        y += BUTTON_HEIGHT + GAP;
        switch (mode) {
            case MATCH -> {
                addInputRow(y);
                y += BUTTON_HEIGHT + GAP;
            }
            case HARMONY -> {
                addInputRow(y);
                y += BUTTON_HEIGHT + GAP;
                addSchemeButtons(y);
                y += BUTTON_HEIGHT + GAP;
            }
            case GRADIENT -> {
                addStopRow(y);
                y += BUTTON_HEIGHT + GAP;
                addInputRow(y);
                y += BUTTON_HEIGHT + GAP;
            }
            case PALETTES -> {
                addPaletteRow(y);
                y += BUTTON_HEIGHT + GAP;
            }
        }
        headerY = y;
        int listTop = y + 12;
        if (mode == Mode.GRADIENT) {
            previewY = y + 11;
            listTop = previewY + 14;
        }
        boolean filters = mode != Mode.PALETTES;
        int bottom = footer() - 4;
        int filterRow = BUTTON_HEIGHT + 4;
        // Show the palette strip whenever it leaves room for at least two rows of results.
        boolean strip = bottom - STRIP_HEIGHT - 4 - (filters ? filterRow : 0) - listTop >= 2 * RowList.ROW_HEIGHT;
        if (strip) {
            stripY = bottom - STRIP_HEIGHT;
            bottom = stripY - 4;
        }
        if (filters) {
            addFilterRow(bottom - BUTTON_HEIGHT);
            bottom -= filterRow;
        }
        list = host.place(new SwatchList(listTop, bottom - listTop));
        if (strip) host.place(new PaletteStrip(innerLeft(), stripY, innerWidth()));
        addFooter(mode);
        refreshResults();
    }

    private void addModeButtons(int y) {
        Mode[] modes = Mode.values();
        int width = (innerWidth() - (modes.length - 1) * GAP) / modes.length;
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
        int width = (innerWidth() - 3 * GAP) / 4;
        int x = innerLeft();
        SwatchFilter filter = PalettePanel.filter();
        host.place(CycleButton.<Face>builder(PaletteSection::faceLabel).withValues(Face.values()).displayOnlyValue()
                .withInitialValue(filter.face())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.face.tooltip")))
                .create(x, y, width, BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.face"),
                        (button, value) -> PalettePanel.setFilter(PalettePanel.filter().withFace(value))));
        x += width + GAP;
        host.place(CycleButton.<Pool>builder(PaletteSection::poolLabel).withValues(Pool.values()).displayOnlyValue()
                .withInitialValue(filter.pool())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.pool."
                        + value.name().toLowerCase(Locale.ROOT) + ".tooltip")))
                .create(x, y, width, BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.pool"),
                        (button, value) -> PalettePanel.setFilter(PalettePanel.filter().withPool(value))));
        x += width + GAP;
        host.place(CycleButton.<Texture>builder(PaletteSection::textureLabel).withValues(Texture.values()).displayOnlyValue()
                .withInitialValue(filter.texture())
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.texture.tooltip")))
                .create(x, y, width, BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.texture"),
                        (button, value) -> PalettePanel.setFilter(PalettePanel.filter().withTexture(value))));
        x += width + GAP;
        host.place(CycleButton.booleanBuilder(Component.translatable("observatory_debug.palette.mods.vanilla"),
                        Component.translatable("observatory_debug.palette.mods.all")).displayOnlyValue()
                .withInitialValue("minecraft".equals(filter.namespace()))
                .withTooltip(value -> Tooltip.create(Component.translatable("observatory_debug.palette.mods.tooltip")))
                .create(x, y, innerRight() - x, BUTTON_HEIGHT, Component.translatable("observatory_debug.palette.mods"),
                        (button, value) -> PalettePanel.setFilter(PalettePanel.filter().withNamespace(value ? "minecraft" : null))));
    }

    private void addFooter(Mode mode) {
        int right = innerRight() - 72 - GAP;
        int x = innerLeft();
        if (mode == Mode.PALETTES) {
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
            int copyWidth = Math.min((right - x - GAP) / 2, Math.max(font.width(copyHex), font.width(copyIds)) + 12);
            copyHexButton = host.place(Button.builder(copyHex, b -> PalettePanel.copy(CopyFormat.HEX))
                    .bounds(x, footer(), copyWidth, BUTTON_HEIGHT).build());
            copyHexButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.copy.hex.tooltip")));
            copyIdsButton = host.place(Button.builder(copyIds, b -> PalettePanel.copy(CopyFormat.IDS))
                    .bounds(x + copyWidth + GAP, footer(), copyWidth, BUTTON_HEIGHT).build());
            copyIdsButton.setTooltip(Tooltip.create(Component.translatable("observatory_debug.palette.copy.ids.tooltip")));
            return;
        }
        Component add = Component.translatable("observatory_debug.palette.add");
        Component second = Component.translatable(mode == Mode.GRADIENT
                ? "observatory_debug.palette.add_all" : "observatory_debug.palette.use_source");
        int width = Math.min((right - x - GAP) / 2, Math.max(font.width(add), font.width(second)) + 16);
        addButton = host.place(Button.builder(add, b -> addHighlighted()).bounds(x, footer(), width, BUTTON_HEIGHT).build());
        secondButton = host.place(Button.builder(second, b -> {
            if (PalettePanel.mode() == Mode.GRADIENT) addAllSteps();
            else useHighlightedAsSource();
        }).bounds(x + width + GAP, footer(), width, BUTTON_HEIGHT).build());
    }

    // Updates

    /** The panel state that decides which widgets exist; a change rebuilds the tab. */
    private record Layout(Mode mode, Harmony harmony, int stops, int selectedStop, int palette, int palettes) {
        static Layout current() {
            Mode mode = PalettePanel.mode();
            var book = PalettePanel.book();
            return new Layout(mode, mode == Mode.HARMONY ? PalettePanel.harmony() : null,
                    mode == Mode.GRADIENT ? PalettePanel.stops().size() : 0,
                    mode == Mode.GRADIENT ? PalettePanel.selectedStop() : 0,
                    mode == Mode.PALETTES ? book.active() : 0, mode == Mode.PALETTES ? book.palettes().size() : 0);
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
        var rows = new ArrayList<RowData>();
        Face face = PalettePanel.filter().face();
        switch (PalettePanel.mode()) {
            case MATCH -> {
                if (PalettePanel.searchingNames()) nameRows(rows, PalettePanel.query());
                else {
                    ColorChoice source = PalettePanel.source();
                    Set<String> excluded = source.block() == null ? Set.of() : Set.of(source.block());
                    for (var match : index.nearest(source.color(face), PalettePanel.filter(), RESULT_LIMIT, excluded)) {
                        rows.add(RowData.match(match.swatch().block(), match.swatch(), match.shownColor(), match.deltaE(), -1, ""));
                    }
                }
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
                    rows.add(new RowData(i + ":" + entry.block(), entry.block(), swatch, entry.rgb(), Double.NaN, -1, (i + 1) + ".", false));
                }
            }
        }
        list.update(rows);
        updateHeader();
        updateButtons();
    }

    private void nameRows(List<RowData> rows, String query) {
        for (BlockSwatch swatch : BlockColorCatalog.search(query, NAME_LIMIT)) {
            rows.add(new RowData("name:" + swatch.block(), swatch.block(), swatch,
                    swatch.color(PalettePanel.filter().face()), Double.NaN, -1, "", true));
        }
    }

    private void harmonyRows(List<RowData> rows, SwatchIndex index, Face face) {
        ColorChoice source = PalettePanel.source();
        List<Integer> colors = PalettePanel.harmony().colors(source.color(face));
        Set<String> excluded = source.block() == null ? Set.of() : Set.of(source.block());
        // Index 0 is the base color itself, which Match already covers.
        for (int group = 1; group < colors.size(); group++) {
            int target = colors.get(group);
            for (var match : index.nearest(target, PalettePanel.filter(), HARMONY_CHOICES, excluded)) {
                rows.add(RowData.match(group + ":" + match.swatch().block(), match.swatch(), match.shownColor(),
                        match.deltaE(), target, ""));
            }
        }
    }

    private void gradientRows(List<RowData> rows, SwatchIndex index, Face face) {
        var stops = PalettePanel.stops().stream().map(stop -> stop.color(face)).toList();
        gradient = Gradients.match(index, stops, PalettePanel.steps(), PalettePanel.filter(), PalettePanel.eachOnce());
        for (int i = 0; i < gradient.steps().size(); i++) {
            var match = gradient.steps().get(i);
            rows.add(RowData.match(i + ":" + match.swatch().block(), match.swatch(), match.shownColor(), match.deltaE(),
                    gradient.targets().get(i), (i + 1) + "."));
        }
    }

    private void updateHeader() {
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
            case MATCH, HARMONY -> {
                if (PalettePanel.searchingNames()) {
                    header = "Blocks named “" + PalettePanel.query().strip() + "” · click one to use its color";
                    emptyMessage = "No block name or ID contains that text. A color needs # and 3 or 6 hex digits.";
                } else {
                    ColorChoice source = PalettePanel.source();
                    String color = ColorMath.hex(source.color(face));
                    if (mode == Mode.MATCH) header = "Closest to " + source.label() + (source.swatch() == null ? "" : " " + color);
                    else {
                        header = schemeName(PalettePanel.harmony()) + " of " + source.label() + (source.swatch() == null ? "" : " " + color);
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
                    header = PalettePanel.steps() + " steps through " + PalettePanel.stops().size() + " stops · top bar ideal, lower bar blocks";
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
                emptyMessage = "Empty. Add blocks from Match, Gradient or Harmony.";
            }
        }
    }

    private void updateButtons() {
        boolean ready = BlockColorCatalog.status().phase() == Phase.READY;
        String highlighted = PalettePanel.highlighted();
        PaletteBook book = PalettePanel.book();
        if (addButton != null) {
            Component reason = !ready ? NOT_READY : highlighted == null ? NO_ROW
                    : book.current().contains(highlighted) ? Component.translatable("observatory_debug.palette.reason.present", book.current().name())
                    : book.current().full() ? Component.translatable("observatory_debug.palette.reason.full", book.current().name())
                    : null;
            Availability.apply(addButton, reason, ADD_HELP);
        }
        if (secondButton != null) {
            if (PalettePanel.mode() == Mode.GRADIENT) {
                boolean any = gradient != null && !gradient.steps().isEmpty();
                Availability.apply(secondButton, !ready ? NOT_READY : !any ? NO_ROW
                        : book.current().full() ? Component.translatable("observatory_debug.palette.reason.full", book.current().name())
                        : null, Tooltip.create(Component.translatable("observatory_debug.palette.add_all.tooltip")));
            } else {
                Availability.apply(secondButton, !ready ? NOT_READY : highlighted == null ? NO_ROW : null, SOURCE_HELP);
            }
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

    private void useHighlightedAsSource() {
        String block = PalettePanel.highlighted();
        if (block == null) return;
        PalettePanel.chooseSource(block);
        if (PalettePanel.mode() == Mode.HARMONY) return;
        PalettePanel.setMode(Mode.MATCH);
    }

    private int highlightedIndex() {
        String key = list == null ? null : list.highlightedKey();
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
            list.pendingKey = moved + ":" + block;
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

    @Override public GuiEventListener initialFocus() { return searchField != null ? searchField : list; }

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
        graphics.drawString(font, fit(header, innerWidth()), innerLeft(), headerY, headerColor);
        if (previewY >= 0 && gradient != null && !gradient.steps().isEmpty()) {
            int steps = gradient.targets().size();
            for (int i = 0; i < steps; i++) {
                int left = innerLeft() + i * innerWidth() / steps, right = innerLeft() + (i + 1) * innerWidth() / steps;
                graphics.fill(left, previewY, right, previewY + 5, 0xFF000000 | gradient.targets().get(i));
                graphics.fill(left, previewY + 6, right, previewY + 11, 0xFF000000 | gradient.steps().get(i).shownColor());
            }
            graphics.renderOutline(innerLeft() - 1, previewY - 1, innerWidth() + 2, 13, 0xFF000000);
        }
    }

    static void swatch(GuiGraphics graphics, int x, int y, int width, int height, int rgb) {
        graphics.fill(x, y, x + width, y + height, 0xFF000000);
        graphics.fill(x + 1, y + 1, x + width - 1, y + height - 1, 0xFF000000 | rgb);
    }

    private ItemStack icon(String block) {
        return icons.computeIfAbsent(block, id -> {
            ResourceLocation location = ResourceLocation.tryParse(id);
            Item item = location == null ? Items.AIR
                    : BuiltInRegistries.BLOCK.getOptional(location).map(found -> found.asItem()).orElse(Items.AIR);
            return item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item);
        });
    }

    // Labels

    private static Component modeName(Mode mode) {
        return Component.translatable("observatory_debug.palette.mode." + mode.name().toLowerCase(Locale.ROOT));
    }

    private static Item modeIcon(Mode mode) {
        return switch (mode) {
            case MATCH -> Items.SPYGLASS;
            case GRADIENT -> Items.MAGENTA_DYE;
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

    /** Short notes about a block, such as its biome tint, for the second line of a row. */
    static String traits(BlockSwatch swatch) {
        if (swatch == null) return "Not installed";
        var notes = new ArrayList<String>();
        if (swatch.has(Trait.TINTED)) notes.add("Biome tint");
        if (swatch.has(Trait.APPROXIMATE)) notes.add("Approximate");
        if (swatch.has(Trait.FALLS)) notes.add("Falls");
        if (swatch.has(Trait.LIGHT)) notes.add("Light");
        if (!swatch.has(Trait.ITEM)) notes.add("No item");
        else if (!swatch.has(Trait.FULL_BLOCK)) notes.add(swatch.has(Trait.CUBE) ? "See-through" : "Partial");
        return String.join(" · ", notes);
    }

    // Rows

    /**
     * One row of results.
     *
     * @param target the ideal color this block stands for, or -1 for none
     * @param chooses true when a click chooses the block as the source or stop, as in a name search
     */
    private record RowData(String key, String block, BlockSwatch swatch, int shown, double deltaE, int target,
            String prefix, boolean chooses) {
        static RowData match(String key, BlockSwatch swatch, int shown, double deltaE, int target, String prefix) {
            return new RowData(key, swatch.block(), swatch, shown, deltaE, target, prefix, false);
        }
    }

    private final class SwatchList extends RowList<SwatchRow> {
        private String pendingKey;

        SwatchList(int y, int height) { super(minecraft(), innerLeft(), y, innerWidth(), height); }

        @Override protected Object keyOf(SwatchRow row) { return row.data.key(); }

        @Override protected void onChosen(SwatchRow row) {
            PalettePanel.highlight(row == null ? null : row.data.block());
            highlightedKey = row == null ? null : row.data.key();
            updateButtons();
        }

        private String highlightedKey;

        String highlightedKey() { return highlightedKey; }

        void update(List<RowData> rows) {
            reconcile(rows, RowData::key, SwatchRow::new, (row, data) -> row.data = data);
            String keep = pendingKey != null ? pendingKey : highlightedKey;
            pendingKey = null;
            showSelected(keep);
            highlightedKey = getSelected() == null ? null : getSelected().data.key();
            if (getSelected() == null && PalettePanel.highlighted() != null && PalettePanel.mode() != Mode.PALETTES) {
                for (SwatchRow row : children()) {
                    if (row.data.block().equals(PalettePanel.highlighted()) && !row.data.chooses()) {
                        showSelected(row.data.key());
                        highlightedKey = row.data.key();
                        break;
                    }
                }
            }
            if (getSelected() == null) PalettePanel.highlight(null);
            clampScrollAmount();
        }

        void choose(SwatchRow row) {
            String block = row.data.block();
            if (PalettePanel.mode() == Mode.GRADIENT) PalettePanel.chooseStop(block);
            else PalettePanel.chooseSource(block);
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
                if (selected.data.chooses()) choose(selected);
                else if (PalettePanel.mode() != Mode.PALETTES) addHighlighted();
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
        private RowData data;
        private long lastClick = -1;
        private final FittedText fittedName = new FittedText();
        private final FittedText fittedInfo = new FittedText();

        SwatchRow(RowData data) { this.data = data; }

        private String name() { return BlockColorCatalog.name(data.block()); }

        private String info() {
            String hex = ColorMath.hex(data.shown());
            String distance = Double.isNaN(data.deltaE()) ? "" : String.format(Locale.ROOT, " · ΔE %.1f", data.deltaE());
            String notes = traits(data.swatch());
            String id = PalettePanel.mode() == Mode.PALETTES || data.chooses() ? " · " + data.block() : "";
            return hex + distance + (notes.isEmpty() ? "" : " · " + notes) + id;
        }

        @Override public Component getNarration() {
            return Component.literal(data.prefix() + " " + name() + ", " + info());
        }

        @Override public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button != 0) return false;
            long now = Util.getMillis();
            boolean twice = PaletteSection.this.list.getSelected() == this && lastClick >= 0 && now - lastClick < 325;
            lastClick = now;
            PaletteSection.this.list.setSelected(this);
            if (data.chooses()) PaletteSection.this.list.choose(this);
            else if (twice && PalettePanel.mode() != Mode.PALETTES) addHighlighted();
            return true;
        }

        @Override public void render(GuiGraphics graphics, int index, int y, int x, int width, int height,
                int mouseX, int mouseY, boolean hovered, float partialTick) {
            if (hovered && PaletteSection.this.list.getSelected() != this) graphics.fill(x, y, x + width - 3, y + height, 0x32FFFFFF);
            int left = x + 1;
            if (!data.prefix().isEmpty()) {
                graphics.drawString(font, data.prefix(), left, y + 8, PanelStyle.MUTED);
                left += font.width("00.") + 2;
            }
            if (data.target() >= 0) {
                swatch(graphics, left, y + 2, 8, height - 4, data.target());
                left += 10;
            }
            swatch(graphics, left, y + 2, 6, height - 4, data.shown());
            left += 8;
            ItemStack stack = icon(data.block());
            if (!stack.isEmpty()) graphics.renderItem(stack, left, y + 3);
            left += 19;
            boolean present = PalettePanel.mode() != Mode.PALETTES && PalettePanel.book().current().contains(data.block());
            int right = x + width - 6;
            if (present) {
                String mark = "In palette";
                graphics.drawString(font, mark, right - font.width(mark), y + 2, PanelStyle.ACCENT);
                right -= font.width(mark) + 6;
            }
            graphics.drawString(font, fittedName.fit(font, name(), right - left), left, y + 2, PanelStyle.WHITE);
            graphics.drawString(font, fittedInfo.fit(font, info(), x + width - 6 - left), left, y + 13, PanelStyle.MUTED);
            if (hovered && mouseX >= x + 1 && mouseX < left - 19 && data.target() >= 0) {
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

    /** The active palette as a row of icons; clicking one uses it as the source or the selected stop. */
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
            for (int i = 0; i < entries.size() && i < fits; i++) {
                var entry = entries.get(i);
                swatch(graphics, x, getY() + 15, 16, 3, entry.rgb());
                ItemStack stack = icon(entry.block());
                if (stack.isEmpty()) swatch(graphics, x, getY() + 1, 16, 14, entry.rgb());
                else graphics.renderItem(stack, x, getY() + 0);
                if (mouseX >= x && mouseX < x + 16 && mouseY >= getY() && mouseY < getBottom()) {
                    host.showTooltip(Component.literal(BlockColorCatalog.name(entry.block()) + " · " + ColorMath.hex(entry.rgb())
                            + (PalettePanel.mode() == Mode.PALETTES ? "" : PalettePanel.mode() == Mode.GRADIENT
                                    ? " · click to use for stop " + (PalettePanel.selectedStop() + 1) : " · click to match it")));
                }
                x += 18;
            }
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
                case PALETTES -> list.pendingKey = index + ":" + block;
                default -> PalettePanel.chooseSource(block);
            }
            if (PalettePanel.mode() == Mode.PALETTES) refreshResults();
        }

        @Override protected void updateWidgetNarration(NarrationElementOutput output) {
            output.add(NarratedElementType.TITLE, Component.literal(label()));
        }
    }

    @Override public String toString() { return "PaletteSection[" + Objects.toString(PalettePanel.mode()) + "]"; }
}
