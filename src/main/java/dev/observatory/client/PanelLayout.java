package dev.observatory.client;

/** The panel's frame in GUI coordinates, centred on the screen and capped at a readable size. */
record PanelLayout(int left, int top, int width, int bottom) {
    static final int MAX_WIDTH = 432;
    static final int MAX_HEIGHT = 338;

    static PanelLayout centered(int screenWidth, int screenHeight) {
        int width = Math.min(screenWidth - 12, MAX_WIDTH);
        int height = Math.min(screenHeight - 12, MAX_HEIGHT);
        int left = (screenWidth - width) / 2;
        int top = (screenHeight - height) / 2;
        return new PanelLayout(left, top, width, top + height);
    }

    /** Top of the tab's content, below the title row and the tab bar. */
    int contentTop() { return top + 49; }
    /** Top of the footer row of action buttons. */
    int footer() { return bottom - 26; }
    int innerLeft() { return left + 8; }
    int innerRight() { return left + width - 8; }
    int innerWidth() { return width - 16; }
}
