package dev.observatory.client.palette;

import dev.observatory.api.ObservatoryPalette.CopyFormat;
import dev.observatory.api.ObservatoryPalette.Mode;
import dev.observatory.api.ObservatoryPalette.View;
import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.client.ClientPanel;
import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.ColorChoice;
import dev.observatory.palette.ColorMath;
import dev.observatory.palette.EffortFlags;
import dev.observatory.palette.Gradients;
import dev.observatory.palette.Harmony;
import dev.observatory.palette.PaletteBook;
import dev.observatory.palette.SwatchFilter;
import dev.observatory.palette.WallPattern.Style;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.UnaryOperator;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Palette tab's choices and the player's saved palettes, shared by the panel and the SDK.
 * Everything here is client-side: nothing reads the server, changes the world or the inventory.
 */
public final class PalettePanel {
    private static final Logger LOGGER = LoggerFactory.getLogger(PalettePanel.class);
    public static final int MAX_QUERY_LENGTH = 64;

    /** Where the next block picked in the world goes. */
    private sealed interface PickTarget permits PickSource, PickStop {}
    private record PickSource() implements PickTarget {}
    private record PickStop(int index) implements PickTarget {}

    private static Mode mode = Mode.MATCH;
    private static SwatchFilter filter = SwatchFilter.DEFAULT;
    private static String query = "#A2834F";
    private static ColorChoice source = ColorChoice.hex(0xA2834F);
    private static final List<ColorChoice> stops = new ArrayList<>(List.of(ColorChoice.hex(0x2E3A87), ColorChoice.hex(0xE8C170)));
    private static int selectedStop;
    private static String stopQuery = stops.getFirst().label();
    private static int steps = 7;
    private static boolean eachOnce = true;
    private static Harmony harmony = Harmony.COMPLEMENTARY;
    private static String highlighted;
    private static PickTarget picking;
    private static int revision;
    private static PaletteBook book;
    private static PaletteStorage storage;
    private static String saveProblem;
    private static EffortFlags flags;
    private static EffortFlagStorage flagStorage;
    private static String flagProblem;
    private static View view = View.TILES;
    private static boolean preview;
    private static final Map<Mode, Style> wallStyles = new EnumMap<>(Map.of(
            Mode.GRADIENT, Style.BLEND, Mode.VARIATION, Style.PATCHES, Mode.HARMONY, Style.BANDS, Mode.PALETTES, Style.BANDS,
            Mode.ROOM, Style.PATCHES));
    private static long wallSeed = 1;
    private static Fade fade = Fade.SOFT;
    private static boolean gradientUp;
    private static boolean choosing;
    private static String roomQuery = "";
    private static final VariationMix mix = new VariationMix(PalettePanel::changed);
    private static final GradientPlan gradient = new GradientPlan(PalettePanel::changed);
    private static final RoomDesign room = new RoomDesign(PalettePanel::changed);

    /** How wide the band is where the shades of a {@link Style#FADE} wall mix. */
    public enum Fade {
        CRISP(0), SOFT(0.5), WIDE(1);

        private final double amount;

        Fade(double amount) { this.amount = amount; }

        /** The {@code fade} argument of {@link dev.observatory.palette.WallPattern#layout}. */
        public double amount() { return amount; }
    }

    private PalettePanel() {}

    private static Minecraft game() {
        var minecraft = Minecraft.getInstance();
        if (!minecraft.isSameThread()) throw new IllegalStateException("The palette requires the client thread");
        return minecraft;
    }

    /** Increases whenever a choice that affects results changes, so views know to recompute. */
    public static int revision() { return revision; }

    private static void changed() { revision++; }

    public static Mode mode() { return mode; }

    public static void setMode(Mode value) {
        game();
        if (mode == Objects.requireNonNull(value, "mode")) return;
        mode = value;
        highlighted = null;
        choosing = false;
        changed();
    }

    /** The current filter, including the saved effort flags and whether they are on. */
    public static SwatchFilter filter() {
        if (flags == null) loadFlags();
        return filter;
    }

