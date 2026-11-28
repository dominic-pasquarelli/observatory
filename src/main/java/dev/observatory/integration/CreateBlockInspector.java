package dev.observatory.integration;

import dev.observatory.api.integration.ObservatoryIntegrations.BlockContext;
import dev.observatory.api.integration.ObservatoryIntegrations.BlockDetail;
import java.util.ArrayList;
import java.util.List;

/** Uses loaded vanilla state and registry names, independently of Create's implementation classes. */
final class CreateBlockInspector {
    private static final String NAMESPACE = "create:";

    private CreateBlockInspector() {}

    static List<BlockDetail> inspect(BlockContext block) {
        if (!block.blockId().startsWith(NAMESPACE)) return List.of();
        var details = new ArrayList<BlockDetail>();
        String path = block.blockId().substring(NAMESPACE.length());
        var mechanism = switch (path) {
            case "shaft", "cogwheel", "large_cogwheel", "gearbox", "vertical_gearbox",
                    "encased_chain_drive", "adjustable_chain_gearshift", "belt" -> "transmission";
            case "clutch", "gearshift", "sequenced_gearshift", "rotation_speed_controller" -> "control";
            case "water_wheel", "large_water_wheel", "creative_motor", "steam_engine" -> "source";
            default -> "create_block";
        };
        details.add(new BlockDetail("mechanism", mechanism));
        for (String key : List.of("axis", "facing", "powered", "shaft_along_first_coordinate")) {
            String value = block.properties().get(key);
            if (value != null) details.add(new BlockDetail(key, value));
        }
        return details;
    }
}
