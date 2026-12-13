package dev.observatory.client.palette;

import dev.observatory.api.ObservatoryPalette.Mode;
import dev.observatory.api.ObservatoryPanel.Tab;
import dev.observatory.client.ClientPanel;
import dev.observatory.palette.ColorChoice;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/** Opens the {@link ColorPickerScreen} on the Palette tab's current color: the source, or the selected gradient stop. */
public final class PaletteColorPicker {
    private PaletteColorPicker() {}

    /** True for the modes whose color the picker can change; Room's color comes from its required blocks. */
    public static boolean offers(Mode mode) {
        return mode == Mode.MATCH || mode == Mode.GRADIENT || mode == Mode.VARIATION || mode == Mode.HARMONY;
    }

    public static boolean open() {
        var game = Minecraft.getInstance();
        Mode mode = PalettePanel.mode();
        if (!offers(mode) || game.player == null) return false;
        var face = PalettePanel.filter().face();
        ColorPickerScreen.Target target;
        int rgb;
        Component title;
        if (mode == Mode.GRADIENT) {
            int stop = PalettePanel.selectedStop();
            ColorChoice before = PalettePanel.stops().get(stop);
            rgb = before.color(face);
            title = Component.translatable("observatory_debug.palette.picker.title.stop", stop + 1);
            target = new Target() {
                @Override public void color(int value) { PalettePanel.setStop(stop, ColorChoice.hex(value)); }
                @Override public void block(String block) {
                    PalettePanel.selectStop(stop);
                    PalettePanel.chooseStop(block);
                }
                @Override public void restore() { PalettePanel.setStop(stop, before); }
            };
        } else {
            ColorChoice before = PalettePanel.source();
            rgb = before.color(face);
            title = Component.translatable("observatory_debug.palette.picker.title");
            target = new Target() {
                @Override public void color(int value) { PalettePanel.setSource(ColorChoice.hex(value)); }
                @Override public void block(String block) { PalettePanel.chooseSource(block); }
                @Override public void restore() { PalettePanel.setSource(before); }
            };
        }
        game.setScreen(new ColorPickerScreen(title, rgb, face, target));
        return true;
    }

    /** Every picker returns to the Palette tab when it closes. */
    private abstract static class Target implements ColorPickerScreen.Target {
        @Override public void closed() { ClientPanel.open(Tab.PALETTE); }
    }
}
