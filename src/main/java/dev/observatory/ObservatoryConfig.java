package dev.observatory;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class ObservatoryConfig {
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue allowNonOperators;
    public static final ModConfigSpec.BooleanValue allowSlimeChunksForNonOperators;
    public static final ModConfigSpec.IntValue maxRadius;
    public static final ModConfigSpec.IntValue maxMobs;
    public static final ModConfigSpec.IntValue refreshTicks;
    public static final ModConfigSpec.BooleanValue autoStartDedicatedMap;
    public static final ModConfigSpec.IntValue mapPort;
    public static final ModConfigSpec.IntValue mapOverviewDistance;
    public static final ModConfigSpec.IntValue mapDetailDistance;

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
        builder.pop();
        builder.comment("The read-only browser map listens on server loopback. Use observatory_map to manage access.")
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
        builder.pop();
        SPEC = builder.build();
    }
    private ObservatoryConfig() {}
}
