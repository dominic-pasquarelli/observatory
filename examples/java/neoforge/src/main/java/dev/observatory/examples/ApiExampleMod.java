package dev.observatory.examples;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.observatory.api.ObservatoryServer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

@Mod("observatory_sdk_example")
public final class ApiExampleMod {
    public ApiExampleMod() {
        NeoForge.EVENT_BUS.addListener(this::register);
    }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("observatory_sdk_count").executes(this::countNearby));
    }

    private int countNearby(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrException();
        var result = ObservatoryServer.inspectNearby(player, 24, null);
        var observation = result.observation();
        if (observation.isEmpty()) {
            source.sendFailure(Component.literal(switch (result.status()) {
                case DENIED -> "Your server has restricted Observatory inspection.";
                case RATE_LIMITED -> "Wait a moment and retry the Observatory query.";
                case OK, UNAVAILABLE -> "No Observatory observation is available.";
            }));
            return 0;
        }
        int count = observation.orElseThrow().snapshot().mobs().size();
        source.sendSuccess(() -> Component.literal("Observatory observed " + count
                + " nearby " + (count == 1 ? "mob." : "mobs.")), false);
        return count;
    }
}
