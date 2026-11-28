package dev.observatory.examples;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.observatory.api.ObservatoryServer;
import dev.observatory.api.ScanJob;
import dev.observatory.api.ScanRequest;
import dev.observatory.api.ScanResult;
import dev.observatory.model.InspectionData.WorldLayer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

@Mod("observatory_sdk_example")
public final class ApiExampleMod {
    public ApiExampleMod() {
        IntegrationExample.register();
        NeoForge.EVENT_BUS.addListener(this::register);
    }

    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("observatory_sdk_count").executes(this::countNearby));
        event.getDispatcher().register(Commands.literal("observatory_sdk_scan")
                .then(Commands.literal("start").executes(this::startScan))
                .then(Commands.literal("status").then(Commands.argument("id", UuidArgument.uuid())
                        .executes(this::scanStatus)))
                .then(Commands.literal("cancel").then(Commands.argument("id", UuidArgument.uuid())
                        .executes(this::cancelScan))));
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

    private int startScan(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        var request = new ScanRequest.World(WorldLayer.BLOCK_LIGHT, 24, 0, null);
        var started = ObservatoryServer.startScan(source.getPlayerOrException(), request);
        if (started.id().isEmpty()) {
            source.sendFailure(Component.literal("Observatory scan request " + started.status() + "."));
            return 0;
        }
        var id = started.id().orElseThrow();
        source.sendSuccess(() -> Component.literal("Observatory queued scan " + id + "."), false);
        return 1;
    }

    private int scanStatus(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        var id = UuidArgument.getUuid(context, "id");
        var status = ObservatoryServer.scanStatus(source.getPlayerOrException(), id);
        if (status.isEmpty()) {
            source.sendFailure(Component.literal("Observatory scan " + id + " is unavailable."));
            return 0;
        }
        ScanJob job = status.orElseThrow();
        String detail;
        if (job.result().orElse(null) instanceof ScanResult.World world) {
            detail = world.sample().tiles().size() + " world cells";
        } else if (job.status() == ScanJob.Status.QUEUED || job.status() == ScanJob.Status.RUNNING) {
            detail = job.workSlices() + " work slices";
        } else {
            detail = job.message();
        }
        source.sendSuccess(() -> Component.literal("Observatory scan " + id + " " + job.status()
                + (detail.isBlank() ? "" : " (" + detail + ")") + "."), false);
        return 1;
    }

    private int cancelScan(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        var id = UuidArgument.getUuid(context, "id");
        if (!ObservatoryServer.cancelScan(source.getPlayerOrException(), id)) {
            source.sendFailure(Component.literal("Choose a queued or running Observatory scan."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Observatory cancelled scan " + id + "."), false);
        return 1;
    }
}
