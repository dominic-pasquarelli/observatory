package dev.observatory.api;

import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.ColorChoice;
import dev.observatory.palette.EffortFlags;
import dev.observatory.palette.Gradients;
import dev.observatory.palette.Harmony;
import dev.observatory.palette.PaletteBook;
import dev.observatory.palette.RoomPlan;
import dev.observatory.palette.SwatchFilter;
import dev.observatory.palette.SwatchIndex;
import dev.observatory.palette.Variation;
import dev.observatory.palette.WallPattern;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Block colors, color matching and saved palettes on the physical client, using the same state as
 * the panel's Palette tab. Call on the Minecraft client thread. Nothing here contacts the server or
 * changes the world or the player's inventory.
 *
 * <p>Colors are packed {@code 0xRRGGBB} integers. The pure color math in {@code dev.observatory.palette}
 * also works without a game, for example on a desktop.
 */
public final class ObservatoryPalette {
    private ObservatoryPalette() {}

    /** {@code ROOM} was added after {@code PALETTES}, so earlier values keep their ordinals. */
    public enum Mode { MATCH, GRADIENT, VARIATION, HARMONY, PALETTES, ROOM }
    public enum Phase { IDLE, INDEXING, READY }
    public enum CopyFormat { HEX, IDS }
    /** How results are shown: texture tiles with a details line, or rows of text. */
    public enum View { TILES, LIST }

    /**
     * @param done blocks read so far
     * @param total registered blocks
     * @param skipped blocks with nothing to read, such as air, or whose model failed to load
     */
    public record CatalogStatus(Phase phase, int done, int total, int skipped) {}

    /**
     * The Palette tab's current choices. View, preview and the mix settings last for the session.
     *
     * @param filter includes the effort flags and whether they are on
     * @param preview true when Harmony or Palettes show a wall instead of the results; Gradient and
     *     Variation always show their wall
     */
    public record State(Mode mode, SwatchFilter filter, String query, ColorChoice source, List<ColorChoice> stops,
            int selectedStop, int steps, boolean eachOnce, Harmony harmony, boolean picking, View view, boolean preview,
            int mixBlocks, Variation.Rules mixRules) {}

    /**
     * The Variation mode's mix.
     *
     * @param members the base first; see {@link Variation.Result}
     * @param weights percent of the wall for each member, in the same order; they add up to 100
     * @param complete false when fewer blocks than asked for fit the spread
     * @param locked the members that stay through {@link #rerollMix()} and rule changes
     */
    public record Mix(List<SwatchIndex.Match> members, List<Integer> weights, boolean complete, Set<String> locked) {}

    // The block color catalog

    /** Whether the catalog is built; {@link #similar} and the others return nothing until it is. */
    public static CatalogStatus catalog() { return BlockColorCatalog.status(); }

    /** Starts reading block colors in the background of client ticks, if not already done. */
    public static void buildCatalog() { BlockColorCatalog.request(); }

    /** The colors of a block by registry ID, once the catalog is built. */
    public static Optional<BlockSwatch> colorOf(String block) { return BlockColorCatalog.index().find(block); }

    /** Blocks whose name in the current language, or ID, contains every word of the query. */
    public static List<BlockSwatch> search(String query, int limit) { return BlockColorCatalog.search(query, limit); }

    /** The blocks that look closest to a color, nearest first. */
    public static List<SwatchIndex.Match> similar(int rgb, SwatchFilter filter, int limit) {
        return BlockColorCatalog.index().nearest(rgb, filter, limit, Set.of());
    }

    /** A gradient through 2–6 stops, with a block for each step; see {@link Gradients#match}. */
    public static Gradients.Result gradient(List<Integer> stops, int steps, SwatchFilter filter, boolean eachOnce) {
        return Gradients.match(BlockColorCatalog.index(), stops, steps, filter, eachOnce);
    }

    /** The block under the crosshair with its placed state and biome tint, if one is targeted. */
    public static Optional<BlockSwatch> aimedBlock() { return BlockColorCatalog.aimed(); }

