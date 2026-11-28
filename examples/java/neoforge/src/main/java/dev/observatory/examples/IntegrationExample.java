package dev.observatory.examples;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.observatory.api.integration.ObservatoryIntegrations;
import dev.observatory.api.integration.ObservatoryIntegrations.BlockDetail;
import dev.observatory.api.integration.ObservatoryIntegrations.Capability;
import dev.observatory.api.integration.ObservatoryIntegrations.CapabilityStatus;
import dev.observatory.model.InspectionData.BlockPoint;
import java.util.List;
import java.util.stream.Collectors;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/** An opt-in provider and a command demonstrating both loader detection and authorized observation. */
final class IntegrationExample {
    private static final String CREATE = "observatory_debug:create_blocks";
    private static final String EXAMPLE = "observatory_sdk_example:block_state";
    private static final String MISSING = "observatory_sdk_example:missing_optional_mod";

    private IntegrationExample() {}

    static void register() {
        ObservatoryIntegrations.registerBlockInspector(
                new Capability(EXAMPLE, "SDK block state example", List.of("observatory_sdk_example")),
                block -> List.of(new BlockDetail("registry_id", block.blockId())));
        ObservatoryIntegrations.registerBlockInspector(
                new Capability(MISSING, "Inactive SDK example", List.of("observatory_sdk_absent_fixture")),
                block -> List.of(new BlockDetail("fixture", "The optional mod is loaded")));
        NeoForge.EVENT_BUS.addListener(IntegrationExample::registerCommand);
    }

    private static void registerCommand(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("observatory_sdk_block")
                .then(Commands.argument("position", BlockPosArgument.blockPos()).executes(IntegrationExample::inspect)));
    }

    private static int inspect(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        var pos = BlockPosArgument.getBlockPos(context, "position");
        var result = ObservatoryIntegrations.inspectBlock(source.getPlayerOrException(),
                new BlockPoint(pos.getX(), pos.getY(), pos.getZ()));
        if (result.block().isEmpty()) {
            source.sendFailure(Component.literal("Observatory block inspection " + result.status() + "."));
            return 0;
        }
        String reports = result.reports().stream()
                .map(report -> report.details().stream().map(detail -> detail.key() + "=" + detail.value())
                        .collect(Collectors.joining(",", " | " + report.capabilityId() + "{", "}")))
                .collect(Collectors.joining());
        var capabilities = ObservatoryIntegrations.capabilities();
        String states = " | create=" + status(capabilities, CREATE) + " | missing=" + status(capabilities, MISSING);
        source.sendSuccess(() -> Component.literal("Observatory block " + result.block().orElseThrow().blockId()
                + reports + states), false);
        return 1;
    }

    private static CapabilityStatus status(List<ObservatoryIntegrations.CapabilityState> capabilities, String id) {
        return capabilities.stream().filter(state -> state.capability().id().equals(id))
                .findFirst().orElseThrow().status();
    }
}
