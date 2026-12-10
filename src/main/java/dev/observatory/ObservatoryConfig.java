package dev.observatory;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class ObservatoryConfig {
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue allowNonOperators;
    public static final ModConfigSpec.BooleanValue allowSlimeChunksForNonOperators;
    public static final ModConfigSpec.IntValue maxRadius;
    public static final ModConfigSpec.IntValue maxMobs;
    public static final ModConfigSpec.IntValue refreshTicks;
    public static final ModConfigSpec.IntValue inspectionBudgetMicros;
    public static final ModConfigSpec.BooleanValue autoStartDedicatedMap;
    public static final ModConfigSpec.IntValue mapPort;
    public static final ModConfigSpec.IntValue mapOverviewDistance;
    public static final ModConfigSpec.IntValue mapDetailDistance;
    public static final ModConfigSpec.IntValue liveDetailDistance;
    public static final ModConfigSpec.IntValue captureBudgetMicros;
    public static final ModConfigSpec.IntValue overviewChunksPerTick;
    public static final ModConfigSpec.IntValue detailChunksPerTick;
    public static final ModConfigSpec.IntValue liveRefreshTicks;
    public static final ModConfigSpec.IntValue airshipModelRefreshTicks;
    public static final ModConfigSpec.IntValue detailCacheChunks;
    public static final ModConfigSpec.IntValue detailCacheMiB;
    public static final ModConfigSpec.EnumValue<SeedExplorerAccess> seedExplorer;
    public static final ModConfigSpec.IntValue seedExplorerThreads;

    /** Who may open the browser map's seed explorer. */
    public enum SeedExplorerAccess {
        /** No seed explorer routes are served. */
        OFF,
        /** The management link only: the singleplayer owner or a level-four operator. */
        MANAGE,
        /** View-only links too. The seed number itself stays on the management link. */
        VIEWERS
    }

    static {
        var builder = new ModConfigSpec.Builder();
        builder.comment("Read-only diagnostics are available in every game mode with server permission.")
                .push("inspection");
        allowNonOperators = builder.comment("Allow all connected players to inspect nearby loaded mobs and world data.")
                .define("allowNonOperators", false);
        allowSlimeChunksForNonOperators = builder.comment("Share seed-derived slime chunk classifications with authorized non-operators.")
                .define("allowSlimeChunksForNonOperators", false);
        maxRadius = builder.defineInRange("maxRadius", 48, 8, 64);
        maxMobs = builder.comment("Maximum nearby mobs per snapshot. Retains the alpha.1 configuration key.")
                .defineInRange("maxVillagers", 32, 1, 48);
        refreshTicks = builder.comment("Minimum ticks between observation snapshots; 20 ticks is about one second.")
                .defineInRange("refreshTicks", 20, 10, 200);
        inspectionBudgetMicros = builder.comment("Target CPU time for inspection scans and snapshots each server tick, in microseconds.",
                "Shared fairly between viewers and SDK scan jobs. 1,000 microseconds is 1 millisecond.")
                .defineInRange("inspectionBudgetMicros", 2000, 500, 10000);
        builder.pop();
        builder.comment("The browser map listens on server loopback. Use observatory_map to manage access.")
                .push("browserMap");
        autoStartDedicatedMap = builder.comment("Start the map by default for dedicated worlds without a saved map setting.")
                .define("autoStartDedicated", false);
        mapPort = builder.comment("Loopback HTTP port. Zero selects an available port on first start and remembers it.")
                .defineInRange("port", 0, 0, 65535);
        mapOverviewDistance = builder.comment("Browser overview radius in chunks. Zero follows the effective player view distance.",
                "A fixed radius samples only chunks already loaded by the game.")
                .defineInRange("overviewDistance", 0, 0, 32);
        mapDetailDistance = builder.comment("Saved block detail radius in chunks. Zero follows the effective player view distance.",
                "The background survey captures only chunks already loaded by the game.")
                .defineInRange("detailDistance", 0, 0, 32);
        liveDetailDistance = builder.comment("Radius of frequently refreshed block detail around players and airships.",
                "Zero updates only the center chunk. The background detail radius is configured separately.")
                .defineInRange("liveDetailDistance", 4, 0, 8);
        captureBudgetMicros = builder.comment("Target CPU time for terrain sampling each server tick, in microseconds.",
                "A chunk already being sampled is allowed to finish. 1,000 microseconds is 1 millisecond.")
                .defineInRange("captureBudgetMicros", 3000, 500, 12000);
        overviewChunksPerTick = builder.comment("Maximum new coarse overview chunks per tick. Zero pauses the overview survey.")
                .defineInRange("overviewChunksPerTick", 10, 0, 32);
        detailChunksPerTick = builder.comment("Maximum new background block-detail chunks per tick. Zero pauses the detail survey.")
                .defineInRange("detailChunksPerTick", 5, 0, 16);
        liveRefreshTicks = builder.comment("Minimum ticks before resampling an existing nearby live terrain chunk.")
                .defineInRange("liveRefreshTicks", 100, 20, 1200);
        airshipModelRefreshTicks = builder.comment("Minimum ticks between hull captures for each airship. Pose updates remain live.")
                .defineInRange("airshipModelRefreshTicks", 100, 20, 1200);
        detailCacheChunks = builder.comment("Maximum saved detail chunks per world. Applies when the map opens.")
                .defineInRange("detailCacheChunks", 16384, 1024, 32768);
        detailCacheMiB = builder.comment("Maximum saved detail size in MiB. Applies when the map opens.",
                "At either limit, the oldest saved detail is removed. The overview is kept.")
                .defineInRange("detailCacheMiB", 256, 32, 1024);
        seedExplorer = builder.comment("Who may open the seed explorer: OFF, MANAGE (management link only) or VIEWERS.",
                        "Predicted structures, biomes and slime chunks in unexplored land can reveal the seed.",
                        "VIEWERS shares predictions with view-only links; the seed number stays on the management link.")
                .defineEnum("seedExplorer", SeedExplorerAccess.MANAGE);
        seedExplorerThreads = builder.comment("Low-priority threads that compute seed explorer predictions. Applies when the map opens.")
                .defineInRange("seedExplorerThreads", 2, 1, 4);
        builder.pop();
        SPEC = builder.build();
    }
    private ObservatoryConfig() {}
}