    /** Blocks that look like {@code source} for a texture mix; see {@link Variation#suggest}. */
    public static Variation.Result variation(ColorChoice source, int blocks, Variation.Rules rules, SwatchFilter filter) {
        return Variation.suggest(BlockColorCatalog.index(), source, blocks, rules, filter, Set.of());
    }

    // The Palette tab

    public static State state() {
        return new State(PalettePanel.mode(), PalettePanel.filter(), PalettePanel.query(),
                PalettePanel.source(), PalettePanel.stops(), PalettePanel.selectedStop(), PalettePanel.steps(),
                PalettePanel.eachOnce(), PalettePanel.harmony(), PalettePanel.picking(), PalettePanel.view(),
                PalettePanel.preview(), PalettePanel.mix().count(), PalettePanel.mix().rules());
    }

    /** The current mix, as the Variation mode shows it; empty until that mode has been shown once. */
    public static Mix mix() {
        var mix = PalettePanel.mix();
        return new Mix(mix.members(), mix.shares(), mix.complete(), mix.lockedBlocks());
    }

    public static void setView(View view) { PalettePanel.setView(view); }
    public static void setPreview(boolean preview) { PalettePanel.setPreview(preview); }

    /** The patterns a mode's wall offers, its default first; none for Match. */
    public static List<WallPattern.Style> wallStyles(Mode mode) { return PalettePanel.wallStyles(mode); }

    public static WallPattern.Style wallStyle(Mode mode) { return PalettePanel.wallStyle(mode); }
    public static void setWallStyle(Mode mode, WallPattern.Style style) { PalettePanel.setWallStyle(mode, style); }

    /** Lays out scattered, patchy and blended walls again. */
    public static void shuffleWall() { PalettePanel.shuffle(); }

    public static void setMixBlocks(int blocks) { PalettePanel.mix().setCount(blocks); }
    public static void setSpread(Variation.Spread spread) { PalettePanel.mix().setSpread(spread); }
    public static void setMixMaterial(Variation.Material material) { PalettePanel.mix().setMaterial(material); }
    public static void setMixLook(Variation.Look look) { PalettePanel.mix().setLook(look); }

    /** Adds or removes percentage points of a mix member's share; the others keep their proportions. */
    public static void changeMixWeight(int position, int delta) {
        PalettePanel.mix().setShare(position, PalettePanel.mix().percent(position) + delta);
    }

    /** Gives a mix member an exact share from 1 percent up; the others keep their proportions. */
    public static void setMixShare(int position, int percent) { PalettePanel.mix().setShare(position, percent); }

    /** Replaces an unlocked mix member other than the base; false when no other block fits. */
    public static boolean swapMixBlock(int position) { return PalettePanel.mix().swap(position); }

    /** Locks a mix member other than the base so rerolls and rule changes keep it, or unlocks it. */
    public static boolean lockMixBlock(int position, boolean locked) { return PalettePanel.mix().setLocked(position, locked); }

    /** Replaces every unlocked mix member except the base; false when no other blocks fit. */
    public static boolean rerollMix() { return PalettePanel.mix().reroll(); }

    /** Puts a block of the caller's choosing in the mix and locks it; false for the base or an unknown block. */
    public static boolean chooseMixBlock(int position, String block) { return PalettePanel.mix().choose(position, block); }

    /** Takes a member other than the base out of the mix; a mix keeps at least two blocks. */
    public static boolean removeMixBlock(int position) { return PalettePanel.mix().remove(position); }

    /** The Gradient mode's current blocks, as the tab shows them, including pinned steps. */
    public static Gradients.Result gradientShown() { return PalettePanel.gradient().result(); }

    /** Pins the next closest block to a gradient step, counted from 0; false when there is none. */
    public static boolean swapGradientStep(int step) { return PalettePanel.gradient().swap(step); }

    /** Pins a block of the caller's choosing to a gradient step; false when the catalog does not have it. */
    public static boolean chooseGradientStep(int step, String block) { return PalettePanel.gradient().choose(step, block); }

    /** Lets a pinned gradient step take the suggested block again. */
    public static boolean releaseGradientStep(int step) { return PalettePanel.gradient().release(step); }

