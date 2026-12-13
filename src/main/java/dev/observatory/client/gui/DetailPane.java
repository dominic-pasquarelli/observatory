package dev.observatory.client.gui;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractScrollWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** A scrolling block of wrapped text lines whose narration reads the whole content. */
public final class DetailPane extends AbstractScrollWidget {
    private static final int LINE_HEIGHT = 12;
    private final Font font;
    private List<FormattedCharSequence> lines = List.of();
    private Component narration = Component.empty();
    private int anchor;

    public DetailPane(Font font, int x, int y, int width, Component narration) {
        super(x, y, width, 30, narration);
        this.font = font;
    }

    public void scrollToTop() { setScrollAmount(0); }
    public void scrollToAnchor() { setScrollAmount(anchor); }

    public void setLines(List<Component> content) {
        setLines(content, -1);
    }

    /** Replaces the text. {@code anchorLine} names the content line that {@link #scrollToAnchor()} reveals. */
    public void setLines(List<Component> content, int anchorLine) {
        List<FormattedCharSequence> formatted = new ArrayList<>();
        anchor = 0;
        for (int index = 0; index < content.size(); index++) {
            if (index == anchorLine) anchor = formatted.size() * LINE_HEIGHT;
            Component line = content.get(index);
            if (line.getString().isEmpty()) formatted.add(FormattedCharSequence.EMPTY);
            else formatted.addAll(font.split(line, getWidth() - totalInnerPadding()));
        }
        lines = List.copyOf(formatted);
        narration = Component.literal(String.join(". ", content.stream().map(Component::getString)
                .filter(value -> !value.isBlank()).toList()));
        setScrollAmount(scrollAmount());
    }

    /** A recessed area that also covers the scroll bar's gutter, so the pane lines up with the widgets around it. */
    @Override protected void renderBorder(GuiGraphics graphics, int x, int y, int width, int height) {
        int right = x + width + scrollbarWidth();
        graphics.fill(x, y, right, y + height, PanelStyle.INSET_FILL);
        graphics.renderOutline(x, y, right - x, height, isFocused() ? 0xFF8C96A4 : PanelStyle.INSET_EDGE);
    }

    @Override protected int getInnerHeight() { return lines.size() * LINE_HEIGHT; }
    @Override protected double scrollRate() { return 2 * LINE_HEIGHT; }
    @Override protected boolean scrollbarVisible() { return getHeight() > 32 && super.scrollbarVisible(); }

    @Override protected void renderContents(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int y = getY() + innerPadding();
        for (FormattedCharSequence line : lines) {
            if (withinContentAreaTopBottom(y, y + LINE_HEIGHT)) {
                graphics.drawString(font, line, getX() + innerPadding(), y, PanelStyle.WHITE, false);
            }
            y += LINE_HEIGHT;
        }
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput output) {
        defaultButtonNarrationText(output);
        output.add(NarratedElementType.HINT, narration);
    }
}