    /** Sets the face, pool, texture and mod filters; the effort flags and their switch are kept. */
    public static void setFilter(SwatchFilter value) {
        game();
        SwatchFilter current = filter();
        SwatchFilter next = Objects.requireNonNull(value, "filter").withFlags(flags).withFlagsOn(current.flagsOn());
        if (current.equals(next)) return;
        filter = next;
        changed();
    }

    // Effort flags

    public static EffortFlags flags() {
        filter();
        return flags;
    }

    /** The last failure to read or save the flags, or null when the latest attempt worked. */
    public static String flagProblem() { return flagProblem; }

    /** Flags a block, or clears its flag when {@code effort} is null, and saves every flag. */
    public static void setEffort(String block, EffortFlags.Effort effort) {
        game();
        EffortFlags next = flags().with(Objects.requireNonNull(block, "block"), effort);
        if (next == flags) return;
        flags = next;
        filter = filter.withFlags(next);
        try {
            flagStorage.save(next);
            flagProblem = null;
        } catch (IOException | SecurityException exception) {
            flagProblem = "Could not save block flags: "
                    + (exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage());
            LOGGER.warn("Could not save Observatory block flags to {}", flagStorage.file(), exception);
        }
        changed();
    }

    /** False to suggest flagged blocks like any other, without forgetting the flags. Lasts for the session. */
    public static void setFlagsOn(boolean on) {
        game();
        if (filter().flagsOn() == on) return;
        filter = filter.withFlagsOn(on);
        changed();
    }

    private static void loadFlags() {
        flagStorage = new EffortFlagStorage(game().gameDirectory.toPath().resolve("observatory").resolve("block-flags.json"));
        try {
            flags = flagStorage.load();
        } catch (IOException | SecurityException exception) {
            flags = EffortFlags.STARTER;
            flagProblem = "Could not read " + flagStorage.file().getFileName() + "; it will be kept beside your next change";
            LOGGER.warn("Could not read Observatory block flags from {}", flagStorage.file(), exception);
        }
        filter = filter.withFlags(flags);
    }

    public static String query() { return query; }

    /**
     * Sets the Match, Variation and Harmony search text. A hex color becomes the source at once; other text
     * lists blocks by name until one is chosen with {@link #chooseSource(String)}.
     */
    public static void setQuery(String text) {
        game();
        String value = Objects.requireNonNull(text, "text");
        value = value.substring(0, Math.min(MAX_QUERY_LENGTH, value.length()));
        if (value.equals(query)) return;
        query = value;
        ColorMath.parseHex(value).ifPresent(rgb -> source = ColorChoice.hex(rgb));
        highlighted = null;
        changed();
    }

    /** True while the search text names blocks rather than a color or the chosen block. */
    public static boolean searchingNames() {
        String text = query.strip();
        return !text.isEmpty() && ColorMath.parseHex(text).isEmpty() && !text.equals(source.label());
    }

    public static ColorChoice source() { return source; }

    /** Makes a catalog block the source; false if the catalog does not have it. */
    public static boolean chooseSource(String block) {
        game();
        var swatch = BlockColorCatalog.index().find(block);
        if (swatch.isEmpty()) return false;
        setSource(ColorChoice.block(swatch.get(), BlockColorCatalog.name(block)));
        return true;
    }

    public static void setSource(ColorChoice choice) {
        game();
        source = Objects.requireNonNull(choice, "choice");
        query = choice.label();
        highlighted = null;
        changed();
    }

    public static List<ColorChoice> stops() { return List.copyOf(stops); }
    public static int selectedStop() { return selectedStop; }

    public static void selectStop(int index) {
        game();
        if (index < 0 || index >= stops.size() || index == selectedStop) return;
        selectedStop = index;
        stopQuery = stops.get(index).label();
        changed();
    }

    /** The selected stop's search text: a hex color, a chosen block's name, or a name search. */
    public static String stopQuery() { return stopQuery; }

    /** Like {@link #setQuery}, for the selected gradient stop. */
    public static void setStopQuery(String text) {
        game();
        String value = Objects.requireNonNull(text, "text");
        value = value.substring(0, Math.min(MAX_QUERY_LENGTH, value.length()));
        if (value.equals(stopQuery)) return;
        stopQuery = value;
        ColorMath.parseHex(value).ifPresent(rgb -> stops.set(selectedStop, ColorChoice.hex(rgb)));
        highlighted = null;
        changed();
    }

