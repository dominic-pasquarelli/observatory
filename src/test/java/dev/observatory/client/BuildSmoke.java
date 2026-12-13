package dev.observatory.client;

import dev.observatory.api.ObservatoryPalette;
import dev.observatory.api.ObservatoryPanel;
import dev.observatory.client.gui.SwatchButton;
import dev.observatory.client.palette.ColorPickerScreen;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.client.palette.buildmode.BuildInput;
import dev.observatory.client.palette.buildmode.BuildMode;
import dev.observatory.client.palette.buildmode.HandSwap;
import dev.observatory.client.palette.buildmode.InstantReplace;
import dev.observatory.palette.BuildPlan;
import dev.observatory.palette.BuildStock;
import dev.observatory.palette.ColorChoice;
import dev.observatory.palette.ColorMath;
import dev.observatory.palette.GradientSpan;
import dev.observatory.palette.Hsv;
import dev.observatory.palette.WallPattern.Style;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Test fixture for {@code scripts/build-smoke.sh}: drives Palette build mode, instant replace and the
 * color picker in a real client. The fixture aims the player and checks results on the integrated
 * server; every click, drag and screenshot is done by the script with real input, announced here as
 * numbered {@code BUILD_DO} lines. Excluded from the distributable JAR.
 */
@EventBusSubscriber(modid = "observatory_debug", value = Dist.CLIENT)
public final class BuildSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("observatory.buildSmoke");
    private static final Logger LOGGER = LoggerFactory.getLogger(BuildSmoke.class);
    private static final int TIMEOUT_TICKS = 200;
    private static final String ANDESITE = "minecraft:andesite", DIORITE = "minecraft:diorite", GRANITE = "minecraft:granite";
    private static final List<BuildPlan.Entry> STONES = List.of(new BuildPlan.Entry(ANDESITE, 0x888888),
            new BuildPlan.Entry(DIORITE, 0xBCBCBC), new BuildPlan.Entry(GRANITE, 0x956755));

    private interface Step { boolean run(Minecraft game); }

    /** Ground cells kept free for the gradient, as offsets from the player's feet. */
    private static final List<BlockPos> GRADIENT_CELLS = List.of(new BlockPos(-3, 0, 1), new BlockPos(-2, 0, 1), new BlockPos(-1, 0, 1));
    private static final List<Step> steps = new ArrayList<>();
    private static int index, waited, sequence;
    private static boolean started;
    private static UUID playerId;
    private static BlockPos origin;
    // What the current check expects
    private static BlockPos expectAt;
    private static String expectBlock;
    private static Map<String, Integer> countsBefore;
    private static int placed, refilled;
    private static int pickedColor;

    private BuildSmoke() {}

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (!ENABLED) return;
        Minecraft game = Minecraft.getInstance();
        if (game.getOverlay() != null) return;
        if (!started) {
            if (!(game.screen instanceof TitleScreen title)) return;
            started = true;
            plan();
            createWorld(game, title);
            return;
        }
        if (index >= steps.size()) return;
        try {
            if (steps.get(index).run(game)) {
                index++;
                waited = 0;
            } else if (++waited > TIMEOUT_TICKS) {
                throw new AssertionError("Step " + index + " timed out");
            }
        } catch (Throwable failure) {
            LOGGER.error("Observatory smoke BUILD_FAILED {}", failure.toString(), failure);
            index = steps.size();
        }
    }

    // The steps

    private static void plan() {
        steps.add(game -> game.screen == null && game.player != null && game.getSingleplayerServer() != null
                && ObservatoryPalette.catalog().phase() != null);
        steps.add(game -> {
            playerId = game.player.getUUID();
            origin = server(game, level -> installFixture(level));
            ObservatoryPalette.buildCatalog();
            return true;
        });
        steps.add(game -> ObservatoryPalette.catalog().phase() == ObservatoryPalette.Phase.READY);

        // The color picker, opened from the swatch beside the search field.
        steps.add(game -> {
            PalettePanel.setMode(ObservatoryPalette.Mode.MATCH);
            PalettePanel.setSource(ColorChoice.hex(0x808080));
            return ObservatoryPanel.open(ObservatoryPanel.Tab.PALETTE);
        });
        steps.add(game -> {
            if (!(game.screen instanceof ObservatoryScreen screen)) return false;
            var swatch = widget(screen, child -> child instanceof SwatchButton);
            if (swatch == null) return false;
            act("click " + point(swatch.getX() + swatch.getWidth() / 2.0, swatch.getY() + swatch.getHeight() / 2.0));
            return true;
        });
        steps.add(game -> game.screen instanceof ColorPickerScreen);
        steps.add(game -> {
            var picker = (ColorPickerScreen) game.screen;
            // Drag across the saturation and value square, from its middle to near its top-right corner.
            int left = (picker.width - 320) / 2 + 8, top = (picker.height - 240) / 2 + 26;
            act("drag " + point(left + 64, top + 64) + " " + point(left + 120, top + 8));
            return true;
        });
        // The script drags in several moves, so wait for the end point (near the top-right corner) rather than the first change.
        steps.add(game -> game.screen instanceof ColorPickerScreen picker
                && Hsv.of(picker.rgb()).saturation() > 0.85 && Hsv.of(picker.rgb()).value() > 0.85
                && PalettePanel.source().rgb() == picker.rgb() && !picker.closest().isEmpty());
        steps.add(game -> {
            var picker = (ColorPickerScreen) game.screen;
            pickedColor = picker.rgb();
            log("BUILD_PICKER live " + ColorMath.hex(pickedColor) + " closest " + picker.closest().getFirst().swatch().block());
            act("shot picker");
            return true;
        });
        steps.add(game -> {
            var done = widget(game.screen, child -> child instanceof AbstractWidget w && w.getMessage().getString().equals("Done"));
            if (done == null) return false;
            pickedColor = ((ColorPickerScreen) game.screen).rgb();
            act("click " + point(done.getX() + done.getWidth() / 2.0, done.getY() + done.getHeight() / 2.0));
            return true;
        });
        steps.add(game -> game.screen instanceof ObservatoryScreen && PalettePanel.source().rgb() == pickedColor
                && PalettePanel.query().equalsIgnoreCase(ColorMath.hex(pickedColor)));
        steps.add(game -> {
            log("BUILD_PICKER_DONE panel back with " + PalettePanel.query());
            return true;
        });

        // The Build button in Variation arms build mode and closes the panel.
        steps.add(game -> {
            PalettePanel.chooseSource(ANDESITE);
            PalettePanel.setMode(ObservatoryPalette.Mode.VARIATION);
            return true;
        });
        steps.add(game -> {
            if (!(game.screen instanceof ObservatoryScreen screen) || PalettePanel.mix().members().isEmpty()) return false;
            var build = widget(screen, child -> child instanceof AbstractWidget w && w.getMessage().getString().equals("Build") && w.active);
            if (build == null) return false;
            act("shot variation-build");
            act("click " + point(build.getX() + build.getWidth() / 2.0, build.getY() + build.getHeight() / 2.0));
            return true;
        });
        steps.add(game -> game.screen == null && BuildMode.active() && BuildMode.plan().name().startsWith("Mix for"));
        steps.add(game -> {
            log("BUILD_ARMED from panel: " + BuildMode.plan().name() + " with " + BuildMode.plan().shares().keySet());
            // A known plan from here on, so the expected blocks do not depend on which blocks Variation suggests.
            BuildMode.arm(BuildPlan.mix("Smoke mix", STONES, List.of(50, 25, 25), Style.SCATTER, 11, 0.5));
            game.player.getInventory().selected = 0;
            return true;
        });

        // Hand swap: right-click the ground in front of the player, several times.
        // Outer cells first, so the aim line to a later cell never clips a block just placed beside it.
        for (int dx : new int[] {3, -2, 2, -1, 1, 0}) placeOnGround(dx, 2);
        steps.add(game -> {
            String hud = String.join(" | ", BuildInput.hud(1, 2, 3).stream().map(BuildInput.Line::text).toList());
            log("BUILD_HUD " + hud);
            if (!hud.contains("Low: ")) throw new AssertionError("No low-stock line in the HUD: " + hud);
            act("shot build-hud");
            return true;
        });

        // A block that ran out gives way to the closest carried one.
        steps.add(game -> {
            server(game, level -> {
                var inventory = player(level).getInventory();
                for (int i = 0; i < inventory.getContainerSize(); i++) if (inventory.getItem(i).is(Items.GRANITE)) inventory.setItem(i, ItemStack.EMPTY);
                return null;
            });
            return true;
        });
        steps.add(game -> !HandSwap.counts(game.player.getInventory()).containsKey(GRANITE));
        placeWhereWanted(GRANITE);

        // Instant replace: break stone in the wall with the pickaxe held.
        steps.add(game -> {
            InstantReplace.setEnabled(true);
            game.player.getInventory().selected = 1;
            return true;
        });
        breakInWall(-1, 1, true);
        breakInWall(0, 1, false);
        breakInWall(1, 1, true);
        breakInWall(1, 2, true);
        steps.add(game -> {
            log("BUILD_REPLACE target " + InstantReplace.target() + ", refilled " + refilled);
            act("shot replace");
            InstantReplace.setEnabled(false);
            return true;
        });
        pause(60);

        // The Gradient tab's build row, laid by thickness, for the screenshot.
        steps.add(game -> {
            BuildMode.setSpanKind(BuildMode.SpanKind.THICKNESS);
            PalettePanel.setMode(ObservatoryPalette.Mode.GRADIENT);
            return ObservatoryPanel.open(ObservatoryPanel.Tab.PALETTE);
        });
        steps.add(game -> {
            if (!(game.screen instanceof ObservatoryScreen screen)) return false;
            if (widget(screen, child -> child instanceof AbstractWidget w && w.getMessage().getString().equals("Mark start")) == null) return false;
            act("shot gradient-row");
            return true;
        });
        // The script waits a second before each screenshot and has no reply, so give it time before closing the panel.
        pause(60);
        steps.add(game -> {
            game.setScreen(null);
            return true;
        });
        steps.add(game -> game.screen == null);

        // A gradient with a step thickness, built upward one block at a time.
        steps.add(game -> {
            server(game, level -> {
                player(level).getInventory().add(new ItemStack(Items.GRANITE, 16));
                return null;
            });
            BlockPos start = origin.offset(GRADIENT_CELLS.getFirst());
            BuildMode.setSpanKind(BuildMode.SpanKind.THICKNESS);
            BuildMode.setDirection(GradientSpan.Direction.EAST);
            BuildMode.setThickness(1);
            BuildMode.setAnchor(BuildMode.Anchor.START, new GradientSpan.Point(start.getX(), start.getY(), start.getZ()));
            BuildMode.arm(BuildPlan.gradient("Smoke gradient", STONES, Style.BANDS, 1, BuildMode.span()));
            game.player.getInventory().selected = 0;
            return true;
        });
        steps.add(game -> HandSwap.counts(game.player.getInventory()).containsKey(GRANITE));
        for (int step = 0; step < 3; step++) gradientStep(GRADIENT_CELLS.get(step), STONES.get(step).block());

        // Creative hands over blocks it does not carry.
        steps.add(game -> {
            server(game, level -> {
                var player = player(level);
                player.setGameMode(GameType.CREATIVE);
                var inventory = player.getInventory();
                inventory.clearContent();
                inventory.setItem(0, new ItemStack(Items.ANDESITE));
                return null;
            });
            return true;
        });
        steps.add(game -> game.player.getAbilities().instabuild && HandSwap.counts(game.player.getInventory()).keySet().equals(java.util.Set.of(ANDESITE)));
        steps.add(game -> {
            BuildMode.arm(BuildPlan.mix("Smoke mix", STONES, List.of(50, 25, 25), Style.SCATTER, 11, 0.5));
            game.player.getInventory().selected = 0;
            return true;
        });
        placeWhereWanted(DIORITE);
        steps.add(game -> {
            log("BUILD_COMPLETE placed " + placed + ", refilled " + refilled);
            return true;
        });
    }

    private static void pause(int ticks) {
        int[] left = {ticks};
        steps.add(game -> --left[0] <= 0);
    }

    /** Right-clicks the top of the ground block at this offset and checks what was placed above it. */
    private static void placeOnGround(int dx, int dz) {
        steps.add(game -> aimAt(game, origin.offset(dx, -1, dz), Direction.UP));
        steps.add(game -> {
            expectFor(game, origin.offset(dx, 0, dz));
            act("right");
            return true;
        });
        steps.add(BuildSmoke::checkPlaced);
    }

    /** Finds a spot on the ground or on a placed block near the player where the plan wants {@code block}, and places there. */
    private static void placeWhereWanted(String block) {
        BlockPos[] spot = new BlockPos[1];
        steps.add(game -> {
            var plan = BuildMode.plan();
            // In front first, then behind the player; a quarter share can miss the few cells in front.
            for (int y = 0; y <= 1 && spot[0] == null; y++) {
                for (int dz : new int[] {1, 2, -1, -2}) {
                    if (spot[0] != null) break;
                    for (int dx = -3; dx <= 3; dx++) {
                        BlockPos at = origin.offset(dx, y, dz);
                        // Keep clear of the gradient's cells and the cell beside them, so no block blocks the aim to them later.
                        if (y == 0 && dz == 1 && dx <= 0) continue;
                        if (!game.level.getBlockState(at).isAir() || game.level.getBlockState(at.below()).isAir()) continue;
                        int wanted = plan.wanted(at.getX(), at.getY(), at.getZ());
                        if (wanted >= 0 && plan.entries().get(wanted).block().equals(block) && aimable(game, at.below(), Direction.UP)) {
                            spot[0] = at;
                            break;
                        }
                    }
                }
            }
            if (spot[0] == null) throw new AssertionError("No spot in reach wants " + block);
            return true;
        });
        steps.add(game -> aimAt(game, spot[0].below(), Direction.UP));
        steps.add(game -> {
            expectFor(game, spot[0]);
            act("right");
            return true;
        });
        steps.add(BuildSmoke::checkPlaced);
    }

    /** Places on the ground cell at this offset from the feet and expects the gradient's {@code block} there. */
    private static void gradientStep(BlockPos cell, String block) {
        steps.add(game -> aimAt(game, origin.offset(cell).below(), Direction.UP));
        steps.add(game -> {
            expectFor(game, origin.offset(cell));
            if (!expectBlock.equals(block)) throw new AssertionError("Gradient cell " + cell.toShortString() + " wants " + expectBlock + ", not " + block);
            act("right");
            return true;
        });
        steps.add(BuildSmoke::checkPlaced);
    }

    /** Left-clicks the wall block at this offset; it should be refilled, or left empty for the ore. */
    private static void breakInWall(int dx, int dy, boolean refill) {
        BlockPos[] spot = new BlockPos[1];
        steps.add(game -> {
            spot[0] = origin.offset(dx, dy, 3);
            return aimAt(game, spot[0], Direction.NORTH);
        });
        steps.add(game -> {
            if (refill) expectFor(game, spot[0]);
            act("left");
            return true;
        });
        steps.add(game -> {
            Block now = server(game, level -> level.getBlockState(spot[0]).getBlock());
            String id = BuiltInRegistries.BLOCK.getKey(now).toString();
            if (!refill) {
                if (now != Blocks.AIR) return false;
                log("BUILD_GAP " + spot[0].toShortString() + " left empty after breaking the ore");
                return true;
            }
            if (now == Blocks.STONE || now == Blocks.AIR) return false;
            if (!id.equals(expectBlock)) throw new AssertionError("Refilled " + spot[0].toShortString() + " with " + id + ", wanted " + expectBlock);
            if (game.player.getInventory().selected != 1 || !game.player.getInventory().getItem(1).is(Items.NETHERITE_PICKAXE)) {
                throw new AssertionError("The pickaxe is not back in hand after the refill");
            }
            refilled++;
            log("BUILD_REFILLED " + spot[0].toShortString() + " " + id + " · pickaxe back in hand");
            return true;
        });
    }

    /** Records which block should appear at {@code at}, from the plan and what the player carries. */
    private static void expectFor(Minecraft game, BlockPos at) {
        var plan = BuildMode.plan();
        int wanted = plan.wanted(at.getX(), at.getY(), at.getZ());
        countsBefore = HandSwap.counts(game.player.getInventory());
        int entry = game.player.getAbilities().instabuild ? wanted
                : BuildStock.choose(plan, wanted, block -> countsBefore.getOrDefault(block, 0)).entry();
        expectAt = at;
        expectBlock = plan.entries().get(entry).block();
    }

    private static boolean checkPlaced(Minecraft game) {
        Block now = server(game, level -> level.getBlockState(expectAt).getBlock());
        if (now == Blocks.AIR) return false;
        String id = BuiltInRegistries.BLOCK.getKey(now).toString();
        if (!id.equals(expectBlock)) throw new AssertionError("Placed " + id + " at " + expectAt.toShortString() + ", wanted " + expectBlock);
        var inventory = game.player.getInventory();
        if (!game.player.getAbilities().instabuild) {
            if (!inventory.getItem(1).is(Items.NETHERITE_PICKAXE)) throw new AssertionError("The pickaxe left its hotbar slot");
            int before = countsBefore.getOrDefault(id, 0), after = HandSwap.counts(inventory).getOrDefault(id, 0);
            if (after != before - 1) return false;
        }
        placed++;
        var plan = BuildMode.plan();
        String wanted = plan.entries().get(plan.wanted(expectAt.getX(), expectAt.getY(), expectAt.getZ())).block();
        log("BUILD_PLACED " + expectAt.toShortString() + " " + id + (wanted.equals(id) ? "" : " in place of " + wanted + ", which ran out"));
        return true;
    }

    // World and aiming

    private static void createWorld(Minecraft game, TitleScreen title) {
        GameRules rules = new GameRules();
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
        var settings = new LevelSettings("Observatory build smoke", GameType.SURVIVAL, false, Difficulty.PEACEFUL, false,
                rules, WorldDataConfiguration.DEFAULT);
        game.createWorldOpenFlows().createFreshLevel("observatory-build-smoke", settings, new WorldOptions(0L, false, false),
                registry -> registry.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT).value()
                        .createWorldDimensions(), title);
    }

    private static ServerPlayer player(ServerLevel level) {
        var player = level.getServer().getPlayerList().getPlayer(playerId);
        if (player == null) throw new IllegalStateException("No player for the build smoke");
        return player;
    }

    /** A stone wall with one coal ore three blocks south, and a survival kit with the plan's blocks off the hotbar. */
    private static BlockPos installFixture(ServerLevel level) {
        var player = player(level);
        BlockPos feet = player.blockPosition();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = 0; dy <= 3; dy++) {
                for (int dz = 1; dz <= 3; dz++) level.setBlockAndUpdate(feet.offset(dx, dy, dz), Blocks.AIR.defaultBlockState());
                level.setBlockAndUpdate(feet.offset(dx, dy, 3), (dx == 0 && dy == 1 ? Blocks.COAL_ORE : Blocks.STONE).defaultBlockState());
            }
        }
        var inventory = player.getInventory();
        inventory.clearContent();
        inventory.setItem(0, new ItemStack(Items.ANDESITE, 8));
        var pickaxe = new ItemStack(Items.NETHERITE_PICKAXE);
        pickaxe.enchant(level.registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.EFFICIENCY), 5);
        inventory.setItem(1, pickaxe);
        inventory.setItem(12, new ItemStack(Items.DIORITE, 20));
        inventory.setItem(20, new ItemStack(Items.GRANITE, 20));
        inventory.setItem(30, new ItemStack(Items.ANDESITE, 4));
        // Haste X with Efficiency V netherite breaks stone and coal ore in one click (speed 105 against 30 × hardness 3).
        player.addEffect(new MobEffectInstance(MobEffects.DIG_SPEED, 20 * 60 * 10, 9, false, false));
        player.connection.teleport(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0F, 30F);
        return feet;
    }

    /** Turns the player to look at the middle of {@code block}'s {@code face}; true once the game reports that aim. */
    /** Whether a look at this face's middle reaches it within reach, with nothing placed in the way. */
    private static boolean aimable(Minecraft game, BlockPos block, Direction face) {
        Vec3 target = Vec3.atCenterOf(block).add(Vec3.atLowerCornerOf(face.getNormal()).scale(0.49));
        Vec3 eye = game.player.getEyePosition();
        if (eye.distanceTo(target) > game.player.blockInteractionRange() - 0.25) return false;
        Vec3 past = target.add(target.subtract(eye).normalize().scale(0.25));
        BlockHitResult hit = game.level.clip(new ClipContext(eye, past, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, game.player));
        return hit.getType() == HitResult.Type.BLOCK && hit.getBlockPos().equals(block) && hit.getDirection() == face;
    }

    private static boolean aimAt(Minecraft game, BlockPos block, Direction face) {
        var player = game.player;
        Vec3 target = Vec3.atCenterOf(block).add(Vec3.atLowerCornerOf(face.getNormal()).scale(0.49));
        Vec3 eye = player.getEyePosition();
        Vec3 d = target.subtract(eye);
        float yaw = (float) (Math.toDegrees(Math.atan2(d.z, d.x)) - 90);
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.yRotO = yaw;
        player.xRotO = pitch;
        return game.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && hit.getBlockPos().equals(block) && hit.getDirection() == face;
    }

    private static <T> T server(Minecraft game, Function<ServerLevel, T> query) {
        var server = game.getSingleplayerServer();
        return server.submit(() -> query.apply(server.overworld())).join();
    }

    // Talking to the script

    private static AbstractWidget widget(Screen screen, Predicate<Object> test) {
        for (var child : screen.children()) if (test.test(child) && child instanceof AbstractWidget widget) return widget;
        return null;
    }

    private static String point(double x, double y) {
        var window = Minecraft.getInstance().getWindow();
        return (int) (x * window.getScreenWidth() / window.getGuiScaledWidth()) + " "
                + (int) (y * window.getScreenHeight() / window.getGuiScaledHeight());
    }

    private static void act(String action) { log("BUILD_DO " + sequence++ + " " + action); }

    private static void log(String text) { LOGGER.info("Observatory smoke {}", text); }

}
