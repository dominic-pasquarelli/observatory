package dev.observatory.client;

import dev.observatory.api.ObservatoryPalette;
import dev.observatory.api.ObservatoryPanel;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.client.palette.buildmode.BuildMode;
import dev.observatory.client.palette.buildmode.InstantReplace;
import dev.observatory.client.palette.site.SiteGhosts;
import dev.observatory.client.palette.site.SiteLayerGrid;
import dev.observatory.client.palette.site.SiteSession;
import dev.observatory.client.palette.site.SiteTools;
import dev.observatory.palette.BuildPlan.Entry;
import dev.observatory.palette.site.Material;
import dev.observatory.palette.site.Role;
import dev.observatory.palette.site.SiteLayout;
import dev.observatory.palette.site.SitePlan;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * Test fixture for {@code scripts/site-smoke.sh}: plans a 5 by 5 oak deck with a polished andesite
 * shaft through it, using the Site tab with real clicks, then builds part of it with hand swap and
 * instant replace. Every click, drag and screenshot is done by the script, announced as numbered
 * {@code SITE_DO} lines. Excluded from the distributable JAR.
 */
@EventBusSubscriber(modid = "observatory_debug", value = Dist.CLIENT)
public final class SiteSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("observatory.siteSmoke");
    private static final String SHAFT = "minecraft:polished_andesite", SPRUCE = "minecraft:spruce_planks",
            DARK_OAK = "minecraft:dark_oak_planks", BRICKS = "minecraft:stone_bricks";
    private static final SmokeKit kit = new SmokeKit("SITE");
    private static BlockPos origin;
    private static String expected;
    private static long framesBefore;

    private SiteSmoke() {}

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (ENABLED) kit.tick(Minecraft.getInstance(), "site-smoke", SiteSmoke::plan);
    }

    private static BlockPos at(int dx, int dy, int dz) { return origin.offset(dx, dy, dz); }

    private static void click(String label) {
        kit.add(game -> {
            var button = SmokeKit.button(game.screen, label);
            if (button == null) return false;
            kit.act("click " + SmokeKit.middle(button));
            return true;
        });
    }

    /** Aims at a block face, then asks the script for a click with {@code button}. */
    private static void clickBlock(BlockPos[] spot, Direction face, String button) {
        kit.add(game -> game.screen == null && SmokeKit.aimAt(game, spot[0], face));
        kit.add(game -> {
            kit.act(button);
            return true;
        });
    }

    private static String blockAt(Minecraft game, BlockPos pos) {
        return SmokeKit.server(game, level -> BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString());
    }

    private static String planned(BlockPos pos) {
        SiteLayout layout = SiteSession.layout();
        int index = layout.box().index(pos.getX(), pos.getY(), pos.getZ());
        Entry entry = index < 0 ? null : layout.block(index);
        return entry == null ? null : entry.block();
    }

    private static void plan() {
        kit.add(game -> game.screen == null && game.player != null && game.getSingleplayerServer() != null
                && ObservatoryPalette.catalog().phase() != null);
        kit.add(game -> {
            kit.playerId = game.player.getUUID();
            origin = SmokeKit.server(game, SiteSmoke::installFixture);
            ObservatoryPalette.buildCatalog();
            return true;
        });
        kit.add(game -> ObservatoryPalette.catalog().phase() == ObservatoryPalette.Phase.READY);
        kit.add(game -> ObservatoryPanel.open(ObservatoryPanel.Tab.SITE));
        kit.add(game -> game.screen instanceof ObservatoryScreen && SiteSession.plan() == null);
        kit.add(game -> {
            kit.act("shot site-empty");
            return true;
        });

        // Mark the deck's corners from the panel.
        click("New site");
        kit.add(game -> game.screen == null && SiteTools.tool() == SiteTools.Tool.CORNERS);
        BlockPos[] corner = {null};
        kit.add(game -> {
            corner[0] = at(-2, -1, -2);
            return true;
        });
        clickBlock(corner, Direction.UP, "left");
        kit.add(game -> SiteTools.message() != null && SiteTools.message().startsWith("First corner"));
        kit.add(game -> {
            corner[0] = at(2, -1, 2);
            return true;
        });
        clickBlock(corner, Direction.UP, "left");
        kit.add(game -> game.screen instanceof ObservatoryScreen && SiteSession.plan() != null && SiteSession.layout() != null);
        kit.add(game -> {
            SitePlan plan = SiteSession.plan();
            if (plan.box().volume() != 25 || !plan.frame().equals("world:minecraft:overworld")) {
                throw new AssertionError("Marked " + plan.box() + " in " + plan.frame());
            }
            kit.log("SITE_MARKED " + plan.box() + " in " + plan.frame());
            return true;
        });

        // Keep the shaft by clicking it.
        click("Pick blocks to keep");
        kit.add(game -> game.screen == null && SiteTools.tool() == SiteTools.Tool.KEEP);
        kit.add(game -> {
            corner[0] = at(1, -1, 1);
            return true;
        });
        clickBlock(corner, Direction.UP, "left");
        kit.add(game -> SiteSession.plan().keep().contains(SHAFT));
        kit.add(game -> {
            kit.act("right");
            return true;
        });
        kit.add(game -> game.screen instanceof ObservatoryScreen && SiteTools.tool() == SiteTools.Tool.NONE);
        kit.add(game -> {
            kit.log("SITE_KEPT " + SiteSession.plan().keep());
            kit.act("shot site-area");
            return true;
        });

        // Style: Base from the Palette tab with a real click, the rest set directly.
        click("Style");
        kit.add(game -> {
            PalettePanel.setMode(ObservatoryPalette.Mode.MATCH);
            PalettePanel.chooseSource(SPRUCE);
            PalettePanel.highlight(SPRUCE);
            return game.screen instanceof ObservatoryScreen;
        });
        click("Take from Palette");
        kit.add(game -> SiteSession.plan().guide().materials().get(Role.BASE) instanceof Material.Single single
                && single.block().block().equals(SPRUCE));
        kit.add(game -> {
            SiteSession.edit(plan -> plan.withGuide(plan.guide()
                    .withMaterial(Role.TRIM, new Material.Single(new Entry(DARK_OAK, 0x3F2D19)))
                    .withMaterial(Role.ACCENT, new Material.Single(new Entry(BRICKS, 0x7A7A7A)))));
            return true;
        });
        kit.add(game -> {
            SiteLayout layout = SiteSession.layout();
            if (layout.kept() != 1 || layout.count(Role.ACCENT) != 8 || layout.toPlace() != 24) {
                throw new AssertionError("Layout kept " + layout.kept() + ", accent " + layout.count(Role.ACCENT) + ", to place "
                        + layout.toPlace() + "; wanted 1, 8 and 24");
            }
            kit.log("SITE_LAYOUT kept 1 · accent 8 · trim " + layout.count(Role.TRIM) + " · base " + layout.count(Role.BASE)
                    + " · to place 24");
            return true;
        });
        kit.pause(5);
        kit.add(game -> {
            kit.act("shot site-style");
            return true;
        });

        // Paint a row on the layer editor with a drag.
        click("Paint");
        click("Detail");
        kit.add(game -> SiteTools.brush().label().equals("Detail"));
        kit.add(game -> {
            var grid = SmokeKit.widget(game.screen, child -> child instanceof SiteLayerGrid);
            if (grid == null) return false;
            // A 5 by 5 floor: 16-pixel cells centred in the grid, the middle row (z = origin) third from the top.
            int cell = Math.min(16, Math.min(grid.getWidth() / 5, (grid.getHeight() - 11) / 5));
            double left = grid.getX() + (grid.getWidth() - cell * 5) / 2.0, top = grid.getY() + (grid.getHeight() - 11 - cell * 5) / 2.0;
            double y = top + 2.5 * cell;
            kit.act("drag " + SmokeKit.point(left + 0.5 * cell, y) + " " + SmokeKit.point(left + 4.5 * cell, y));
            return true;
        });
        kit.add(game -> SiteSession.plan().paint().size() >= 4);
        kit.add(game -> {
            kit.log("SITE_PAINTED " + SiteSession.plan().paint().size() + " cells with Detail on the layer editor");
            kit.act("shot site-paint");
            return true;
        });

        // Build: arm build mode with the site and leave the panel.
        click("Build");
        click("Build this site");
        kit.add(game -> BuildMode.active() && BuildMode.plan().bounded());
        kit.add(game -> {
            InstantReplace.setEnabled(false);
            framesBefore = SiteGhosts.frames();
            return true;
        });
        click("Done");
        kit.add(game -> game.screen == null);
        kit.add(game -> {
            game.player.getInventory().selected = 1;
            return SmokeKit.aimAt(game, at(-1, -1, -1), Direction.UP);
        });
        kit.pause(20);
        kit.add(game -> {
            if (SiteGhosts.shown() == 0 || SiteGhosts.frames() <= framesBefore) return false;
            kit.log("SITE_GHOSTS " + SiteGhosts.shown() + " ghosts drawn over " + (SiteGhosts.frames() - framesBefore) + " frames");
            kit.act("shot site-ghosts");
            return true;
        });

        // Break a base block, then place into the hole: hand swap picks spruce.
        BlockPos[] spot = {null};
        kit.add(game -> {
            spot[0] = at(-1, -1, -1);
            return true;
        });
        clickBlock(spot, Direction.UP, "left");
        kit.add(game -> blockAt(game, spot[0]).equals("minecraft:air"));
        kit.add(game -> {
            expected = planned(spot[0]);
            spot[0] = at(-1, -2, -1);
            // Hand swap acts while the player holds one of the plan's blocks.
            game.player.getInventory().selected = 0;
            return expected != null;
        });
        clickBlock(spot, Direction.UP, "right");
        kit.add(game -> {
            String now = blockAt(game, at(-1, -1, -1));
            if (now.equals("minecraft:air")) return false;
            if (!now.equals(expected)) throw new AssertionError("Placed " + now + " in the site, wanted " + expected);
            kit.log("SITE_PLACED " + at(-1, -1, -1).toShortString() + " " + now + " by hand swap");
            return true;
        });

        // Instant replace refills a trim block with the planned one, and leaves a block outside the site empty.
        kit.add(game -> {
            InstantReplace.setEnabled(true);
            game.player.getInventory().selected = 1;
            spot[0] = at(-2, -1, -1);
            expected = planned(spot[0]);
            return expected != null;
        });
        clickBlock(spot, Direction.UP, "left");
        kit.add(game -> {
            String now = blockAt(game, spot[0]);
            if (now.equals("minecraft:oak_planks") || now.equals("minecraft:air")) return false;
            if (!now.equals(expected)) throw new AssertionError("Refilled with " + now + ", wanted " + expected);
            kit.log("SITE_REFILLED " + spot[0].toShortString() + " " + now);
            return true;
        });
        kit.add(game -> {
            game.player.getInventory().selected = 1;
            spot[0] = at(-3, -1, -1);
            return true;
        });
        clickBlock(spot, Direction.UP, "left");
        kit.pause(20);
        kit.add(game -> {
            String now = blockAt(game, spot[0]);
            if (!now.equals("minecraft:air")) throw new AssertionError("Outside the site " + spot[0].toShortString() + " is " + now);
            kit.log("SITE_OUTSIDE " + spot[0].toShortString() + " left empty");
            return true;
        });

        kit.pause(15);
        kit.add(game -> {
            var progress = SiteTools.progress();
            if (progress == null || progress.done() < 2) return false;
            Path sites = game.gameDirectory.toPath().resolve("observatory").resolve("sites");
            boolean saved;
            try (var files = Files.list(sites)) {
                saved = files.anyMatch(path -> path.toString().endsWith(".json"));
            } catch (java.io.IOException failure) {
                saved = false;
            }
            if (!saved) throw new AssertionError("No site file under " + sites);
            kit.log("SITE_PROGRESS " + progress.done() + " of " + progress.planned() + " in place · saved under " + sites.getFileName());
            kit.act("shot site-built");
            return true;
        });
        // The script stops at SITE_COMPLETE, so give it time to take the last screenshot first.
        kit.pause(40);
        kit.add(game -> {
            kit.log("SITE_COMPLETE");
            return true;
        });
    }

    /** A 5 by 5 oak deck under the player with a polished andesite shaft, one oak block outside it, and a kit with the style's blocks. */
    private static BlockPos installFixture(ServerLevel level) {
        var player = kit.player(level);
        BlockPos feet = player.blockPosition();
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                for (int dy = 0; dy <= 3; dy++) level.setBlockAndUpdate(feet.offset(dx, dy, dz), Blocks.AIR.defaultBlockState());
                boolean deck = Math.abs(dx) <= 2 && Math.abs(dz) <= 2;
                // Oak just outside the deck too, so one click breaks it when the smoke checks nothing refills there.
                boolean outsideOak = dx == -3 && dz == -1;
                var floor = outsideOak ? Blocks.OAK_PLANKS : !deck ? Blocks.GRASS_BLOCK
                        : dx == 1 && dz == 1 ? Blocks.POLISHED_ANDESITE : Blocks.OAK_PLANKS;
                level.setBlockAndUpdate(feet.offset(dx, -1, dz), floor.defaultBlockState());
            }
        }
        var inventory = player.getInventory();
        inventory.clearContent();
        inventory.setItem(0, new ItemStack(Items.SPRUCE_PLANKS, 4));
        var axe = new ItemStack(Items.NETHERITE_AXE);
        axe.enchant(level.registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.EFFICIENCY), 5);
        inventory.setItem(1, axe);
        inventory.setItem(12, new ItemStack(Items.DARK_OAK_PLANKS, 20));
        inventory.setItem(20, new ItemStack(Items.STONE_BRICKS, 20));
        inventory.setItem(30, new ItemStack(Items.SPRUCE_PLANKS, 20));
        // Haste X with an Efficiency V netherite axe breaks planks and grass in one click.
        player.addEffect(new MobEffectInstance(MobEffects.DIG_SPEED, 20 * 60 * 10, 9, false, false));
        player.connection.teleport(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0F, 60F);
        return feet;
    }
}