    public static boolean searchingStopNames() {
        String text = stopQuery.strip();
        return !text.isEmpty() && ColorMath.parseHex(text).isEmpty() && !text.equals(stops.get(selectedStop).label());
    }

    /** Makes a catalog block the selected stop; false if the catalog does not have it. */
    public static boolean chooseStop(String block) {
        game();
        var swatch = BlockColorCatalog.index().find(block);
        if (swatch.isEmpty()) return false;
        setStop(selectedStop, ColorChoice.block(swatch.get(), BlockColorCatalog.name(block)));
        return true;
    }

    public static void setStop(int index, ColorChoice choice) {
        game();
        if (index < 0 || index >= stops.size()) throw new IndexOutOfBoundsException(index);
        stops.set(index, Objects.requireNonNull(choice, "choice"));
        if (index == selectedStop) stopQuery = choice.label();
        highlighted = null;
        changed();
    }

    /** Replaces every stop; steps grow if needed so each stop has one. */
    public static void setStops(List<ColorChoice> values) {
        game();
        if (values.size() < Gradients.MIN_STOPS || values.size() > Gradients.MAX_STOPS) {
            throw new IllegalArgumentException("A gradient needs " + Gradients.MIN_STOPS + " to " + Gradients.MAX_STOPS + " stops");
        }
        stops.clear();
        stops.addAll(values);
        selectedStop = Math.min(selectedStop, stops.size() - 1);
        stopQuery = stops.get(selectedStop).label();
        steps = Math.max(steps, stops.size());
        changed();
    }

    /** Adds a stop after the selected one, colored halfway to its neighbor. */
    public static boolean addStop() {
        game();
        if (stops.size() >= Gradients.MAX_STOPS) return false;
        int at = selectedStop + 1;
        int left = stops.get(selectedStop).color(filter.face());
        int right = at < stops.size() ? stops.get(at).color(filter.face()) : left;
        int middle = Gradients.ramp(List.of(left, right), 3).get(1);
        stops.add(at, ColorChoice.hex(middle));
        selectedStop = at;
        stopQuery = stops.get(at).label();
        steps = Math.max(steps, stops.size());
        changed();
        return true;
    }

    public static boolean removeStop() {
        game();
        if (stops.size() <= Gradients.MIN_STOPS) return false;
        stops.remove(selectedStop);
        selectedStop = Math.min(selectedStop, stops.size() - 1);
        stopQuery = stops.get(selectedStop).label();
        changed();
        return true;
    }

    public static int steps() { return steps; }

    public static void setSteps(int value) {
        game();
        int clamped = Math.max(stops.size(), Math.min(Gradients.MAX_STEPS, value));
        if (clamped == steps) return;
        steps = clamped;
        changed();
    }

    public static boolean eachOnce() { return eachOnce; }

    public static void setEachOnce(boolean value) {
        game();
        if (eachOnce == value) return;
        eachOnce = value;
        changed();
    }

    public static Harmony harmony() { return harmony; }

    public static void setHarmony(Harmony value) {
        game();
        if (harmony == Objects.requireNonNull(value, "harmony")) return;
        harmony = value;
        highlighted = null;
        changed();
    }

    // How results are shown; these last for the session only

    public static View view() { return view; }

    public static void setView(View value) {
        game();
        if (view == Objects.requireNonNull(value, "view")) return;
        view = value;
        changed();
    }

    /** True when Harmony and Palettes show a preview wall in place of their results. */
    public static boolean preview() { return preview; }

    public static void setPreview(boolean value) {
        game();
        if (preview == value) return;
        preview = value;
        changed();
    }

    /** True when the current mode shows its wall now. */
    public static boolean showsWall() {
        return switch (mode) {
            case GRADIENT, VARIATION -> true;
            case HARMONY, PALETTES -> preview;
            case MATCH, ROOM -> false;
        };
    }

