package dev.mcade.client;

import dev.mcade.core.HcModels.AgentState;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;

/**
 * Pure Minecraft-styled obsidian/deepslate GUI drawing primitives.
 */
public final class McStyle {
    public static final Identifier TERMINAL_FONT_ID = Identifier.fromNamespaceAndPath("mcade", "terminal");
    public static final FontDescription TERMINAL_FONT = new FontDescription.Resource(TERMINAL_FONT_ID);
    public static final Style TERMINAL_STYLE_BASE = Style.EMPTY.withFont(TERMINAL_FONT);

    // Classic MC dark inventory / command-block palette
    public static final int BLACK = 0xFF000000;
    public static final int BG_BACKDROP = 0xD00B0A10;
    public static final int PANEL_BG = 0xFF23202A;
    public static final int PANEL_BG_DARK = 0xFF191720;
    public static final int PANEL_HI = 0xFF565066;
    public static final int PANEL_LO = 0xFF0E0C12;

    public static final int WELL_BG = 0xFF100E16;
    public static final int WELL_HI = 0xFF3A3548;
    public static final int WELL_LO = 0xFF060508;

    public static final int SLOT_BG = 0xFF2D2936;
    public static final int SLOT_HOVER = 0xFF3A3447;
    public static final int SLOT_ACTIVE = 0xFF22303C;
    public static final int SLOT_HI = 0xFF4F495E;
    public static final int SLOT_LO = 0xFF141118;

    public static final int TEXT_WHITE = 0xFFF2F0FA;
    public static final int TEXT_MUTED = 0xFF9C96AD;
    public static final int TEXT_GOLD = 0xFFF2CC60;
    public static final int TEXT_DIAMOND = 0xFF5FE0EE;
    public static final int TEXT_EMERALD = 0xFF6EF088;
    public static final int TEXT_REDSTONE = 0xFFFF5E8A;
    public static final int TEXT_WARN = 0xFFFFAA44;

    public static final int BTN_BG = 0xFF3C3748;
    public static final int BTN_HOVER = 0xFF4E4760;
    public static final int BTN_DANGER = 0xFF6B2838;
    public static final int BTN_DANGER_HOVER = 0xFF8A344A;
    public static final int BTN_ACCENT = 0xFF2A5866;
    public static final int BTN_ACCENT_HOVER = 0xFF387688;

    private static final String[] SPINNER = {"|", "/", "-", "\\"};

    private McStyle() {}

    public static void drawRaisedPanel(GuiGraphicsExtractor g, int x, int y, int w, int h, int bg) {
        if (w < 4 || h < 4) return;
        // 1px pure black Minecraft outer border
        g.fill(x, y, x + w, y + h, BLACK);
        // Inner bevel
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, PANEL_LO);
        g.fill(x + 1, y + 1, x + w - 2, y + h - 2, PANEL_HI);
        g.fill(x + 2, y + 2, x + w - 2, y + h - 2, bg);
    }

    public static void drawRecessedWell(GuiGraphicsExtractor g, int x, int y, int w, int h, int bg) {
        if (w < 4 || h < 4) return;
        g.fill(x, y, x + w, y + h, BLACK);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, WELL_HI);
        g.fill(x + 1, y + 1, x + w - 2, y + h - 2, WELL_LO);
        g.fill(x + 2, y + 2, x + w - 2, y + h - 2, bg);
    }

    public static void drawSlot(GuiGraphicsExtractor g, int x, int y, int w, int h, boolean selected, boolean hovered, int accent) {
        int bg = selected ? SLOT_ACTIVE : (hovered ? SLOT_HOVER : SLOT_BG);
        g.fill(x, y, x + w, y + h, selected ? accent : BLACK);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, selected ? accent : SLOT_HI);
        g.fill(x + 1, y + 1, x + w - 2, y + h - 2, selected ? bg : SLOT_LO);
        g.fill(x + 2, y + 2, x + w - 2, y + h - 2, bg);
    }

    public static void drawButton(GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, String label, boolean hovered, int bg, int bgHover) {
        g.fill(x, y, x + w, y + h, BLACK);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0xFF15121A);
        g.fill(x + 1, y + 1, x + w - 2, y + h - 2, hovered ? 0xFF7B7490 : 0xFF5D576E);
        g.fill(x + 2, y + 2, x + w - 2, y + h - 2, hovered ? bgHover : bg);
        int textX = x + (w - font.width(label)) / 2;
        int textY = y + (h - 8) / 2;
        g.text(font, label, textX, textY, TEXT_WHITE, true);
    }

    public static int stateColor(AgentState state) {
        return switch (state) {
            case BLOCKED -> TEXT_REDSTONE;
            case ERROR -> 0xFFFF5555;
            case WORKING -> TEXT_DIAMOND;
            case DONE -> TEXT_EMERALD;
            case IDLE -> TEXT_MUTED;
            case UNKNOWN -> 0xFFB0AABF;
        };
    }

    public static String stateGlyph(AgentState state, long nowMs) {
        return switch (state) {
            case BLOCKED -> "!";
            case ERROR -> "✖";
            case WORKING -> SPINNER[(int) ((nowMs / 150L) % SPINNER.length)];
            case DONE -> "✓";
            case IDLE -> "·";
            case UNKNOWN -> ">";
        };
    }

    public static boolean hit(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    public static String clip(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 4) return "";
        if (font.width(text) <= maxWidth) return text;
        String dots = "..";
        int limit = Math.max(0, maxWidth - font.width(dots));
        return font.plainSubstrByWidth(text, limit) + dots;
    }

    public static Component monoChar(String s, int argb, boolean bold, boolean italic, boolean underline, boolean strike) {
        Style st = TERMINAL_STYLE_BASE.withColor(argb & 0x00FFFFFF);
        if (bold) st = st.withBold(true);
        if (italic) st = st.withItalic(true);
        if (underline) st = st.withUnderlined(true);
        if (strike) st = st.withStrikethrough(true);
        return Component.literal(s).setStyle(st);
    }
}