    /**
     * Wall, floor and ceiling mixes for a room that must contain {@code required}; see {@link RoomPlan#plan}.
     * Each surface starts from its first suggestion.
     */
    public static RoomPlan.Result roomPlan(List<RoomPlan.Required> required, RoomPlan.Size size, RoomPlan.Scheme scheme,
            int blocksPerSurface, SwatchFilter filter) {
        return RoomPlan.plan(BlockColorCatalog.index(), required, size, scheme, blocksPerSurface, Variation.Rules.DEFAULT,
                filter, java.util.Map.of());
    }

    /** The Room mode's current plan, as the tab shows it; empty until that mode has been shown once. */
    public static RoomPlan.Result room() { return PalettePanel.room().result(); }

    /** Adds a block the room must contain, or one more of it; false when unknown or the list is full. */
    public static boolean requireInRoom(String block) { return PalettePanel.requireInRoom(block); }

    public static void setRoomSize(RoomPlan.Size size) { PalettePanel.room().setSize(size); }
    public static void setRoomScheme(RoomPlan.Scheme scheme) { PalettePanel.room().setScheme(scheme); }

    public static void setMode(Mode mode) { PalettePanel.setMode(mode); }
    /** Sets the face, pool, texture and mod filters; the effort flags and their switch are kept. */
    public static void setFilter(SwatchFilter filter) { PalettePanel.setFilter(filter); }

    // Effort flags, saved in observatory/block-flags.json in the game directory

    /** The blocks flagged as high effort; a new profile starts with {@link EffortFlags#STARTER}. */
    public static EffortFlags flags() { return PalettePanel.flags(); }

    /** Flags a block, or clears its flag when {@code effort} is null, and saves the flags. */
    public static void setEffort(String block, EffortFlags.Effort effort) { PalettePanel.setEffort(block, effort); }

    /** False to suggest flagged blocks like any other for now, without forgetting the flags. */
    public static void setFlagsOn(boolean on) { PalettePanel.setFlagsOn(on); }

    /** Types into the search field: a hex color becomes the source, other text searches block names. */
    public static void setQuery(String text) { PalettePanel.setQuery(text); }

    /** Makes a block the Match, Variation and Harmony source; false until the catalog has it. */
    public static boolean chooseSource(String block) { return PalettePanel.chooseSource(block); }

    public static void setSourceColor(int rgb) { PalettePanel.setSource(ColorChoice.hex(rgb)); }

    /** Replaces the gradient stops with colors. */
    public static void setStops(List<Integer> colors) {
        PalettePanel.setStops(colors.stream().map(ColorChoice::hex).toList());
    }

    public static void setSteps(int steps) { PalettePanel.setSteps(steps); }
    public static void setEachOnce(boolean eachOnce) { PalettePanel.setEachOnce(eachOnce); }
    public static void setHarmony(Harmony harmony) { PalettePanel.setHarmony(harmony); }

    /** Closes the panel so the next left click on a block takes its color; a right click cancels. */
    public static boolean pickInWorld() { return PalettePanel.pickInWorld(); }

    /** Takes the crosshair block's color as the source, or the selected stop in Gradient, and opens the tab. */
    public static boolean useAimedBlock() { return PalettePanel.useAimedBlock(); }

    // Saved palettes, kept in the profile's observatory/palettes.json

    public static PaletteBook palettes() { return PalettePanel.book(); }

    /** Adds a block to the active palette; false if it is there already, the palette is full, or the block is unknown. */
    public static boolean addToPalette(String block) { return PalettePanel.addToPalette(block); }

    public static boolean removeFromPalette(int index) { return PalettePanel.update(book -> book.remove(index)); }
    public static boolean movePaletteEntry(int index, int offset) { return PalettePanel.update(book -> book.move(index, offset)); }
    public static boolean newPalette() { return PalettePanel.update(PaletteBook::create); }
    public static boolean renamePalette(String name) { return PalettePanel.update(book -> book.rename(name)); }
    public static boolean deletePalette() { return PalettePanel.update(PaletteBook::delete); }
    public static boolean selectPalette(int index) { return PalettePanel.update(book -> book.select(index)); }

    /** Copies the active palette's hex colors or block IDs, one per line; false when it is empty. */
    public static boolean copyPalette(CopyFormat format) { return PalettePanel.copy(format); }
}
