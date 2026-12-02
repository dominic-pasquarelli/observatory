package dev.observatory.client.gui;

import net.minecraft.client.gui.Font;

/**
 * Remembers one string cut to a pixel width, so text drawn every frame is only measured and
 * trimmed again when the text or the room for it changes.
 */
public final class FittedText {
    private String source;
    private int width = -1;
    private String fitted = "";

    public String fit(Font font, String text, int available) {
        int room = Math.max(0, available);
        if (room != width || !text.equals(source)) {
            source = text;
            width = room;
            fitted = font.width(text) <= room ? text : font.plainSubstrByWidth(text, room);
        }
        return fitted;
    }
}
