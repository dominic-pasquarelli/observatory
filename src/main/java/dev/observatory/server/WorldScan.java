package dev.observatory.server;

import dev.observatory.model.InspectionData.WorldOverlay;
import net.minecraft.server.level.ServerLevel;

/** Viewer-requested work that can advance within the server's tick budget. */
interface WorldScan {
    boolean complete();
    void advance(ServerLevel level, long deadline, int maxSteps);
    WorldOverlay snapshot();
}
