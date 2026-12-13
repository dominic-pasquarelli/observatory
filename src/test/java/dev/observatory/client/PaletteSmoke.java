package dev.observatory.client;

import dev.observatory.api.ObservatoryPalette;
import dev.observatory.api.ObservatoryPanel;
import dev.observatory.client.gui.RowList;
import dev.observatory.client.gui.TileGrid;
import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.BlockLook;
import dev.observatory.client.palette.BlockLook.View;
import dev.observatory.client.palette.BlockTiles;
import dev.observatory.client.palette.BlockWall;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.ColorChoice;
import dev.observatory.palette.ColorMath;
import dev.observatory.palette.EffortFlags.Effort;
import dev.observatory.palette.Harmony;
import dev.observatory.palette.SwatchFilter;
import dev.observatory.palette.SwatchIndex;
import dev.observatory.palette.RoomPlan;
import dev.observatory.palette.Variation;
import dev.observatory.palette.WallPattern;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.GrassColor;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Test fixture for {@code scripts/palette-smoke.sh}: the script clicks and types into the Palette
 * tab of a real client while this fixture reports where to click and checks what each input did.
 * Excluded from the distributable JAR.
 */
@EventBusSubscriber(modid = "observatory_debug", value = Dist.CLIENT)
public final class PaletteSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("observatory.paletteSmoke");
    private static final Logger LOGGER = LoggerFactory.getLogger(PaletteSmoke.class);
    /** Largest ΔE between an in-game face average and the same vanilla texture averaged outside the game. */
    private static final double SAME_TEXTURE = 0.5;
    /** Ticks a self-driven view stays still so the script can take its screenshot. */
    private static final int SHOT_TICKS = 80;
    private static final List<Integer> GRADIENT_STOPS = List.of(0x1B1F3B, 0xD4A373, 0xF1FAEE);
    private static final int GRADIENT_STEPS = 9;
    private static Stage stage = Stage.TITLE;
    private static CompletableFuture<BlockPos> fixture;
    private static BlockPos target;
    private static long indexStart;
    private static long tickStart;
    private static long slowestIndexTick;
    private static int indexTicks;
    private static int indexedBlocks;
    private static int wait;
    private static String flagged;

    private PaletteSmoke() {}

    private enum Stage {
        TITLE, WORLD, FIXTURE, AIM, INDEX, COLORS, TAB_CLICK, TAB_OPEN, TYPE_HEX, HEX_RESULTS, NAME_ROW, NAME_CHOSEN,
        RESULT_ROW, ADD_CLICK, ADDED, FLAG_CLICK, FLAGGED, FLAG_SHOWN, FLAG_AVOID_CLICK, FLAG_HIDDEN, FLAG_HIDE_CLICK, FLAG_CLEARED,
        FLAGS_CLICK, FLAGS_OFF, PICK_CLICK, WORLD_CLICK, PICKED,
        LIST_VIEW, LIST_SHOWN, GRADIENT, GRADIENT_SHOWN, GRADIENT_WALL, GRADIENT_WALL_SHOWN, VARIATION, VARIATION_SHOWN,
        VARIATION_SIMILAR_SWAP, LOOK_CLICK, LOOK_CHANGED, VARIATION_SCATTER, VARIATION_SCATTER_SHOWN, VARIATION_FADE, VARIATION_FADE_SHOWN,
        ROOM, ROOM_SHOWN, HARMONY,
        HARMONY_SHOWN, HARMONY_WALL, HARMONY_WALL_SHOWN, PALETTES, PALETTES_SHOWN, PALETTES_WALL, PALETTES_WALL_SHOWN,
        RELOAD, RELOADED, KEY_PICK, KEY_PICKED, TAB_KEY, TAB_KEY_OPEN, COMPLETE, DONE
    }

    @SubscribeEvent
    public static void beforeTick(ClientTickEvent.Pre event) {
        if (ENABLED) tickStart = System.nanoTime();
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!ENABLED) return;
        Minecraft game = Minecraft.getInstance();
        if (stage == Stage.INDEX && game.getOverlay() == null) {
            slowestIndexTick = Math.max(slowestIndexTick, System.nanoTime() - tickStart);
            indexTicks++;
        }
        if (game.getOverlay() != null) return;
        if (wait > 0) {
            wait--;
            return;
        }
        switch (stage) {
            case TITLE -> createWorld(game);
            case WORLD -> {
                if (game.screen != null || game.player == null || game.getSingleplayerServer() == null) return;
                MinecraftServer server = game.getSingleplayerServer();
                UUID player = game.player.getUUID();
                fixture = server.submit(() -> installFixture(server, player));
                stage = Stage.FIXTURE;
            }
            case FIXTURE -> {
                if (!fixture.isDone()) return;
                target = fixture.join();
                stage = Stage.AIM;
            }
            case AIM -> {
                if (!aimingAtTarget(game)) return;
                mark("PALETTE_READY");
                indexStart = System.nanoTime();
                ObservatoryPalette.buildCatalog();
                stage = Stage.INDEX;
            }
            case INDEX -> {
                var status = ObservatoryPalette.catalog();
                if (status.phase() != ObservatoryPalette.Phase.READY) return;
                indexedBlocks = status.total() - status.skipped();
                mark("PALETTE_INDEXED blocks=" + indexedBlocks + " skipped=" + status.skipped() + " ticks=" + indexTicks
                        + " seconds=" + format((System.nanoTime() - indexStart) / 1e9)
                        + " slowestTickMs=" + format(slowestIndexTick / 1e6));
                logNamespaces();
                stage = Stage.COLORS;
            }
            case COLORS -> {
                checkColors();
                checkFlags();
                ObservatoryPanel.open(ObservatoryPanel.Tab.NEARBY);
                stage = Stage.TAB_CLICK;
            }
            case HEX_RESULTS -> {
                var source = ObservatoryPalette.state().source();
                require(source.swatch() == null && source.rgb() == 0x2E6B5A, "Typed hex did not become the source: " + source);
                mark("PALETTE_HEX_SHOWN");
                stage = Stage.NAME_ROW;
            }
            case NAME_CHOSEN -> {
                if (!"minecraft:oak_planks".equals(ObservatoryPalette.state().source().block())) return;
                mark("PALETTE_NAME_CHOSEN");
                stage = Stage.RESULT_ROW;
                wait = 20;
            }
            case ADDED -> {
                var entries = ObservatoryPalette.palettes().current().entries();
                if (entries.isEmpty()) return;
                require(entries.size() == 1, "Add to palette added more than one block: " + entries);
                require(Files.exists(paletteFile(game)), "palettes.json was not written");
                mark("PALETTE_ADDED " + entries.getFirst().block() + " " + ColorMath.hex(entries.getFirst().rgb()));
                stage = Stage.FLAG_CLICK;
            }
            case FLAGGED -> {
                if (ObservatoryPalette.flags().effort(flagged) != Effort.AVOID) return;
                require(PalettePanel.filter().effort(BlockColorCatalog.index().find(flagged).orElseThrow()) == Effort.AVOID,
                        "The panel's filter does not carry the new flag");
                shown("PALETTE_FLAGGED " + flagged, Stage.FLAG_SHOWN);
            }
            case FLAG_SHOWN -> stage = Stage.FLAG_AVOID_CLICK;
            case FLAG_HIDDEN -> {
                if (ObservatoryPalette.flags().effort(flagged) != Effort.HIDE) return;
                mark("PALETTE_FLAG_HIDDEN " + flagged);
                stage = Stage.FLAG_HIDE_CLICK;
            }
            case FLAG_CLEARED -> {
                if (ObservatoryPalette.flags().effort(flagged) != null) return;
                mark("PALETTE_FLAG_CLEARED " + flagged);
                stage = Stage.FLAGS_CLICK;
            }
            case FLAGS_OFF -> {
                if (ObservatoryPalette.state().filter().flagsOn()) return;
                mark("PALETTE_FLAGS_OFF");
                ObservatoryPalette.setFlagsOn(true);
                stage = Stage.PICK_CLICK;
            }
            case WORLD_CLICK -> {
                if (game.screen != null || !PalettePanel.picking()) return;
                mark("PALETTE_PICK_WORLD");
                stage = Stage.PICKED;
            }
            case PICKED -> {
                if (!(game.screen instanceof ObservatoryScreen)) return;
                var source = ObservatoryPalette.state().source();
                require("minecraft:grass_block".equals(source.block()), "Picking did not take the aimed grass block: " + source);
                require(game.level.getBlockState(target).is(Blocks.GRASS_BLOCK), "The pick click changed the aimed block");
                // The catalog tints grass with the default color; a pick uses the biome's. The grass texture
                // is grey, so each channel of the picked top should scale by the ratio of the two tints.
                int placedTop = source.swatch().top().rgb();
                int defaultTop = ObservatoryPalette.colorOf("minecraft:grass_block").orElseThrow().top().rgb();
                int biomeTint = BiomeColors.getAverageGrassColor(game.level, target);
                int defaultTint = GrassColor.getDefaultColor();
                mark("PALETTE_PICKED placedTop=" + ColorMath.hex(placedTop) + " defaultTop=" + ColorMath.hex(defaultTop)
                        + " biomeTint=" + ColorMath.hex(biomeTint) + " defaultTint=" + ColorMath.hex(defaultTint));
                require((biomeTint & 0xFFFFFF) != (defaultTint & 0xFFFFFF), "The fixture's biome uses the default grass tint");
                for (int shift = 16; shift >= 0; shift -= 8) {
                    double expected = (defaultTop >> shift & 0xFF) * (double) (biomeTint >> shift & 0xFF) / (defaultTint >> shift & 0xFF);
                    require(Math.abs((placedTop >> shift & 0xFF) - expected) <= 3,
                            "The picked grass top " + ColorMath.hex(placedTop) + " does not follow the biome tint");
                }
                stage = Stage.LIST_VIEW;
                wait = SHOT_TICKS;
            }
            case LIST_VIEW -> {
                require(ObservatoryPalette.state().view() == ObservatoryPalette.View.TILES, "Results did not start as tiles");
                ObservatoryPalette.setView(ObservatoryPalette.View.LIST);
                stage = Stage.LIST_SHOWN;
                wait = 20;
            }
            case LIST_SHOWN -> {
                if (!(game.screen instanceof ObservatoryScreen screen) || list(screen) == null) return;
                shown("PALETTE_LIST_SHOWN", Stage.GRADIENT);
            }
            case GRADIENT -> {
                ObservatoryPalette.setView(ObservatoryPalette.View.TILES);
                ObservatoryPalette.setMode(ObservatoryPalette.Mode.GRADIENT);
                ObservatoryPalette.setStops(GRADIENT_STOPS);
                ObservatoryPalette.setSteps(GRADIENT_STEPS);
                var result = ObservatoryPalette.gradient(GRADIENT_STOPS, GRADIENT_STEPS, SwatchFilter.DEFAULT, true);
                var blocks = result.steps().stream().map(match -> match.swatch().block()).toList();
                require(result.eachOnce() && new HashSet<>(blocks).size() == GRADIENT_STEPS, "Gradient repeated a block: " + blocks);
                LOGGER.info("Palette smoke gradient {}", blocks);
                stage = Stage.GRADIENT_SHOWN;
                wait = 20;
            }
            case GRADIENT_SHOWN -> {
                if (!(game.screen instanceof ObservatoryScreen screen)) return;
                var sample = largestWall(screen);
                require(sample != null && sample.rows() >= 3 && sample.columns() >= GRADIENT_STEPS, "The gradient has no sample wall");
                require(tiles(screen) != null && tiles(screen).items().size() == GRADIENT_STEPS, "The gradient steps are not tiles");
                shown("PALETTE_GRADIENT_SHOWN", Stage.GRADIENT_WALL);
            }
            case GRADIENT_WALL -> {
                // Refining one step: Swap pins another block there, the rest stay distinct, and Auto lets it go.
                var before = ObservatoryPalette.gradientShown().steps().stream().map(match -> match.swatch().block()).toList();
                require(ObservatoryPalette.swapGradientStep(4), "Swap found no other block for a gradient step");
                var swapped = ObservatoryPalette.gradientShown().steps().stream().map(match -> match.swatch().block()).toList();
                require(!swapped.get(4).equals(before.get(4)), "Swap kept the gradient step " + before.get(4));
                require(new HashSet<>(swapped).size() == GRADIENT_STEPS, "A swapped gradient repeats a block: " + swapped);
                require(ObservatoryPalette.chooseGradientStep(1, before.get(4)), "Could not choose a block for a gradient step");
                var chosen = ObservatoryPalette.gradientShown().steps().stream().map(match -> match.swatch().block()).toList();
                require(chosen.get(1).equals(before.get(4)) && chosen.get(4).equals(swapped.get(4)), "Chosen steps did not hold: " + chosen);
                require(new HashSet<>(chosen).size() == GRADIENT_STEPS, "A chosen gradient repeats a block: " + chosen);
                require(ObservatoryPalette.releaseGradientStep(1), "Auto did not release a chosen step");
                require(!ObservatoryPalette.releaseGradientStep(1), "Auto released a step twice");
                mark("PALETTE_STEP_SWAPPED " + before.get(4) + " -> " + swapped.get(4));
                PalettePanel.setGradientUp(true);
                stage = Stage.GRADIENT_WALL_SHOWN;
                wait = 20;
            }
            case GRADIENT_WALL_SHOWN -> {
                if (!(game.screen instanceof ObservatoryScreen screen)) return;
                var wall = largestWall(screen);
                require(wall != null && wall.rows() >= 3 && wall.columns() >= GRADIENT_STEPS, "No gradient wall");
                require(tiles(screen) != null && tiles(screen).items().size() == GRADIENT_STEPS, "The gradient steps left the wall's side");
                mark("PALETTE_WALL " + wall.columns() + "x" + wall.rows());
                shown("PALETTE_GRADIENT_WALL_SHOWN", Stage.VARIATION);
            }
            case VARIATION -> {
                PalettePanel.setGradientUp(false);
                ObservatoryPalette.setMode(ObservatoryPalette.Mode.VARIATION);
                require(ObservatoryPalette.chooseSource("minecraft:stone"), "No stone");
                ObservatoryPalette.setMixBlocks(4);
                ObservatoryPalette.setSpread(Variation.Spread.MEDIUM);
                stage = Stage.VARIATION_SHOWN;
                wait = 20;
            }
            case VARIATION_SHOWN -> {
                if (!(game.screen instanceof ObservatoryScreen screen)) return;
                var mix = ObservatoryPalette.mix();
                var blocks = mix.members().stream().map(match -> match.swatch().block()).toList();
                LOGGER.info("Palette smoke mix {} weights {}", mix.members().stream()
                        .map(match -> match.swatch().block() + " " + format(match.deltaE())).toList(), mix.weights());
                require(mix.complete() && blocks.size() == 4 && new HashSet<>(blocks).size() == 4, "Stone mix " + blocks);
                require(blocks.getFirst().equals("minecraft:stone"), "The mix base is not stone: " + blocks);
                var rules = ObservatoryPalette.state().mixRules();
                require(rules.equals(Variation.Rules.DEFAULT), "The mix does not start with the default rules: " + rules);
                for (int i = 1; i < 4; i++) {
                    require(mix.members().get(i).deltaE() <= Variation.Spread.MEDIUM.deltaE(), "A mix block strays too far: " + blocks);
                    require(Variation.fits(mix.members().getFirst().swatch(), mix.members().get(i).swatch(), rules, BlockSwatch.Face.ALL),
                            "A block of another material or look joined the stone mix: " + blocks);
                }
                var filter = ObservatoryPalette.state().filter();
                var anyLook = ObservatoryPalette.variation(ColorChoice.block(swatch("minecraft:stone"), "Stone"), 4,
                        rules.withLook(Variation.Look.ANY), filter);
                var planks = ObservatoryPalette.variation(ColorChoice.block(swatch("minecraft:oak_planks"), "Oak Planks"), 4, rules, filter);
                LOGGER.info("Palette smoke mix any look {}", anyLook.members().stream().map(match -> match.swatch().block()).toList());
                // Similar look leaves few vanilla candidates near stone, so the spread check uses Any look: with
                // every texture allowed, a mix that stays near its base means the search missed the spread's edge.
                double widest = anyLook.members().stream().mapToDouble(SwatchIndex.Match::deltaE).max().orElse(0);
                require(anyLook.complete() && widest >= Variation.Spread.MEDIUM.deltaE() / 2,
                        "The any-look mix stays bunched near its base: " + anyLook.members());
                LOGGER.info("Palette smoke mix oak planks similar look {} complete={}",
                        planks.members().stream().map(match -> match.swatch().block()).toList(), planks.complete());
                require(mix.weights().equals(List.of(40, 20, 20, 20)), "Mix shares " + mix.weights());
                var wall = largestWall(screen);
                require(wall != null && wall.rows() >= 3, "The mix has no wall");
                require(tiles(screen) != null && tiles(screen).items().size() == 4, "The mix blocks are not tiles");
                shown("PALETTE_VARIATION_SHOWN", Stage.VARIATION_SIMILAR_SWAP);
            }
            case VARIATION_SIMILAR_SWAP -> {
                // Vanilla has few stone look-alikes, so Swap is checked after switching to Any look.
                mark("PALETTE_SIMILAR_SWAP " + ObservatoryPalette.swapMixBlock(1));
                stage = Stage.LOOK_CLICK;
            }
            case LOOK_CHANGED -> {
                if (ObservatoryPalette.state().mixRules().look() != Variation.Look.ANY) return;
                mark("PALETTE_LOOK_CHANGED");
                stage = Stage.VARIATION_SCATTER;
                wait = 20;
            }
            case VARIATION_SCATTER -> {
                String before = ObservatoryPalette.mix().members().get(1).swatch().block();
                int beforeColor = ObservatoryPalette.mix().members().get(1).shownColor();
                require(ObservatoryPalette.swapMixBlock(1), "Swap found no other block");
                require(!ObservatoryPalette.swapMixBlock(0), "Swap replaced the base");
                String after = ObservatoryPalette.mix().members().get(1).swatch().block();
                require(ObservatoryPalette.mix().members().get(1).shownColor() != beforeColor, "Swap chose the same texture again: " + after);
                require(!after.equals(before), "Swap kept " + before);
                require(Variation.fits(ObservatoryPalette.mix().members().getFirst().swatch(), ObservatoryPalette.mix().members().get(1).swatch(),
                        ObservatoryPalette.state().mixRules(), BlockSwatch.Face.ALL), "Swap chose another material: " + after);
                require(ObservatoryPalette.state().mixRules().look() == Variation.Look.ANY, "Look did not change");
                ObservatoryPalette.changeMixWeight(0, 2);
                require(ObservatoryPalette.mix().weights().getFirst() == 42, "Share did not change: " + ObservatoryPalette.mix().weights());
                ObservatoryPalette.setMixShare(3, 1);
                var shares = ObservatoryPalette.mix().weights();
                require(shares.get(3) == 1 && shares.stream().mapToInt(Integer::intValue).sum() == 100, "A 1% share did not hold: " + shares);
                // A locked block survives Shuffle; the unlocked one beside it does not.
                require(ObservatoryPalette.lockMixBlock(2, true), "Could not lock a mix block");
                String kept = ObservatoryPalette.mix().members().get(2).swatch().block();
                require(ObservatoryPalette.rerollMix(), "Shuffle found no other blocks");
                var shuffled = ObservatoryPalette.mix().members().stream().map(match -> match.swatch().block()).toList();
                require(shuffled.contains(kept) && ObservatoryPalette.mix().locked().contains(kept), "Shuffle dropped the locked " + kept);
                require(!shuffled.contains(after), "Shuffle kept the unlocked " + after + ": " + shuffled);
                require(!ObservatoryPalette.swapMixBlock(shuffled.indexOf(kept)), "Swap replaced a locked block");
                mark("PALETTE_SHUFFLED kept " + kept + " " + shuffled);
                ObservatoryPalette.setWallStyle(ObservatoryPalette.Mode.VARIATION, WallPattern.Style.SCATTER);
                mark("PALETTE_SWAPPED " + before + " -> " + after);
                stage = Stage.VARIATION_SCATTER_SHOWN;
                wait = 20;
            }
            case VARIATION_SCATTER_SHOWN -> shown("PALETTE_VARIATION_SCATTER_SHOWN", Stage.VARIATION_FADE);
            case VARIATION_FADE -> {
                ObservatoryPalette.setMixBlocks(7);
                var grown = ObservatoryPalette.mix();
                LOGGER.info("Palette smoke mix of seven {} shares {}", grown.members().stream().map(match -> match.swatch().block()).toList(),
                        grown.weights());
                require(grown.members().size() == 7 && grown.weights().stream().mapToInt(Integer::intValue).sum() == 100,
                        "The mix did not grow to seven blocks: " + grown.members().size() + " " + grown.weights());
                ObservatoryPalette.setMixShare(0, 55);
                ObservatoryPalette.setWallStyle(ObservatoryPalette.Mode.VARIATION, WallPattern.Style.FADE);
                stage = Stage.VARIATION_FADE_SHOWN;
                wait = 20;
            }
            case VARIATION_FADE_SHOWN -> {
                if (!(game.screen instanceof ObservatoryScreen screen)) return;
                require(tiles(screen) != null && tiles(screen).items().size() == 7, "Seven mix blocks are not all tiles");
                require(largestWall(screen) != null, "The fading mix has no wall");
                shown("PALETTE_VARIATION_FADE_SHOWN", Stage.ROOM);
            }
            case ROOM -> {
                ObservatoryPalette.setMode(ObservatoryPalette.Mode.ROOM);
                ObservatoryPalette.setRoomSize(new RoomPlan.Size(9, 11, 5));
                ObservatoryPalette.setRoomScheme(RoomPlan.Scheme.MATCHING);
                require(ObservatoryPalette.requireInRoom("minecraft:bookshelf"), "No bookshelf for the room");
                require(ObservatoryPalette.requireInRoom("minecraft:red_carpet"), "No red carpet for the room");
                stage = Stage.ROOM_SHOWN;
                wait = 20;
            }
            case ROOM_SHOWN -> {
                if (!(game.screen instanceof ObservatoryScreen screen)) return;
                var room = ObservatoryPalette.room();
                var used = new HashSet<String>(List.of("minecraft:bookshelf", "minecraft:red_carpet"));
                for (var surface : room.surfaces()) {
                    LOGGER.info("Palette smoke room {} {} counts {} complete={}", surface.surface(), surface.blocks().stream()
                            .map(match -> match.swatch().block()).toList(), surface.counts(), surface.complete());
                    require(surface.blocks().size() == 2, "The room's " + surface.surface() + " lacks its two blocks");
                    require(surface.counts().stream().mapToInt(Integer::intValue).sum() == surface.area(),
                            "Block counts do not cover the " + surface.surface() + ": " + surface.counts() + " of " + surface.area());
                    for (var match : surface.blocks()) {
                        require(used.add(match.swatch().block()), "The room uses " + match.swatch().block() + " twice");
                    }
                }
                require(room.surfaces().size() == 3, "The room does not plan three surfaces");
                require(tiles(screen) != null && tiles(screen).items().size() >= 2 + 3, "The room's blocks are not tiles");
                shown("PALETTE_ROOM_SHOWN", Stage.HARMONY);
            }
            case HARMONY -> {
                ObservatoryPalette.setMode(ObservatoryPalette.Mode.HARMONY);
                require(ObservatoryPalette.chooseSource("minecraft:red_terracotta"), "No red terracotta");
                ObservatoryPalette.setHarmony(Harmony.TRIADIC);
                stage = Stage.HARMONY_SHOWN;
                wait = 20;
            }
            case HARMONY_SHOWN -> shown("PALETTE_HARMONY_SHOWN", Stage.HARMONY_WALL);
            case HARMONY_WALL -> {
                ObservatoryPalette.setPreview(true);
                stage = Stage.HARMONY_WALL_SHOWN;
                wait = 20;
            }
            case HARMONY_WALL_SHOWN -> {
                if (!(game.screen instanceof ObservatoryScreen screen) || largestWall(screen) == null) return;
                shown("PALETTE_HARMONY_WALL_SHOWN", Stage.PALETTES);
            }
            case PALETTES -> {
                ObservatoryPalette.setPreview(false);
                for (String block : List.of("minecraft:dark_oak_planks", "minecraft:stripped_spruce_log",
                        "minecraft:deepslate_tiles", "minecraft:white_terracotta")) {
                    require(ObservatoryPalette.addToPalette(block), "Could not add " + block);
                }
                require(!ObservatoryPalette.addToPalette("minecraft:dark_oak_planks"), "A duplicate was added");
                require(ObservatoryPalette.renamePalette("Smoke roofs"), "Rename failed");
                require(ObservatoryPalette.copyPalette(ObservatoryPalette.CopyFormat.HEX), "Copy failed");
                String clipboard = game.keyboardHandler.getClipboard();
                LOGGER.info("Palette smoke clipboard {}", clipboard.replace('\n', ' '));
                require(clipboard.lines().count() == 5 && clipboard.startsWith("#"), "Clipboard did not hold five hex colors");
                ObservatoryPalette.setMode(ObservatoryPalette.Mode.PALETTES);
                stage = Stage.PALETTES_SHOWN;
                wait = 20;
            }
            case PALETTES_SHOWN -> shown("PALETTE_PALETTES_SHOWN", Stage.PALETTES_WALL);
            case PALETTES_WALL -> {
                ObservatoryPalette.setPreview(true);
                ObservatoryPalette.setWallStyle(ObservatoryPalette.Mode.PALETTES, WallPattern.Style.PATCHES);
                stage = Stage.PALETTES_WALL_SHOWN;
                wait = 20;
            }
            case PALETTES_WALL_SHOWN -> {
                if (!(game.screen instanceof ObservatoryScreen screen) || largestWall(screen) == null) return;
                shown("PALETTE_PALETTES_WALL_SHOWN", Stage.RELOAD);
            }
            case RELOAD -> {
                ObservatoryPalette.setPreview(false);
                stage = Stage.RELOADED;
                game.reloadResourcePacks();
            }
            case RELOADED -> {
                var status = ObservatoryPalette.catalog();
                if (status.phase() != ObservatoryPalette.Phase.READY) return;
                require(status.total() - status.skipped() == indexedBlocks, "The reload read a different number of blocks");
                checkColors();
                require(ObservatoryPalette.flags().effort("minecraft:gold_block") == Effort.AVOID, "Flags changed on reload");
                mark("PALETTE_RELOADED blocks=" + (status.total() - status.skipped()));
                require(ObservatoryPalette.chooseSource("minecraft:stone"), "No stone");
                game.setScreen(null);
                stage = Stage.KEY_PICK;
                wait = 20;
            }
            case KEY_PICK -> {
                if (game.screen != null || !aimingAtTarget(game)) return;
                mark("PALETTE_KEY_PICK_READY");
                stage = Stage.KEY_PICKED;
            }
            case KEY_PICKED -> {
                if (!(game.screen instanceof ObservatoryScreen)) return;
                var source = ObservatoryPalette.state().source();
                require("minecraft:grass_block".equals(source.block()), "The pick key did not take the aimed block: " + source);
                mark("PALETTE_KEY_PICKED");
                // Nearby focuses its search box, where a digit types; the Inspector has no text box.
                ObservatoryPanel.open(ObservatoryPanel.Tab.INSPECTOR);
                stage = Stage.TAB_KEY;
            }
            case COMPLETE -> {
                try {
                    LOGGER.info("Palette smoke file {}", Files.readString(paletteFile(game)).strip());
                } catch (IOException exception) {
                    throw new AssertionError("Could not read palettes.json", exception);
                }
                mark("PALETTE_COMPLETE");
                stage = Stage.DONE;
            }
            default -> {}
        }
    }

    @SubscribeEvent
    public static void screenRendered(ScreenEvent.Render.Post event) {
        if (!ENABLED || !(event.getScreen() instanceof ObservatoryScreen screen) || wait > 0) return;
        var state = ObservatoryPalette.state();
        var tab = ObservatoryPanel.state().tab();
        switch (stage) {
            case TAB_CLICK -> {
                if (tab == ObservatoryPanel.Tab.NEARBY && ClientSmoke.locate(screen, "Palette", "PALETTE_TAB")) stage = Stage.TAB_OPEN;
            }
            case TAB_OPEN -> {
                if (tab == ObservatoryPanel.Tab.PALETTE && ClientSmoke.locate(screen, "Color or block", "PALETTE_FIELD")) {
                    stage = Stage.TYPE_HEX;
                }
            }
            case TYPE_HEX -> {
                if (state.query().equals("#2E6B5A") && rows(screen) > 0) stage = Stage.HEX_RESULTS;
            }
            case NAME_ROW -> {
                if (!state.query().equals("oak pl") || !firstRowNames(screen, "Oak Planks")) return;
                markRow(screen, 0, "PALETTE_NAME_ROW");
                stage = Stage.NAME_CHOSEN;
            }
            case RESULT_ROW -> {
                if (rows(screen) == 0) return;
                markRow(screen, 0, "PALETTE_RESULT_ROW");
                stage = Stage.ADD_CLICK;
            }
            case ADD_CLICK -> {
                if (PalettePanel.highlighted() != null && ClientSmoke.locate(screen, "Add to palette", "PALETTE_ADD")) {
                    stage = Stage.ADDED;
                }
            }
            case FLAG_CLICK -> {
                flagged = PalettePanel.highlighted();
                if (flagged != null && ClientSmoke.locate(screen, "Flag: none", "PALETTE_FLAG")) stage = Stage.FLAGGED;
            }
            // Avoiding the block can push it out of the results; Flag must still step it on.
            case FLAG_AVOID_CLICK -> {
                if (ClientSmoke.locate(screen, "Flag: avoid", "PALETTE_FLAG_AVOID")) stage = Stage.FLAG_HIDDEN;
            }
            case FLAG_HIDE_CLICK -> {
                if (ClientSmoke.locate(screen, "Flag: hide", "PALETTE_FLAG_HIDE")) stage = Stage.FLAG_CLEARED;
            }
            case FLAGS_CLICK -> {
                if (ClientSmoke.locate(screen, "Flags on", "PALETTE_FLAGS_ON")) stage = Stage.FLAGS_OFF;
            }
            case LOOK_CLICK -> {
                if (ClientSmoke.locate(screen, "Similar look", "PALETTE_LOOK")) stage = Stage.LOOK_CHANGED;
            }
            case PICK_CLICK -> {
                if (ClientSmoke.locate(screen, "Pick block", "PALETTE_PICK")) stage = Stage.WORLD_CLICK;
            }
            case TAB_KEY -> {
                if (tab != ObservatoryPanel.Tab.INSPECTOR) return;
                mark("PALETTE_TAB_KEY_READY");
                stage = Stage.TAB_KEY_OPEN;
            }
            case TAB_KEY_OPEN -> {
                if (tab != ObservatoryPanel.Tab.PALETTE) return;
                mark("PALETTE_TAB_KEY_OPEN");
                stage = Stage.COMPLETE;
                wait = 40;
            }
            default -> {}
        }
    }

    private static void createWorld(Minecraft game) {
        if (!(game.screen instanceof TitleScreen title)) return;
        stage = Stage.WORLD;
        GameRules rules = new GameRules();
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
        var settings = new LevelSettings("Observatory palette smoke", GameType.SURVIVAL, false, Difficulty.PEACEFUL, false,
                rules, WorldDataConfiguration.DEFAULT);
        game.createWorldOpenFlows().createFreshLevel("observatory-palette-smoke", settings, new WorldOptions(0L, false, false),
                registry -> registry.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value()
                        .createWorldDimensions(), title);
    }

    /** A wall of known blocks in front of the player, who looks at its grass block. */
    private static BlockPos installFixture(MinecraftServer server, UUID playerId) {
        var player = server.getPlayerList().getPlayer(playerId);
        if (player == null) throw new IllegalStateException("No player for the palette smoke");
        var level = player.serverLevel();
        var origin = player.blockPosition();
        var wall = List.of(Blocks.RED_WOOL, Blocks.OAK_PLANKS, Blocks.GRASS_BLOCK, Blocks.GLASS, Blocks.WHITE_CONCRETE);
        for (int i = 0; i < wall.size(); i++) {
            for (int dy = 0; dy < 2; dy++) level.setBlockAndUpdate(origin.offset(i - 2, dy, 3), wall.get(i).defaultBlockState());
        }
        BlockPos aimed = origin.offset(0, 1, 3);
        double dy = aimed.getY() + 0.5 - (origin.getY() + player.getEyeHeight());
        double dz = aimed.getZ() - (origin.getZ() + 0.5);
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, dz));
        player.connection.teleport(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5, 0F, pitch);
        return aimed;
    }

    private static boolean aimingAtTarget(Minecraft game) {
        return game.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(target);
    }

    /** Compares in-game face averages with the same vanilla textures averaged outside the game. */
    private static void checkColors() {
        expect("minecraft:white_concrete", BlockSwatch.Face.ALL, 0xCFD5D6);
        expect("minecraft:red_wool", BlockSwatch.Face.ALL, 0xA12823);
        expect("minecraft:stone", BlockSwatch.Face.ALL, 0x7E7E7E);
        expect("minecraft:oak_planks", BlockSwatch.Face.ALL, 0xA58651);
        expect("minecraft:bricks", BlockSwatch.Face.ALL, 0x996559);
        expect("minecraft:oak_log", BlockSwatch.Face.SIDES, 0x715834);
        expect("minecraft:oak_log", BlockSwatch.Face.TOP, 0x9D7E4C);
        var grass = swatch("minecraft:grass_block");
        require(grass.has(Trait.TINTED) && grass.has(Trait.FULL_BLOCK), "Grass traits " + grass.traits());
        var top = ColorMath.toOkLab(grass.top().rgb());
        double hue = Math.toDegrees(top.hue());
        require(top.chroma() > 0.08 && hue > 100 && hue < 160, "Grass top is not green: " + ColorMath.hex(grass.top().rgb()));
        var glass = swatch("minecraft:glass");
        require(glass.has(Trait.CUBE) && !glass.has(Trait.FULL_BLOCK), "Glass traits " + glass.traits());
        require(swatch("minecraft:sand").has(Trait.FALLS), "Sand does not fall");
        require(swatch("minecraft:glowstone").has(Trait.LIGHT), "Glowstone gives no light");
        require(swatch("minecraft:chest").has(Trait.APPROXIMATE), "Chest is not marked approximate");
        var water = swatch("minecraft:water");
        require(!water.has(Trait.ITEM) && water.has(Trait.TINTED), "Water traits " + water.traits());
        require(ObservatoryPalette.colorOf("minecraft:air").isEmpty(), "Air has a color");
        var similar = ObservatoryPalette.similar(0xA58651, SwatchFilter.DEFAULT, 5);
        LOGGER.info("Palette smoke similar {}", similar.stream()
                .map(match -> match.swatch().block() + " " + format(match.deltaE())).toList());
        require(similar.getFirst().swatch().block().equals("minecraft:oak_planks"), "Oak planks did not match its own color");
        var search = ObservatoryPalette.search("oak pl", 3);
        var found = search.stream().map(BlockSwatch::block).toList();
        LOGGER.info("Palette smoke search {}", found);
        // With decorative mods, their "Oak Plank ..." variants rank between the vanilla planks blocks.
        boolean modded = BlockColorCatalog.index().swatches().stream().anyMatch(swatch -> !swatch.vanilla());
        require(modded ? found.getFirst().equals("minecraft:oak_planks")
                        : found.equals(List.of("minecraft:oak_planks", "minecraft:dark_oak_planks", "minecraft:oak_pressure_plate")),
                "Name search for \"oak pl\" found " + found);
        checkLooks();
        checkPatterns();
        mark("PALETTE_COLORS_OK");
    }

    /** Texture patterns measured in game: stone looks like andesite, not like cobblestone or bricks. */
    private static void checkPatterns() {
        var stone = swatch("minecraft:stone").all().pattern();
        require(stone.known(), "Stone has no measured pattern");
        for (String other : List.of("minecraft:andesite", "minecraft:polished_tuff", "minecraft:cobblestone", "minecraft:stone_bricks",
                "minecraft:oak_planks")) {
            LOGGER.info("Palette smoke pattern stone vs {} {}", other, format(stone.distance(swatch(other).all().pattern())));
        }
        require(stone.alike(swatch("minecraft:andesite").all().pattern()), "Stone does not look like andesite");
        require(!stone.alike(swatch("minecraft:cobblestone").all().pattern()), "Stone looks like cobblestone");
        require(!stone.alike(swatch("minecraft:polished_tuff").all().pattern()), "Stone looks like polished tuff's tiles");
        require(!stone.alike(swatch("minecraft:stone_bricks").all().pattern()), "Stone looks like stone bricks");
    }

    /** The starter flags, how an avoided block ranks, hiding, the on/off switch and the saved file. */
    private static void checkFlags() {
        Path file = Minecraft.getInstance().gameDirectory.toPath().resolve("observatory").resolve("block-flags.json");
        require(!Files.exists(file), "block-flags.json was written before any flag changed");
        require(ObservatoryPalette.flags().effort("minecraft:gold_block") == Effort.AVOID, "The starter list does not avoid gold blocks");
        require(ObservatoryPalette.flags().effort("minecraft:bedrock") == Effort.HIDE, "The starter list does not hide bedrock");
        String gold = "minecraft:gold_block";
        int color = swatch(gold).color(BlockSwatch.Face.ALL);
        double penalty = SwatchFilter.AVOID_PENALTY * 100;
        var ranked = ObservatoryPalette.similar(color, ObservatoryPalette.state().filter(), 400);
        int at = -1;
        for (int i = 0; i < ranked.size(); i++) if (ranked.get(i).swatch().block().equals(gold)) at = i;
        require(at >= 0 && ranked.get(at).deltaE() < 0.01, "The avoided gold block was left out or misreported");
        for (int i = 0; i < ranked.size(); i++) {
            var match = ranked.get(i);
            if (ObservatoryPalette.flags().effort(match.swatch().block()) != null) continue;
            require(i < at ? match.deltaE() <= penalty + 1e-6 : i == at || match.deltaE() >= penalty - 1e-6,
                    "An avoided block ranks wrongly against " + match.swatch().block() + " ΔE " + format(match.deltaE()));
        }
        ObservatoryPalette.setEffort(gold, Effort.HIDE);
        require(ObservatoryPalette.similar(color, ObservatoryPalette.state().filter(), 400).stream()
                .noneMatch(match -> match.swatch().block().equals(gold)), "A hidden block was suggested");
        String saved;
        try {
            saved = Files.readString(file);
        } catch (IOException exception) {
            throw new AssertionError("block-flags.json was not written", exception);
        }
        require(saved.contains("\"" + gold + "\":\"hide\""), "block-flags.json does not hold the new flag: " + saved);
        ObservatoryPalette.setFlagsOn(false);
        require(ObservatoryPalette.similar(color, ObservatoryPalette.state().filter(), 1).getFirst().swatch().block().equals(gold),
                "Flags off did not suggest the hidden block");
        ObservatoryPalette.setFlagsOn(true);
        ObservatoryPalette.setEffort(gold, Effort.AVOID);
        mark("PALETTE_FLAGS avoidedRank=" + at + " starter=" + ObservatoryPalette.flags().size());
    }

    /** The flat textures tiles draw: the right side of the block, tinted where the game tints it. */
    private static void checkLooks() {
        var stone = BlockTiles.look("minecraft:stone");
        require(stone.quads(View.SIDE).size() == 1 && stone.quads(View.TOP).size() == 1, "Stone does not show one face per view");
        // A furnace faces north by default, so from the south its side shows, never its front.
        var furnace = BlockTiles.look("minecraft:furnace");
        require(sprites(furnace, View.SIDE).equals(List.of("minecraft:block/furnace_side")), "Furnace side shows " + sprites(furnace, View.SIDE));
        require(sprites(furnace, View.TOP).equals(List.of("minecraft:block/furnace_top")), "Furnace top shows " + sprites(furnace, View.TOP));
        var grass = BlockTiles.look("minecraft:grass_block");
        require(grass.quads(View.TOP).stream().allMatch(quad -> quad.tint() != 0xFFFFFF), "The grass top is not tinted");
        require(sprites(grass, View.SIDE).contains("minecraft:block/grass_block_side_overlay"), "The grass side has no overlay");
        require(BlockTiles.look("minecraft:oak_log").view(BlockSwatch.Face.ALL) == View.SIDE, "A log is not shown from the side");
        require(BlockTiles.look("minecraft:white_carpet").view(BlockSwatch.Face.ALL) == View.TOP, "A carpet is not shown from above");
        require(!BlockTiles.look("minecraft:chest").isEmpty() && BlockTiles.look("minecraft:chest").approximate(), "Chest look");
        require(!BlockTiles.look("minecraft:water").isEmpty(), "Water has no look");
        require(!BlockTiles.look("minecraft:poppy").quads(View.SIDE).isEmpty(), "A flower shows nothing from the side");
        require(BlockTiles.look("minecraft:air").isEmpty(), "Air has a look");
    }

    private static List<String> sprites(BlockLook look, View view) {
        return look.quads(view).stream().map(quad -> quad.sprite().toString()).toList();
    }

    /** Per mod: blocks with colors, and how many of them are approximate or have no item. */
    private static void logNamespaces() {
        var counts = new java.util.TreeMap<String, int[]>();
        for (BlockSwatch swatch : BlockColorCatalog.index().swatches()) {
            int[] count = counts.computeIfAbsent(swatch.namespace(), key -> new int[3]);
            count[0]++;
            if (swatch.has(Trait.APPROXIMATE)) count[1]++;
            if (!swatch.has(Trait.ITEM)) count[2]++;
        }
        counts.forEach((namespace, count) -> LOGGER.info("Palette smoke namespace {} blocks={} approximate={} noItem={}",
                namespace, count[0], count[1], count[2]));
    }

    private static void expect(String block, BlockSwatch.Face face, int rgb) {
        int actual = swatch(block).color(face);
        double difference = ColorMath.deltaE(actual, rgb);
        LOGGER.info("Palette smoke color {} {} {} (dE {})", block, face, ColorMath.hex(actual), format(difference));
        require(difference <= SAME_TEXTURE, block + " " + face + " is " + ColorMath.hex(actual) + ", expected " + ColorMath.hex(rgb));
    }

    private static BlockSwatch swatch(String block) {
        return ObservatoryPalette.colorOf(block).orElseThrow(() -> new AssertionError("No color for " + block));
    }

    private static void shown(String marker, Stage next) {
        mark(marker);
        stage = next;
        wait = SHOT_TICKS;
    }

    private static Path paletteFile(Minecraft game) {
        return game.gameDirectory.toPath().resolve("observatory").resolve("palettes.json");
    }

    private static ObjectSelectionList<?> list(Screen screen) {
        for (var child : screen.children()) {
            if (child instanceof ObjectSelectionList<?> list) return list;
        }
        return null;
    }

    /** The results grid; in Variation, the mix's own tiles. */
    private static TileGrid<?> tiles(Screen screen) {
        for (var child : screen.children()) {
            if (child instanceof TileGrid<?> grid && grid.visible) return grid;
        }
        return null;
    }

    private static List<BlockWall> walls(Screen screen) {
        return screen.children().stream().filter(BlockWall.class::isInstance).map(BlockWall.class::cast).toList();
    }

    private static BlockWall largestWall(Screen screen) {
        return walls(screen).stream().filter(wall -> wall.rows() > 1).findFirst().orElse(null);
    }

    private static int rows(Screen screen) {
        var grid = tiles(screen);
        if (grid != null) return grid.items().size();
        var list = list(screen);
        return list == null ? 0 : list.children().size();
    }

    private static boolean firstRowNames(Screen screen, String name) {
        var grid = tiles(screen);
        if (grid != null) {
            if (grid.items().isEmpty()) return false;
            var text = grid.description(grid.keys().getFirst());
            return text != null && text.getString().startsWith(name);
        }
        var list = list(screen);
        return list != null && !list.children().isEmpty() && list.children().getFirst().getNarration().getString().contains(name);
    }

    /** Logs the window position of a result's middle, the way {@code ClientSmoke} reports a button. */
    private static void markRow(Screen screen, int row, String marker) {
        double x, y;
        var grid = tiles(screen);
        if (grid != null) {
            if (grid.items().size() <= row) throw new AssertionError("No tile " + row);
            int[] center = grid.center(grid.keys().get(row));
            if (center == null) throw new AssertionError("Tile " + row + " is out of view");
            x = center[0];
            y = center[1];
        } else {
            var list = list(screen);
            if (list == null || list.children().size() <= row) throw new AssertionError("No list row " + row);
            y = list.getY() + 4 + row * RowList.ROW_HEIGHT + (RowList.ROW_HEIGHT - 4) / 2.0 - list.getScrollAmount();
            x = list.getRowLeft() + list.getRowWidth() / 2.0;
        }
        var window = Minecraft.getInstance().getWindow();
        mark(marker + " " + (int) (x * window.getScreenWidth() / window.getGuiScaledWidth()) + " "
                + (int) (y * window.getScreenHeight() / window.getGuiScaledHeight()));
    }

    private static void mark(String marker) {
        LOGGER.info("Observatory smoke {}", marker);
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private static void require(boolean condition, String message) {
        if (condition) return;
        LOGGER.error("Observatory smoke PALETTE_FAILED {}", message);
        throw new AssertionError(message);
    }
}
