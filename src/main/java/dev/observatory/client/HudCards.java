package dev.observatory.client;

import dev.observatory.client.gui.PanelStyle;
import dev.observatory.client.palette.PalettePanel;
import dev.observatory.client.palette.buildmode.BuildInput;
import dev.observatory.client.palette.buildmode.BuildMode;
import dev.observatory.client.palette.site.SiteTools;
import dev.observatory.model.ApiaryData;
import dev.observatory.model.InspectionData.AreaScan;
import dev.observatory.model.InspectionData.Snapshot;
import dev.observatory.model.InspectionData.WorldOverlay;
import dev.observatory.model.VillageData;
import dev.observatory.model.TeleportData;
import dev.observatory.model.WanderData;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/**
 * What Observatory writes on the screen while the panel is closed: the mode hint, the cell under
 * the crosshair, and a legend for the heat and area overlays in view. Each sits on a dark plate so
 * it reads against sky and snow, in one column at the top left.
 */
final class HudCards {
    private static final int MARGIN = 6;
    private static final int PAD = 4;
    private static final int LINE = 10;
    /** A legend longer than this is cut; the panel holds the full one. */
    private static final int MAX_LEGEND_ROWS = 14;

    private HudCards() {}

    static void render(GuiGraphics graphics, Minecraft game) {
        if (game.screen != null || game.options.hideGui || game.player == null
                || game.getDebugOverlay().showDebugScreen()) return;
        Font font = game.font;
        int room = graphics.guiWidth() - 2 * MARGIN - 2 * PAD;
        int y = Math.max(MARGIN, NavigationHud.leftColumnTop(game) + MARGIN);
        if (PalettePanel.picking()) {
            plate(graphics, font, Component.translatable("observatory_debug.palette.pick.hint").getString(),
                    y, room, PanelStyle.ACCENT);
            return;
        }
        for (BuildInput.Line line : BuildInput.hud(PanelStyle.ACCENT, PanelStyle.WARNING, PanelStyle.DANGER)) {
            y = plate(graphics, font, line.text(), y, room, line.bar()) + 2;
        }
        if (BuildMode.marking() != null) return;
        if (SiteTools.active()) {
            for (String line : SiteTools.hud()) y = plate(graphics, font, line, y, room, PanelStyle.ACCENT) + 2;
            String said = SiteTools.message();
            if (said != null) plate(graphics, font, said, y, room, PanelStyle.WARNING);
            return;
        }
        if (!ClientState.enabled) return;
        if (ClientState.inspect) {
            Component key = ClientModEvents.INSPECT.getTranslatedKeyMessage();
            Component hint = ClientState.serverToolsAvailable()
                    ? Component.translatable("observatory_debug.inspect_enclosure_hint", key)
                    : Component.translatable("observatory_debug.inspect_hint", key);
            y = plate(graphics, font, hint.getString(), y, room, PanelStyle.ACCENT) + 2;
        }
        String readout = AimedTileReadout.text();
        if (readout != null) y = plate(graphics, font, readout, y, room, -1) + 2;
        String live = SpawnerClient.liveText();
        if (live != null) y = plate(graphics, font, live, y, room, -1) + 2;
        if (ClientState.hudLegend) legend(graphics, font, legendBlocks(game), y, room);
    }

    /** One line on a plate, with a coloured bar at its left edge when {@code bar} is a colour. Returns the y below it. */
    private static int plate(GuiGraphics graphics, Font font, String text, int y, int room, int bar) {
        String shown = font.width(text) <= room ? text : font.plainSubstrByWidth(text, room);
        int width = font.width(shown) + 2 * PAD;
        int height = LINE + 2 * PAD - 2;
        graphics.fill(MARGIN, y, MARGIN + width, y + height, PanelStyle.HUD_FILL);
        if (bar >= 0) graphics.fill(MARGIN, y, MARGIN + 2, y + height, PanelStyle.opaque(bar));
        graphics.drawString(font, shown, MARGIN + PAD, y + PAD, PanelStyle.WHITE, true);
        return y + height;
    }

