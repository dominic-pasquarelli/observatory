package dev.observatory.client.gui;

/** Colours and spacing shared by the Observatory panel and its widgets. */
public final class PanelStyle {
    public static final int WHITE = 0xFFFFFF;
    public static final int MUTED = 0xB8B8B8;
    /** Unselected navigation labels: readable, but quieter than content text. */
    public static final int QUIET = 0xD6D6D6;
    /** Group headings and controls that cannot be used. */
    public static final int FAINT = 0x8A9099;
    public static final int WARNING = 0xFFCE74;
    /** Something has run out or failed. */
    public static final int DANGER = 0xFF6B6B;
    public static final int ACCENT = 0x69DDC8;
    public static final int GOOD = 0xA7F3BA;
    public static final int GAP = 5;
    public static final int BUTTON_HEIGHT = 20;

    // Frame colours carry their own alpha. The panel is nearly opaque so the HUD does not read through it.
    public static final int FRAME_EDGE = 0xFF05060A;
    public static final int PANEL_FILL = 0xF21C1E24;
    public static final int SIDEBAR_FILL = 0xF2121318;
    public static final int DIVIDER = 0xFF343842;
    /** Recessed areas such as detail text. */
    public static final int INSET_FILL = 0x70000000;
    public static final int INSET_EDGE = 0xFF343842;
    public static final int HOVER_FILL = 0x24FFFFFF;
    public static final int SELECTED_FILL = 0x3069DDC8;
    /** Backing for text drawn over the world, as on the HUD. */
    public static final int HUD_FILL = 0xB0101216;

    private PanelStyle() {}

    public static int opaque(int rgb) { return 0xFF000000 | rgb; }
}
