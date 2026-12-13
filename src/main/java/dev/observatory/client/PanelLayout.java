package dev.observatory.client;

/**
 * The panel's frame in GUI coordinates, centred on the screen and capped at a readable size. A
 * navigation column of {@code sidebar} pixels sits on the left; everything a tab draws stays inside
 * the content area to its right.
 */
record PanelLayout(int left, int top, int width, int bottom, int sidebar) {
    static final int MAX_CONTENT_WIDTH = 432;
    static final int MAX_HEIGHT = 338;
    /** The navigation column when there is no room for labels. */
    static final int ICON_SIDEBAR = 26;
    static final int TITLE_HEIGHT = 26;
    private static final int MARGIN = 12;

    /**
     * @param labelledSidebar the width the navigation column needs to show names beside its icons;
     *                        it is used only when the content keeps its full width beside it
     */
    static PanelLayout centered(int screenWidth, int screenHeight, int labelledSidebar) {
        int room = screenWidth - MARGIN;
        int sidebar = room >= MAX_CONTENT_WIDTH + labelledSidebar ? labelledSidebar : ICON_SIDEBAR;
        int width = sidebar + Math.min(room - sidebar, MAX_CONTENT_WIDTH);
        int height = Math.min(screenHeight - MARGIN, MAX_HEIGHT);
        int left = (screenWidth - width) / 2;
        int top = (screenHeight - height) / 2;
        return new PanelLayout(left, top, width, top + height, sidebar);
    }

    boolean sidebarLabelled() { return sidebar > ICON_SIDEBAR; }
    int right() { return left + width; }
    /** Left edge of the content area, where the navigation column ends. */
    int contentLeft() { return left + sidebar; }
    /** Top of the tab's content, below the title row. */
    int contentTop() { return top + TITLE_HEIGHT; }
    /** Top of the footer row of action buttons. */
    int footer() { return bottom - 26; }
    int innerLeft() { return contentLeft() + 8; }
    int innerRight() { return right() - 8; }
    int innerWidth() { return width - sidebar - 16; }
}
