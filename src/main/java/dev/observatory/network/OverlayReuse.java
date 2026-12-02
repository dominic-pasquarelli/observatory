package dev.observatory.network;

/**
 * Which overlays a snapshot leaves out because the receiver already holds an identical copy.
 * Each fingerprint lets the receiver confirm its copy before reusing it.
 */
public record OverlayReuse(boolean scan, int scanFingerprint, boolean world, int worldFingerprint,
        boolean enclosure, int enclosureFingerprint) {
    public static final OverlayReuse NONE = new OverlayReuse(false, 0, false, 0, false, 0);

    public boolean any() { return scan || world || enclosure; }
}
