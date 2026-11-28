package dev.observatory;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class ObservatoryConfig {
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.BooleanValue allowNonOperators;
    public static final ModConfigSpec.IntValue maxRadius;
    public static final ModConfigSpec.IntValue maxVillagers;
    public static final ModConfigSpec.IntValue refreshTicks;

    static {
        var builder = new ModConfigSpec.Builder();
        builder.comment("Read-only diagnostics; spectator mode alone does not grant server permission.")
                .push("inspection");
        allowNonOperators = builder.comment("Allow all connected players to inspect loaded nearby village data.")
                .define("allowNonOperators", false);
        maxRadius = builder.defineInRange("maxRadius", 48, 8, 64);
        maxVillagers = builder.defineInRange("maxVillagers", 32, 1, 48);
        refreshTicks = builder.comment("Minimum ticks between observation snapshots; 20 ticks is about one second.")
                .defineInRange("refreshTicks", 20, 10, 200);
        builder.pop();
        SPEC = builder.build();
    }
    private ObservatoryConfig() {}
}
