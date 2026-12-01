package dev.observatory.client;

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
        while (ClientModEvents.NEXT_GATE.consumeClick()) {
            if (Minecraft.getInstance().screen == null) NavigationClient.changeGate(1);
        }
        while (ClientModEvents.INSPECT.consumeClick()) {
            if (Minecraft.getInstance().player != null && Minecraft.getInstance().screen == null) {
                ClientState.toggleInspect();
            }
        }
        ClientState.tick();
        NavigationClient.tick();
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientState.reset();
        OverlayRenderer.reset();
        NavigationClient.reset();
    }

    @SubscribeEvent
    public static void mouse(InputEvent.MouseButton.Pre event) {
        Minecraft game = Minecraft.getInstance();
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
            }
        }
        game.player.displayClientMessage(Component.literal(ClientState.serverToolsAvailable()
                ? "Aim at a mob, fence, gate or wall." : "Aim at a visible mob."), true);
    }

    @SubscribeEvent
    public static void interaction(InputEvent.InteractionKeyMappingTriggered event) {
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
        if (!ClientState.enabled || game.screen != null || game.options.hideGui) return;
        if (ClientState.inspect) {
            Component key = ClientModEvents.INSPECT.getTranslatedKeyMessage();
            Component hint = ClientState.serverToolsAvailable()
                    ? Component.translatableWithFallback("observatory_debug.inspect_enclosure_hint",
                            "Inspect mode • Left-click a mob or fence • %s to exit", key)
                    : Component.translatable("observatory_debug.inspect_hint", key);
            event.getGuiGraphics().drawString(game.font, hint, 8, 8, 0xFFFFFF, true);
        }
        drawFarmSample(event, game);
    }

    private static void drawFarmSample(RenderGuiEvent.Post event, Minecraft game) {
        var snapshot = ClientState.snapshot();
        var world = snapshot.world();
        if (game.level == null || ClientState.enclosureFocused()
                || !snapshot.dimension().equals(game.level.dimension().location().toString())
                || world == null || world.layer() != ClientState.worldLayer || !world.layer().farmTiles()
                || !ClientState.isFresh() || ClientState.worldScanPending()
                || !(game.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return;

        var column = hit.getBlockPos();
        for (var tile : world.tiles()) {
            if (tile.x() != column.getX() || tile.z() != column.getZ()) continue;
            String label = "Sample Y " + tile.y() + " · " + ObservatoryScreen.farmTileLabel(world.layer(), tile.value());
            int available = event.getGuiGraphics().guiWidth() - 16;
            event.getGuiGraphics().drawString(game.font, game.font.plainSubstrByWidth(label, available),
                    8, ClientState.inspect ? 20 : 8, 0xFFFFFF, true);
            return;
        }
    }
}
