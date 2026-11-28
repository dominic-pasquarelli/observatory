package dev.observatory.client;

import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.phys.EntityHitResult;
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
        event.getDispatcher().register(Commands.literal("observatory").executes(context -> {
            Minecraft.getInstance().execute(ClientState::openScreen);
            return 1;
        }));
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        while (ClientModEvents.OPEN.consumeClick()) ClientState.openScreen();
        while (ClientModEvents.INSPECT.consumeClick()) {
            if (Minecraft.getInstance().player != null && Minecraft.getInstance().screen == null) {
                ClientState.toggleInspect();
            }
        }
        ClientState.tick();
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientState.reset();
        OverlayRenderer.reset();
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
        Vec3 direction = camera.getViewVector(1.0F).scale(reach);
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(camera, origin, origin.add(direction),
                camera.getBoundingBox().expandTowards(direction).inflate(1.0D),
                candidate -> candidate instanceof Villager && candidate.isAlive(), reach * reach);
        if (hit != null) {
            ClientState.select(hit.getEntity().getUUID());
            game.player.displayClientMessage(Component.literal("Selected " + hit.getEntity().getName().getString()
                    + " — O opens Observatory"), true);
        } else {
            game.player.displayClientMessage(Component.literal("No villager under the crosshair within "
                    + ClientState.radius + " blocks."), true);
        }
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
        if (!ClientState.enabled || game.screen != null || game.options.hideGui) return;
        String status = ClientState.inspect ? "OBSERVATORY · INSPECT · left-click villager · I to exit" : "OBSERVATORY · O to open";
        if (!ClientState.isFresh()) status += " · " + ClientState.statusLabel();
        event.getGuiGraphics().drawString(game.font, status, 8, 8, ClientState.isFresh() ? 0x8DE2D4 : 0xFFD187, true);
    }
}
