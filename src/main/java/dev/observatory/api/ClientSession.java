package dev.observatory.api;

import dev.observatory.model.InspectionData.BlockPoint;
import dev.observatory.model.InspectionData.WorldLayer;
import java.util.Set;
import java.util.UUID;

/**
 * Current client controls and connection state. Selection, enclosure anchor and located
 * animal may be null. Read inspection samples through {@link ObservatoryClient#latest()}.
 */
public record ClientSession(Mode mode, boolean inspectionEnabled, boolean inspectClick, boolean serverPermissionDenied,
        UUID selectedMob, Set<UUID> pinnedMobs, WorldLayer worldLayer, int worldOffset,
        boolean terrainPending, boolean worldPending, boolean enclosurePending, BlockPoint enclosureAnchor,
        boolean enclosureFocused, Set<UUID> highlightedPair, UUID locatedEnclosureAnimal) {
    public ClientSession {
        pinnedMobs = Set.copyOf(pinnedMobs);
        highlightedPair = Set.copyOf(highlightedPair);
    }

    public boolean serverToolsAvailable() {
        return mode == Mode.LOCAL_WORLD || mode == Mode.SERVER_DATA;
    }

    public enum Mode { NONE, LOCAL_WORLD, SERVER_DATA, CLIENT_VIEW }
}
