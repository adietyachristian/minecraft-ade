package dev.mcade.client;

import dev.mcade.core.HcManager;
import dev.mcade.core.HcModels.AgentState;
import dev.mcade.core.HcModels.TerminalInfo;
import dev.mcade.core.WorldAnchor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.List;

/**
 * Toggleable compact corner HUD panel for in-game agent monitoring.
 */
public final class AdeHud {
    private static boolean visible = true;
    private static WorldAnchor targetedAnchor = null;

    private AdeHud() {}

    public static void setTargetedAnchor(WorldAnchor anchor) {
        targetedAnchor = anchor;
    }

    public static boolean isVisible() {
        return visible;
    }

    public static void toggle() {
        visible = !visible;
    }

    public static void render(GuiGraphicsExtractor g, HcManager hc) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui.screen() instanceof AdeScreen || mc.gui.screen() instanceof NewTerminalScreen) {
            return;
        }
        Font font = mc.font;
        int toastY = 8;
        if (visible) {
            List<TerminalInfo> live = hc.getTerminals().stream().filter(TerminalInfo::isLive).toList();
            int show = Math.min(4, live.size());
            int w = 186;
            int h = 22 + (show == 0 ? 12 : show * 12);
            // Anchor top-right so it never overlaps MiniHUD coords in top-left
            int x = mc.getWindow().getGuiScaledWidth() - w - 6;
            int y = 6;
            toastY = y + h + 6;

            McStyle.drawRaisedPanel(g, x, y, w, h, 0xCC1E1B26);
            int statusCol = hc.isConnected() ? McStyle.TEXT_EMERALD : McStyle.TEXT_REDSTONE;
            g.fill(x + 6, y + 7, x + 10, y + 11, statusCol);
            g.text(font, "Herdr ADE", x + 14, y + 5, McStyle.TEXT_GOLD, true);

            int blocked = hc.countByState(AgentState.BLOCKED);
            int working = hc.countByState(AgentState.WORKING);
            String badge = (blocked > 0 ? "!" + blocked + " " : "") + "*" + working + " [F8]";
            g.text(font, badge, x + w - font.width(badge) - 5, y + 5, blocked > 0 ? McStyle.TEXT_REDSTONE : McStyle.TEXT_MUTED, false);

            g.fill(x + 4, y + 16, x + w - 4, y + 17, McStyle.PANEL_HI);

            long now = System.currentTimeMillis();
            if (show == 0) {
                String msg = hc.isConnected() ? "No live agents" : "hc offline";
                g.text(font, msg, x + 7, y + 20, McStyle.TEXT_MUTED, false);
            } else {
                for (int i = 0; i < show; i++) {
                    TerminalInfo t = live.get(i);
                    int ry = y + 20 + i * 12;
                    int col = McStyle.stateColor(t.agentState());
                    String glyph = McStyle.stateGlyph(t.agentState(), now);
                    g.text(font, glyph, x + 7, ry, col, true);
                    String name = McStyle.clip(font, t.shortLabel(), w - 50);
                    g.text(font, name, x + 17, ry, McStyle.TEXT_WHITE, false);
                    String elapsed = t.elapsedLabel(now);
                    String st = elapsed.isEmpty() ? t.agentState().label() : elapsed;
                    g.text(font, st, x + w - font.width(st) - 6, ry, col, false);
                }
            }
        }
        // Crosshair interaction prompt when looking at a 3D Monitor or Voxel Agent NPC
        if (targetedAnchor != null) {
            TerminalInfo ti = hc.getTerminal(targetedAnchor.terminalAddress());
            String name = ti != null ? ti.shortLabel() : targetedAnchor.terminalAddress();
            String kindStr = targetedAnchor.kind() == WorldAnchor.Kind.NPC ? "Agent " : "Monitor ";
            String stateStr = ti != null ? " · " + ti.agentState().label() : "";
            String prompt = "[F10] " + kindStr + name + stateStr;
            int pw = font.width(prompt) + 12;
            int px = (mc.getWindow().getGuiScaledWidth() - pw) / 2;
            int py = mc.getWindow().getGuiScaledHeight() / 2 + 14;
            McStyle.drawRaisedPanel(g, px, py, pw, 16, 0xDD1A1722);
            int pcol = ti != null ? McStyle.stateColor(ti.agentState()) : McStyle.TEXT_GOLD;
            g.text(font, prompt, px + 6, py + 4, pcol, true);
        }

        AdeToast.render(g, font, mc.getWindow().getGuiScaledWidth(), toastY);
    }
}
