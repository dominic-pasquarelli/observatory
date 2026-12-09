package dev.observatory.client;

import dev.observatory.api.ObservatoryPalette;
import dev.observatory.api.ObservatoryPanel;
import dev.observatory.client.gui.RowList;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.palette.BlockSwatch;
import dev.observatory.palette.BlockSwatch.Trait;
import dev.observatory.palette.ColorMath;
import dev.observatory.palette.Harmony;
import dev.observatory.palette.SwatchFilter;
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

    private PaletteSmoke() {}

    private enum Stage {
        TITLE, WORLD, FIXTURE, AIM, INDEX, COLORS, TAB_CLICK, TAB_OPEN, TYPE_HEX, HEX_RESULTS, NAME_ROW, NAME_CHOSEN,
        RESULT_ROW, ADD_CLICK, ADDED, PICK_CLICK, WORLD_CLICK, PICKED, GRADIENT, GRADIENT_SHOWN, HARMONY,
        HARMONY_SHOWN, PALETTES, PALETTES_SHOWN, RELOAD, RELOADED, KEY_PICK, KEY_PICKED, TAB_KEY, TAB_KEY_OPEN,
        COMPLETE, DONE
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
                stage = Stage.COLORS;
            }
            case COLORS -> {
                checkColors();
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
                stage = Stage.GRADIENT;
                wait = SHOT_TICKS;
            }
            case GRADIENT -> {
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
            case GRADIENT_SHOWN -> shown("PALETTE_GRADIENT_SHOWN", Stage.HARMONY);
            case HARMONY -> {
                ObservatoryPalette.setMode(ObservatoryPalette.Mode.HARMONY);
                require(ObservatoryPalette.chooseSource("minecraft:red_terracotta"), "No red terracotta");
                ObservatoryPalette.setHarmony(Harmony.TRIADIC);
                stage = Stage.HARMONY_SHOWN;
                wait = 20;
            }
            case HARMONY_SHOWN -> shown("PALETTE_HARMONY_SHOWN", Stage.PALETTES);
            case PALETTES -> {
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
            case PALETTES_SHOWN -> shown("PALETTE_PALETTES_SHOWN", Stage.RELOAD);
            case RELOAD -> {
                stage = Stage.RELOADED;
                game.reloadResourcePacks();
            }
            case RELOADED -> {
                var status = ObservatoryPalette.catalog();
                if (status.phase() != ObservatoryPalette.Phase.READY) return;
                require(status.total() - status.skipped() == indexedBlocks, "The reload read a different number of blocks");
                checkColors();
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
        require(found.equals(List.of("minecraft:oak_planks", "minecraft:dark_oak_planks", "minecraft:oak_pressure_plate")),
                "Name search for \"oak pl\" found " + found);
        mark("PALETTE_COLORS_OK");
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

    private static int rows(Screen screen) {
        var list = list(screen);
        return list == null ? 0 : list.children().size();
    }

    private static boolean firstRowNames(Screen screen, String name) {
        var list = list(screen);
        return list != null && !list.children().isEmpty() && list.children().getFirst().getNarration().getString().contains(name);
    }

    /** Logs the window position of a row's middle, the way {@code ClientSmoke} reports a button. */
    private static void markRow(Screen screen, int row, String marker) {
        var list = list(screen);
        if (list == null || list.children().size() <= row) throw new AssertionError("No list row " + row);
        double y = list.getY() + 4 + row * RowList.ROW_HEIGHT + (RowList.ROW_HEIGHT - 4) / 2.0 - list.getScrollAmount();
        double x = list.getRowLeft() + list.getRowWidth() / 2.0;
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