    /** The wall layouts a mode offers, first the default. */
    public static List<Style> wallStyles(Mode value) {
        return switch (value) {
            case MATCH -> List.of();
            case GRADIENT -> List.of(Style.BLEND, Style.BANDS);
            case VARIATION -> List.of(Style.PATCHES, Style.FADE, Style.SCATTER);
            case ROOM -> List.of(Style.PATCHES, Style.FADE, Style.SCATTER);
            case HARMONY, PALETTES -> List.of(Style.BANDS, Style.BLEND, Style.SCATTER, Style.PATCHES);
        };
    }

    public static Style wallStyle(Mode value) { return wallStyles.getOrDefault(value, Style.BANDS); }

    public static void setWallStyle(Mode value, Style style) {
        game();
        if (!wallStyles(value).contains(style)) throw new IllegalArgumentException(value + " walls cannot use " + style);
        if (wallStyles.put(value, style) != style) changed();
    }

    public static long wallSeed() { return wallSeed; }

    /** A new layout for scattered, patchy and blended walls. */
    public static void shuffle() {
        game();
        wallSeed++;
        changed();
    }

    /** How far the shades of a fading-patches wall mix into each other. */
    public static Fade fade() { return fade; }

    public static void setFade(Fade value) {
        game();
        if (fade == Objects.requireNonNull(value, "fade")) return;
        fade = value;
        changed();
    }

    /** True when the gradient's sample wall runs from its first step at the bottom to its last at the top. */
    public static boolean gradientUp() { return gradientUp; }

    public static void setGradientUp(boolean value) {
        game();
        if (gradientUp == value) return;
        gradientUp = value;
        changed();
    }

    /**
     * True while Gradient or Variation lists blocks to choose from for the selected step or mix
     * block, in place of the sample wall.
     */
    public static boolean choosing() { return choosing; }

    public static void setChoosing(boolean value) {
        game();
        if (choosing == value) return;
        choosing = value;
        changed();
    }

    /** The Variation mode's mix; its blocks follow {@link #source()} and {@link #filter()}. */
    public static VariationMix mix() { return mix; }

    /** The Gradient mode's blocks and pinned steps; they follow {@link #stops()}, {@link #steps()} and {@link #filter()}. */
    public static GradientPlan gradient() { return gradient; }

    /** The Room mode's required blocks, size and scheme. */
    public static RoomDesign room() { return room; }

    /** The Room mode's search text: part of the name of a block the room must contain. */
    public static String roomQuery() { return roomQuery; }

    public static void setRoomQuery(String text) {
        game();
        String value = Objects.requireNonNull(text, "text");
        value = value.substring(0, Math.min(MAX_QUERY_LENGTH, value.length()));
        if (value.equals(roomQuery)) return;
        roomQuery = value;
        highlighted = null;
        changed();
    }

    /** Adds a catalog block to the room's required blocks and clears the search; false when unknown or the list is full. */
    public static boolean requireInRoom(String block) {
        game();
        var swatch = BlockColorCatalog.index().find(block);
        if (swatch.isEmpty() || !room.require(swatch.get())) return false;
        roomQuery = "";
        changed();
        return true;
    }

    /** The block highlighted in the current result list, or null. */
    public static String highlighted() { return highlighted; }

    public static void highlight(String block) {
        game();
        highlighted = block;
    }

    // Picking a block in the world

    public static boolean picking() { return picking != null; }

    /**
     * Closes the panel so the next left click on a block takes its color: into the source in Match,
     * Variation and Harmony, into the selected stop in Gradient, or as a required block in Room. A
     * right click cancels.
     */
    public static boolean pickInWorld() {
        var minecraft = game();
        if (minecraft.level == null || minecraft.player == null) return false;
        picking = mode == Mode.GRADIENT ? new PickStop(selectedStop) : new PickSource();
        ClientPanel.close();
        return true;
    }

    /** Applies the aimed block to the pending pick and reopens the panel; false when no block is aimed. */
    public static boolean completePick() {
        game();
        if (picking == null) return false;
        Optional<BlockSwatch> aimed = BlockColorCatalog.aimed();
        if (aimed.isEmpty()) return false;
        var choice = ColorChoice.block(aimed.get(), BlockColorCatalog.name(aimed.get().block()));
        if (picking instanceof PickStop stop && stop.index() < stops.size()) setStop(stop.index(), choice);
        else if (mode == Mode.ROOM) requireAimed(aimed.get());
        else setSource(choice);
        picking = null;
        ClientPanel.open(Tab.PALETTE);
        return true;
    }

