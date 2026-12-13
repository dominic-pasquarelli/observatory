package dev.observatory.network;

/**
 * Which overlays a snapshot leaves out because the receiver already holds an identical copy.
 * Each fingerprint lets the receiver confirm its copy before reusing it.
 */
public record OverlayReuse(boolean scan, int scanFingerprint, boolean world, int worldFingerprint,
        boolean enclosure, int enclosureFingerprint, boolean apiary, int apiaryFingerprint, boolean village,
        int villageFingerprint, boolean wander, int wanderFingerprint, boolean teleport, int teleportFingerprint) {
    public static final OverlayReuse NONE = new OverlayReuse(false, 0, false, 0, false, 0, false, 0, false, 0, false, 0,
            false, 0);

    public OverlayReuse(boolean scan, int scanFingerprint, boolean world, int worldFingerprint,
            boolean enclosure, int enclosureFingerprint, boolean apiary, int apiaryFingerprint, boolean village,
            int villageFingerprint, boolean wander, int wanderFingerprint) {
        this(scan, scanFingerprint, world, worldFingerprint, enclosure, enclosureFingerprint, apiary, apiaryFingerprint,
                village, villageFingerprint, wander, wanderFingerprint, false, 0);
    }

    public OverlayReuse(boolean scan, int scanFingerprint, boolean world, int worldFingerprint,
            boolean enclosure, int enclosureFingerprint, boolean apiary, int apiaryFingerprint, boolean village,
            int villageFingerprint) {
        this(scan, scanFingerprint, world, worldFingerprint, enclosure, enclosureFingerprint, apiary, apiaryFingerprint,
                village, villageFingerprint, false, 0);
    }

    public OverlayReuse(boolean scan, int scanFingerprint, boolean world, int worldFingerprint,
            boolean enclosure, int enclosureFingerprint) {
        this(scan, scanFingerprint, world, worldFingerprint, enclosure, enclosureFingerprint, false, 0, false, 0, false, 0);
    }

    public boolean any() { return scan || world || enclosure || apiary || village || wander || teleport; }
}
