package dev.observatory.client.gui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ObjectSelectionList;

/**
 * A panel-width selection list whose rows are identified by a key, so refreshed data keeps
 * each row object, its focus and its click state.
 */
public abstract class RowList<E extends ObjectSelectionList.Entry<E>> extends ObjectSelectionList<E> {
    public static final int ROW_HEIGHT = 26;

    protected RowList(Minecraft minecraft, int x, int y, int width, int height) {
        super(minecraft, width, Math.max(16, height), y, ROW_HEIGHT);
        setX(x);
        centerListVertically = false;
    }

    /** The identity that survives a data refresh, such as a mob UUID. */
    protected abstract Object keyOf(E row);

    /** Called after the user, not a data refresh, chooses a row. */
    protected void onChosen(E row) {}

    @Override public int getRowWidth() { return getWidth() - 24; }
    @Override protected int getScrollbarPosition() { return getRight() - 7; }

    @Override public final void setSelected(E row) {
        super.setSelected(row);
        onChosen(row);
    }

    /** Shows {@code key}'s row as selected without reporting it as a new choice. */
    protected final void showSelected(Object key) {
        E current = getSelected();
        if (current != null && Objects.equals(keyOf(current), key) && children().contains(current)) return;
        E match = null;
        if (key != null) {
            for (E row : children()) {
                if (key.equals(keyOf(row))) {
                    match = row;
                    break;
                }
            }
        }
        super.setSelected(match);
    }

    /** Rebuilds the rows in {@code items} order, reusing the row object for each known key. */
    protected final <T> void reconcile(List<T> items, Function<T, ?> key, Function<T, E> create, BiConsumer<E, T> refresh) {
        Map<Object, E> previous = new HashMap<>();
        for (E row : children()) previous.put(keyOf(row), row);
        List<E> next = new ArrayList<>(items.size());
        for (T item : items) {
            E row = previous.get(key.apply(item));
            if (row == null) row = create.apply(item);
            else refresh.accept(row, item);
            next.add(row);
        }
        if (getFocused() != null && !next.contains(getFocused())) setFocused(null);
        replaceEntries(next);
    }
}