    public static void cancelPick() {
        game();
        if (picking == null) return;
        picking = null;
        ClientPanel.open(Tab.PALETTE);
    }

    /** Takes the color of the block under the crosshair as the Match source and opens the tab. */
    public static boolean useAimedBlock() {
        game();
        Optional<BlockSwatch> aimed = BlockColorCatalog.aimed();
        if (aimed.isEmpty()) return false;
        if (mode == Mode.PALETTES) setMode(Mode.MATCH);
        if (mode == Mode.GRADIENT) setStop(selectedStop, ColorChoice.block(aimed.get(), BlockColorCatalog.name(aimed.get().block())));
        else if (mode == Mode.ROOM) requireAimed(aimed.get());
        else setSource(ColorChoice.block(aimed.get(), BlockColorCatalog.name(aimed.get().block())));
        return ClientPanel.open(Tab.PALETTE);
    }

    /** A block picked in the world joins the room as the catalog knows it, without its biome tint. */
    private static void requireAimed(BlockSwatch aimed) {
        room.require(BlockColorCatalog.index().find(aimed.block()).orElse(aimed));
        roomQuery = "";
        changed();
    }

    // Saved palettes

    public static PaletteBook book() {
        game();
        if (book == null) load();
        return book;
    }

    /** The last save failure, or null when the latest save worked. */
    public static String saveProblem() { return saveProblem; }

    /** Adds a block to the active palette with its current color; false if present, full, or unknown. */
    public static boolean addToPalette(String block) {
        BlockSwatch swatch = BlockColorCatalog.index().find(block)
                .orElse(source.swatch() != null && block.equals(source.block()) ? source.swatch() : null);
        if (swatch == null) return false;
        var entry = new PaletteBook.Entry(block, swatch.color(filter.face()));
        return update(current -> current.add(entry));
    }

    /** Adds several blocks in order, skipping ones already present; false if nothing was added. */
    public static boolean addAllToPalette(List<String> blocks) {
        var entries = new ArrayList<PaletteBook.Entry>();
        for (String block : blocks) {
            BlockColorCatalog.index().find(block)
                    .ifPresent(swatch -> entries.add(new PaletteBook.Entry(block, swatch.color(filter.face()))));
        }
        return update(current -> current.addAll(entries));
    }

    /** Applies a change to the saved palettes and writes them; false if nothing changed. */
    public static boolean update(UnaryOperator<PaletteBook> change) {
        PaletteBook before = book();
        PaletteBook after = change.apply(before);
        if (after == before || after.equals(before)) return false;
        book = after;
        try {
            storage.save(after);
            saveProblem = null;
        } catch (IOException | SecurityException exception) {
            saveProblem = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
            LOGGER.warn("Could not save Observatory palettes to {}", storage.file(), exception);
        }
        changed();
        return true;
    }

    /** Text for the clipboard: one hex color or block ID per line, in palette order. */
    public static String copyText(CopyFormat format) {
        var lines = new ArrayList<String>();
        for (var entry : book().current().entries()) {
            lines.add(format == CopyFormat.HEX ? ColorMath.hex(entry.rgb()) : entry.block());
        }
        return String.join("\n", lines);
    }

    /** Copies the active palette to the system clipboard; false when it is empty. */
    public static boolean copy(CopyFormat format) {
        var minecraft = game();
        String text = copyText(format);
        if (text.isEmpty()) return false;
        minecraft.keyboardHandler.setClipboard(text);
        return true;
    }

    private static void load() {
        storage = new PaletteStorage(game().gameDirectory.toPath().resolve("observatory").resolve("palettes.json"));
        try {
            book = storage.load();
        } catch (IOException | SecurityException exception) {
            book = PaletteBook.empty();
            saveProblem = "Could not read " + storage.file().getFileName() + "; it will be kept beside your next save";
            LOGGER.warn("Could not read Observatory palettes from {}", storage.file(), exception);
        }
    }

    /** Clears session choices on logout; saved palettes stay on disk and in memory. */
    public static void reset() {
        picking = null;
        highlighted = null;
        choosing = false;
    }
}
