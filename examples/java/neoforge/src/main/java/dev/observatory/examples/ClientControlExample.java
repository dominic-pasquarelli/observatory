package dev.observatory.examples;

import dev.observatory.api.ObservatoryClient;
import dev.observatory.api.ObservatoryPanel;
import dev.observatory.model.InspectionData.WorldLayer;
import java.util.Locale;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

/** Exercises the public client API from a separately packaged NeoForge mod. */
@EventBusSubscriber(modid = "observatory_sdk_example", value = Dist.CLIENT)
public final class ClientControlExample {
    private ClientControlExample() {}

    @SubscribeEvent
    public static void register(RegisterClientCommandsEvent event) {
        var panel = Commands.literal("observatory_sdk_panel");
        for (var tab : ObservatoryPanel.Tab.values()) {
            panel.then(Commands.literal(tab.name().toLowerCase(Locale.ROOT))
                    .executes(context -> ObservatoryPanel.open(tab) ? 1 : 0));
        }
        panel.then(Commands.literal("close").executes(context -> ObservatoryPanel.close() ? 1 : 0));
        panel.then(Commands.literal("light").executes(context -> {
            ObservatoryPanel.setWorldDraft(WorldLayer.BLOCK_LIGHT, 0);
            if (!ObservatoryPanel.scanWorldDraft()) {
                context.getSource().sendFailure(Component.literal("Block-light scans require an authorized Observatory server."));
                return 0;
            }
            return ObservatoryPanel.open(ObservatoryPanel.Tab.WORLD) ? 1 : 0;
        }));
        panel.then(Commands.literal("mode").executes(context -> {
            context.getSource().sendSuccess(() -> Component.literal("Observatory mode " + ObservatoryClient.session().mode()),
                    false);
            return 1;
        }));
        event.getDispatcher().register(panel);
    }
}