    private static void legend(GuiGraphics graphics, Font font, List<HudLegend.Block> blocks, int y, int room) {
        if (blocks.isEmpty()) return;
        int width = 0, rows = 0;
        for (HudLegend.Block block : blocks) {
            width = Math.max(width, font.width(block.title()));
            for (HudLegend.Entry entry : block.entries()) width = Math.max(width, 10 + font.width(entry.label()));
            rows += 1 + block.entries().size();
        }
        rows = Math.min(rows, MAX_LEGEND_ROWS);
        width = Math.min(width, room);
        int gaps = (blocks.size() - 1) * 3;
        graphics.fill(MARGIN, y, MARGIN + width + 2 * PAD, y + rows * LINE + gaps + 2 * PAD - 1, PanelStyle.HUD_FILL);
        int x = MARGIN + PAD, lineY = y + PAD, drawn = 0;
        for (HudLegend.Block block : blocks) {
            if (drawn >= MAX_LEGEND_ROWS) break;
            if (drawn > 0) lineY += 3;
            graphics.drawString(font, font.plainSubstrByWidth(block.title(), width), x, lineY, PanelStyle.ACCENT, true);
            lineY += LINE;
            drawn++;
            for (HudLegend.Entry entry : block.entries()) {
                if (drawn >= MAX_LEGEND_ROWS) break;
                graphics.fill(x, lineY, x + 7, lineY + 7, 0xFF000000);
                graphics.fill(x + 1, lineY + 1, x + 6, lineY + 6, PanelStyle.opaque(entry.rgb()));
                graphics.drawString(font, font.plainSubstrByWidth(entry.label(), width - 10), x + 10, lineY, PanelStyle.WHITE, true);
                lineY += LINE;
                drawn++;
            }
        }
    }

    /** A legend for every heat or area overlay the world is drawing now, by the rules {@link OverlayRenderer} draws them. */
    private static List<HudLegend.Block> legendBlocks(Minecraft game) {
        var blocks = new ArrayList<HudLegend.Block>();
        Snapshot snapshot = ClientState.snapshot();
        if (game.level == null || !ClientState.isFresh()
                || !snapshot.dimension().equals(game.level.dimension().location().toString())) return blocks;

        WorldOverlay world = snapshot.world();
        if (world != null && world.layer() == ClientState.worldLayer && !ClientState.enclosureFocused()
                && !ClientState.worldScanPending()) add(blocks, HudLegend.world(world));

        WanderData.View wander = WanderClient.mob() != null ? snapshot.wander() : null;
        if (WanderOverlay.drawable(wander)) {
            var mob = snapshot.mobs().stream().filter(candidate -> candidate.id().equals(WanderClient.mob())).findFirst();
            add(blocks, HudLegend.wander(mob.map(value -> value.name()).orElse(""), WanderClient.layer(), WanderClient.marks()));
        }

        TeleportData.View teleport = TeleportClient.mob() != null ? snapshot.teleport() : null;
        if (TeleportOverlay.drawable(teleport)) add(blocks, HudLegend.teleport(teleport, TeleportClient.layer()));

        AreaScan scan = snapshot.scan();
        if (scan != null && ClientState.terrain && scan.mob().equals(ClientState.selected()) && !scan.tiles().isEmpty()) {
            add(blocks, HudLegend.terrain(scan.tiles().stream().anyMatch(tile -> tile.status() == 3)));
        }

        VillageData.View village = VillageClient.hasTarget() ? snapshot.village() : null;
        if (VillageOverlay.drawable(village)) {
            add(blocks, HudLegend.village(VillageClient.shown(VillageClient.Layer.AREA),
                    VillageClient.shown(VillageClient.Layer.NOW) || VillageClient.shown(VillageClient.Layer.DAY),
                    VillageClient.shown(VillageClient.Layer.MARKS)));
        }

        ApiaryData.View apiary = ApiaryClient.hasAnchor() ? snapshot.apiary() : null;
        if (ApiaryOverlay.drawable(apiary)) {
            add(blocks, HudLegend.bees(ApiaryClient.shown(ApiaryClient.Layer.REACH), ApiaryClient.shown(ApiaryClient.Layer.HEAT)));
        }
        return blocks;
    }

    private static void add(List<HudLegend.Block> blocks, HudLegend.Block block) {
        if (!block.entries().isEmpty()) blocks.add(block);
    }
}
