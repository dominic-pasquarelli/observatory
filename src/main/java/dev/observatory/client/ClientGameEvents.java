package dev.observatory.client;

import dev.observatory.client.palette.BlockColorCatalog;
import dev.observatory.client.palette.PalettePanel;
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
    }

    @SubscribeEvent
    public static void mouse(InputEvent.MouseButton.Pre event) {
        Minecraft game = Minecraft.getInstance();
        if (PalettePanel.picking() && game.screen == null && game.player != null) {
            pickColor(event, game);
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
                if (SpawnerClient.isSpawner(state)) {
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

    @SubscribeEvent
    public static void interaction(InputEvent.InteractionKeyMappingTriggered event) {
        if (PalettePanel.picking() && (event.isAttack() || event.isUseItem() || event.isPickBlock())) {
            event.setCanceled(true);
            event.setSwingHand(false);
            ClientState.releaseAttack();
            return;
        }
        if (!ClientState.enabled || !ClientState.inspect || !event.isAttack()) return;
        // Covers remapped attack keys as well as mouse input and prevents held
        // attacks from surviving entry into inspect mode.
        event.setCanceled(true);
        event.setSwingHand(false);
        ClientState.releaseAttack();
    }

    @SubscribeEvent
    public static void renderWorld(RenderLevelStageEvent event) { OverlayRenderer.render(event); }

    @SubscribeEvent
    public static void hud(RenderGuiEvent.Post event) {
        Minecraft game = Minecraft.getInstance();
        NavigationHud.render(event.getGuiGraphics(), game);
        if (PalettePanel.picking() && game.screen == null && !game.options.hideGui) {
            event.getGuiGraphics().drawString(game.font, Component.translatable("observatory_debug.palette.pick.hint"),
                    8, 8, 0xFFFFFF, true);
            return;
        }
        if (!ClientState.enabled || game.screen != null || game.options.hideGui) return;
        if (ClientState.inspect) {
            Component key = ClientModEvents.INSPECT.getTranslatedKeyMessage();
            Component hint = ClientState.serverToolsAvailable()
                    ? Component.translatable("observatory_debug.inspect_enclosure_hint", key)

                    : Component.translatable("observatory_debug.inspect_hint", key);
            event.getGuiGraphics().drawString(game.font, hint, 8, 8, 0xFFFFFF, true);
        }
        int y = ClientState.inspect ? 20 : 8;
        for (String line : new String[] {AimedTileReadout.text(), SpawnerClient.liveText()}) {
            if (line == null) continue;
            int available = event.getGuiGraphics().guiWidth() - 16;
            String shown = game.font.width(line) <= available ? line : game.font.plainSubstrByWidth(line, available);
            event.getGuiGraphics().drawString(game.font, shown, 8, y, 0xFFFFFF, true);
            y += 12;
        }
    }

}
