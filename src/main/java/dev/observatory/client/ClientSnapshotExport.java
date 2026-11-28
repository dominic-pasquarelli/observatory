package dev.observatory.client;

import dev.observatory.api.ObservatoryClient;
import dev.observatory.api.ObservatoryPanel.ExportResult;
import dev.observatory.api.ObservatoryPanel.ExportStatus;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Handles one explicit export at a time on behalf of the local player. */
final class ClientSnapshotExport {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientSnapshotExport.class);
    private static boolean writing;

    private ClientSnapshotExport() {}

    static boolean writing() { return writing; }

    static CompletableFuture<ExportResult> request() {
        Minecraft game = Minecraft.getInstance();
        var player = game.player;
        if (player == null) return unavailable(ExportStatus.NO_OBSERVATION);
        if (writing) {
            player.displayClientMessage(Component.translatable("observatory_debug.export.pending"), false);
            return unavailable(ExportStatus.BUSY);
        }
        var current = ObservatoryClient.latest();
        if (current.isEmpty()) {
            player.displayClientMessage(Component.translatable("observatory_debug.export.empty"), false);
            return unavailable(ExportStatus.NO_OBSERVATION);
        }
        var gameDirectory = game.gameDirectory.toPath();
        var observation = current.get();
        writing = true;
        var write = CompletableFuture.supplyAsync(() -> {
            try {
                return ObservationJson.write(gameDirectory, observation);
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        }, Util.ioPool());
        write.whenComplete((file, failure) -> game.execute(() -> {
            writing = false;
            if (failure != null) LOGGER.warn("Could not export Observatory snapshot", failure);
            if (game.player != player) return;
            if (failure != null) {
                player.displayClientMessage(Component.translatable("observatory_debug.export.failed")
                        .withStyle(ChatFormatting.RED), false);
                return;
            }
            var link = Component.literal(file.getFileName().toString()).withStyle(style -> style
                    .withColor(ChatFormatting.AQUA).withUnderlined(true)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_FILE, file.getParent().toString())));
            player.displayClientMessage(Component.translatable("observatory_debug.export.saved", link), false);
        }));
        return write.handle((file, failure) -> failure == null
                ? new ExportResult(ExportStatus.SAVED, Optional.of(file))
                : new ExportResult(ExportStatus.FAILED, Optional.empty()));
    }

    private static CompletableFuture<ExportResult> unavailable(ExportStatus status) {
        return CompletableFuture.completedFuture(new ExportResult(status, Optional.empty()));
    }
}
