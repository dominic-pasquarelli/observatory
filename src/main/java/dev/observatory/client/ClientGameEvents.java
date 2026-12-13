package dev.observatory.client;

import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.client.palette.buildmode.BuildInput;
import dev.observatory.client.palette.site.SiteGhosts;
import dev.observatory.client.palette.site.SiteSession;
import dev.observatory.client.palette.site.SiteTools;
import dev.observatory.client.palette.buildmode.BuildMode;
import dev.observatory.client.palette.buildmode.HandSwap;
import dev.observatory.client.palette.buildmode.InstantReplace;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.event.TagsUpdatedEvent;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = "observatory_debug", value = Dist.CLIENT)
public final class ClientGameEvents {
    private ClientGameEvents() {}

    @SubscribeEvent
    public static void commands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("observatory")
                .executes(context -> {
                    Minecraft.getInstance().execute(ClientState::openScreen);
                    return 1;
                })
                .then(Commands.literal("export").executes(context -> {
                    Minecraft.getInstance().execute(ClientSnapshotExport::request);
                    return 1;
                }))
                .then(Commands.literal("navigation").executes(context -> {
                    Minecraft.getInstance().execute(NavigationClient::open);
                    return 1;
                })));
    }

    @SubscribeEvent
    public static void tickStart(ClientTickEvent.Pre event) { InstantReplace.beforeTick(Minecraft.getInstance()); }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        while (ClientModEvents.OPEN.consumeClick()) ClientState.openScreen();
        while (ClientModEvents.NAVIGATION.consumeClick()) NavigationClient.open();
        while (ClientModEvents.PICK_COLOR.consumeClick()) {
            if (Minecraft.getInstance().player != null && Minecraft.getInstance().screen == null
                    && !PalettePanel.useAimedBlock()) {
                Minecraft.getInstance().player.displayClientMessage(
                        Component.translatable("observatory_debug.palette.pick.none"), true);
            }
        }
        while (ClientModEvents.TOGGLE_BUILD.consumeClick()) {
            if (Minecraft.getInstance().screen == null) BuildInput.toggle(Minecraft.getInstance());
        }
        while (ClientModEvents.TOGGLE_REPLACE.consumeClick()) {
            if (Minecraft.getInstance().screen == null) BuildInput.toggleReplace(Minecraft.getInstance());
        }
        while (ClientModEvents.NEXT_GATE.consumeClick()) {
            if (Minecraft.getInstance().screen == null) NavigationClient.changeGate(1);
        }
        while (ClientModEvents.INSPECT.consumeClick()) {
            if (Minecraft.getInstance().player != null && Minecraft.getInstance().screen == null) {
                ClientState.toggleInspect();
            }
        }
        ClientState.tick();
        AimedTileReadout.tick(Minecraft.getInstance());
        NavigationClient.tick();
        BlockColorCatalog.tick();
        BuildInput.tick(Minecraft.getInstance());
        InstantReplace.afterTick(Minecraft.getInstance());
        SiteTools.tick(Minecraft.getInstance());
    }

    /** Block traits such as ores and tools come from tags, which each server sends on joining. */
    @SubscribeEvent
    public static void tags(TagsUpdatedEvent event) {
        if (event.getUpdateCause() == TagsUpdatedEvent.UpdateCause.CLIENT_PACKET_RECEIVED) BlockColorCatalog.invalidate();
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientState.reset();
        OverlayRenderer.reset();
        AimedTileReadout.reset();
        NavigationClient.reset();
        PalettePanel.reset();
        BuildMode.reset();
        SiteTools.reset();
        SiteSession.reset();
    }

    @SubscribeEvent
    public static void mouse(InputEvent.MouseButton.Pre event) {
        Minecraft game = Minecraft.getInstance();
        if (PalettePanel.picking() && game.screen == null && game.player != null) {
            pickColor(event, game);
            return;
        }
        if (BuildMode.marking() != null && game.screen == null && game.player != null) {
            markBuild(event, game);
            return;
        }
        if (SiteTools.active() && game.screen == null && game.player != null) {
            siteTool(event, game);
            return;
        }
        if (!ClientState.enabled || !ClientState.inspect || game.screen != null
                || game.player == null || game.level == null || event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT) return;
        // Suppress both edges so inspection never becomes attack, trade, or spectator possession.
        event.setCanceled(true);
        ClientState.releaseAttack();
        if (event.getAction() != GLFW.GLFW_PRESS) return;
        Entity camera = game.getCameraEntity();
        if (camera == null) return;
        double reach = ClientState.radius;
        Vec3 origin = camera.getEyePosition(1.0F);
        HitResult blockHit = camera.pick(reach, 1.0F, false);
        Vec3 end = blockHit.getLocation();
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(camera, origin, end,
                camera.getBoundingBox().expandTowards(end.subtract(origin)).inflate(1.0D),
                candidate -> candidate instanceof Mob && candidate.isAlive() && candidate.isPickable()
                        && !candidate.isInvisibleTo(game.player), origin.distanceToSqr(end));
        if (hit != null) {
            ClientState.select(hit.getEntity().getUUID());
            game.player.displayClientMessage(Component.literal("Selected ").append(hit.getEntity().getName()), true);
            return;
        }
        if (blockHit instanceof BlockHitResult block && block.getType() == HitResult.Type.BLOCK) {
            var position = block.getBlockPos();
            if (game.level.hasChunk(position.getX() >> 4, position.getZ() >> 4)) {
                var state = game.level.getBlockState(position);
                if (state.is(BlockTags.FENCES) || state.is(BlockTags.FENCE_GATES) || state.is(BlockTags.WALLS)) {
                    ClientState.inspectEnclosure(position, block.getDirection());
                    return;
                }
                if (state.is(BlockTags.BEEHIVES)) {
                    ApiaryClient.inspect(position);
                    return;
                }
                if (VillageClient.isBell(position)) {
                    VillageClient.inspect(position);
                    return;
                }
                if (SpawnerClient.isSpawner(position)) {
                    SpawnerClient.inspect(position);
                    return;
                }
                if (SpawnerClient.isTrialSpawner(state)) {
                    game.player.displayClientMessage(Component.literal(
                            "Trial spawners follow different rules; the spawner check covers monster spawners."), true);
                    return;
                }
            }
        }
        game.player.displayClientMessage(Component.literal(ClientState.serverToolsAvailable()
                ? "Aim at a mob, fence, gate, wall, beehive, bell or spawner." : "Aim at a visible mob."), true);
    }

    /** A palette pick takes the next click: left takes the aimed block's color, right cancels. */
    private static void pickColor(InputEvent.MouseButton.Pre event, Minecraft game) {
        int button = event.getButton();
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT && button != GLFW.GLFW_MOUSE_BUTTON_RIGHT) return;
        // Suppress both edges so a pick never breaks, attacks, places or uses anything.
        event.setCanceled(true);
        ClientState.releaseAttack();
        game.options.keyUse.setDown(false);
        if (event.getAction() != GLFW.GLFW_PRESS) return;
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) PalettePanel.cancelPick();
        else if (!PalettePanel.completePick()) {
            game.player.displayClientMessage(Component.translatable("observatory_debug.palette.pick.none"), true);
        }
    }

    /** Marking a gradient's block takes the next click: left marks the aimed block, right cancels. */
    private static void markBuild(InputEvent.MouseButton.Pre event, Minecraft game) {
        int button = event.getButton();
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT && button != GLFW.GLFW_MOUSE_BUTTON_RIGHT) return;
        // Suppress both edges so a mark never breaks, attacks, places or uses anything.
        event.setCanceled(true);
        ClientState.releaseAttack();
        game.options.keyUse.setDown(false);
        if (event.getAction() != GLFW.GLFW_PRESS) return;
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) BuildInput.cancelMark();
        else if (!BuildInput.completeMark(game)) {
            game.player.displayClientMessage(Component.literal("Aim at a block to mark it."), true);
        }
    }

    /** A Site tool takes left clicks (held, for painting); right returns to the panel. */
    private static void siteTool(InputEvent.MouseButton.Pre event, Minecraft game) {
        int button = event.getButton();
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT && button != GLFW.GLFW_MOUSE_BUTTON_RIGHT) return;
        // Suppress both edges so marking and painting never break, attack, place or use anything.
        event.setCanceled(true);
        ClientState.releaseAttack();
        game.options.keyUse.setDown(false);
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) SiteTools.leftButton(game, event.getAction() != GLFW.GLFW_RELEASE);
        else if (event.getAction() == GLFW.GLFW_PRESS) SiteTools.finish();
    }

    @SubscribeEvent
    public static void interaction(InputEvent.InteractionKeyMappingTriggered event) {
        if ((PalettePanel.picking() || BuildMode.marking() != null || SiteTools.active()) && (event.isAttack() || event.isUseItem() || event.isPickBlock())) {
            event.setCanceled(true);
            event.setSwingHand(false);
            ClientState.releaseAttack();
            return;
        }
        if (event.isUseItem()) HandSwap.beforeUse(Minecraft.getInstance(), event.getHand());
        if (event.isAttack()) {
            Minecraft game = Minecraft.getInstance();
            // A held attack leaves a just-refilled block alone, so sweeping across a wall does not break each refill.
            if (game.hitResult instanceof BlockHitResult aimed && aimed.getType() == HitResult.Type.BLOCK
                    && InstantReplace.guarded(game, aimed.getBlockPos())) {
                event.setCanceled(true);
                event.setSwingHand(false);
                return;
            }
            InstantReplace.attacking();
        }
        if (!ClientState.enabled || !ClientState.inspect || !event.isAttack()) return;
        // Covers remapped attack keys as well as mouse input and prevents held
        // attacks from surviving entry into inspect mode.
        event.setCanceled(true);
        event.setSwingHand(false);
        ClientState.releaseAttack();
    }

    @SubscribeEvent
    public static void renderWorld(RenderLevelStageEvent event) {
        OverlayRenderer.render(event);
        SiteGhosts.render(event);
    }

    @SubscribeEvent
    public static void hud(RenderGuiEvent.Post event) {
        Minecraft game = Minecraft.getInstance();
        NavigationHud.render(event.getGuiGraphics(), game);
        HudCards.render(event.getGuiGraphics(), game);
    }

}
