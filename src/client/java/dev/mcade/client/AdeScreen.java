package dev.mcade.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcade.core.HcManager;
import dev.mcade.core.HcModels.AgentState;
import dev.mcade.core.HcModels.SpaceInfo;
import dev.mcade.core.HcModels.TerminalInfo;
import dev.mcade.core.KeyEncoder;
import dev.mcade.core.TerminalCell;
import dev.mcade.core.TerminalEmulator;
import dev.mcade.core.TerminalSnapshot;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

import java.util.ArrayList;
import java.util.List;

/**
 * Full-screen Pure Minecraft Agentic Development Environment (ADE) powered by herdr-core (hc).
 * - Left sidebar: Herdr Spaces + Live Agents/Terminals
 * - Top bar: Active terminal header + MC bevel action buttons
 * - Main area: Live VT100/ANSI/256-color/truecolor terminal rendered with bundled JetBrains Mono
 * - Bottom bar: Pure Minecraft Hotbar (slots 1-9) + status counters
 */
public final class AdeScreen extends Screen {
    private static final int PAD = 6;
    private static final int HEADER_H = 26;
    private static final int HOTBAR_H = 34;
    private static final int SIDEBAR_W_DEFAULT = 180;
    private static float terminalScale = 1.0f;

    private final Screen parent;
    private final HcManager hc;
    private String selectedSpaceId = null; // null = ALL
    private String selectedAddress;
    private boolean sidebarCollapsed = false;

    private int sidebarScroll = 0;
    private int cellW = 6;
    private int cellH = 10;
    private int termX, termY, termW, termH;
    private int termCols = 80, termRows = 24;
    private int sideX, sideY, sideW, sideH;

    // Clickable hit regions rebuilt each render
    private record ClickRegion(int x, int y, int w, int h, Runnable action, String tooltip) {}
    private final List<ClickRegion> regions = new ArrayList<>();
    private String hoveredTooltip = null;

    public AdeScreen(Screen parent, HcManager hc, String initialTerminal) {
        super(Component.literal("Herdr ADE"));
        this.parent = parent;
        this.hc = hc;
        this.selectedAddress = initialTerminal;
    }

    public void selectTerminal(String address) {
        this.selectedAddress = address;
        if (address != null && !address.isBlank()) {
            hc.attach(address, termCols, termRows);
        }
    }

    @Override
    protected void init() {
        measureTerminalGrid();
        // Required in Minecraft 26.3 (SDL3) so charTyped() receives keyboard text input!
        minecraft.onTextInputFocusChange(this, true);
        hc.refreshNow();
        if (selectedAddress == null || selectedAddress.isBlank()) {
            selectedAddress = hc.getAttachedAddress();
        }
        if (selectedAddress == null || selectedAddress.isBlank()) {
            List<TerminalInfo> list = hc.getTerminals();
            for (TerminalInfo t : list) {
                if (t.isLive()) {
                    selectedAddress = t.address();
                    break;
                }
            }
        }
        if (selectedAddress != null && !selectedAddress.isBlank()) {
            hc.attach(selectedAddress, termCols, termRows);
        }
    }

    @Override
    public void removed() {
        minecraft.onTextInputFocusChange(this, false);
        super.removed();
    }

    @Override
    public void resize(int width, int height) {
        super.resize(width, height);
        measureTerminalGrid();
        if (hc.getAttachedAddress() != null) {
            hc.resize(termCols, termRows);
        }
    }

    private void measureTerminalGrid() {
        // Measure monospace cell width directly from Minecraft's bundled TTF font provider
        int measured = font.width(McStyle.monoChar("M", 0xFFFFFFFF, false, false, false, false));
        cellW = Math.max(5, measured);
        cellH = Math.max(9, font.lineHeight + 1);

        sideW = sidebarCollapsed ? 0 : Math.min(SIDEBAR_W_DEFAULT, Math.max(112, width / 4));
        sideX = PAD;
        sideY = PAD + HEADER_H + 4;
        sideH = Math.max(40, height - sideY - HOTBAR_H - PAD - 4);

        termX = sidebarCollapsed ? PAD : sideX + sideW + 4;
        termY = sideY;
        termW = Math.max(80, width - termX - PAD);
        termH = sideH;

        int innerW = Math.max(20, termW - 10);
        int innerH = Math.max(20, termH - 8);
        termCols = Math.max(24, (int) (innerW / (cellW * terminalScale)));
        termRows = Math.max(6, (int) (innerH / (cellH * terminalScale)));
    }

    private void adjustZoom(float delta) {
        float next = Math.round(Math.max(0.5f, Math.min(2.2f, terminalScale + delta)) * 10f) / 10f;
        if (next != terminalScale) {
            terminalScale = next;
            measureTerminalGrid();
            if (hc.getAttachedAddress() != null) {
                hc.resize(termCols, termRows);
            }
        }
    }

    private void resetZoom() {
        if (terminalScale != 1.0f) {
            terminalScale = 1.0f;
            measureTerminalGrid();
            if (hc.getAttachedAddress() != null) {
                hc.resize(termCols, termRows);
            }
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        // Crucial: ESC must pass through to the terminal (vim, Claude Code, etc.)!
        // Close with F12, RightShift+Esc, or the [X] button.
        return false;
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        int mods = event.modifiers();

        // Dedicated screen-close shortcuts so plain ESC reaches vim / Claude Code
        if (key == KeyEncoder.KEY_F12) {
            onClose();
            return true;
        }
        if (key == KeyEncoder.KEY_ESCAPE && event.hasShiftDown() && (event.hasControlDown() || event.hasAltDown() || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT))) {
            onClose();
            return true;
        }

        // Cmd+V / Ctrl+Shift+V: paste clipboard
        if (event.isPaste() || ((mods & KeyEncoder.MOD_SUPER) != 0 && key == KeyEncoder.KEY_V)) {
            pasteClipboard();
            return true;
        }
        // Cmd+C: copy screen text
        if ((mods & KeyEncoder.MOD_SUPER) != 0 && key == KeyEncoder.KEY_C) {
            copyScreen();
            return true;
        }
        // Cmd+1..9: quick-switch hotbar slots
        if ((mods & KeyEncoder.MOD_SUPER) != 0 && key >= KeyEncoder.KEY_1 && key <= KeyEncoder.KEY_9) {
            switchToHotbarSlot(key - KeyEncoder.KEY_1);
            return true;
        }
        // Cmd+N: new terminal
        if ((mods & KeyEncoder.MOD_SUPER) != 0 && key == KeyEncoder.KEY_N) {
            openNewDialog();
            return true;
        }
        // Cmd+W: close screen
        if ((mods & KeyEncoder.MOD_SUPER) != 0 && key == KeyEncoder.KEY_W) {
            onClose();
            return true;
        }
        // Cmd+= / Cmd++: zoom terminal in; Cmd+-: zoom out; Cmd+0: reset zoom
        if ((mods & KeyEncoder.MOD_SUPER) != 0 && (key == InputConstants.KEY_EQUALS || key == InputConstants.KEY_ADD)) {
            adjustZoom(0.1f);
            return true;
        }
        if ((mods & KeyEncoder.MOD_SUPER) != 0 && (key == InputConstants.KEY_MINUS || key == 86)) {
            adjustZoom(-0.1f);
            return true;
        }
        if ((mods & KeyEncoder.MOD_SUPER) != 0 && (key == InputConstants.KEY_0 || key == InputConstants.KEY_NUMPAD0)) {
            resetZoom();
            return true;
        }

        // Shift+PageUp/PageDown: scrollback
        if (event.hasShiftDown() && key == KeyEncoder.KEY_PAGE_UP) {
            hc.getEmulator().scrollBy(Math.max(1, termRows - 2));
            return true;
        }
        if (event.hasShiftDown() && key == KeyEncoder.KEY_PAGE_DOWN) {
            hc.getEmulator().scrollBy(-Math.max(1, termRows - 2));
            return true;
        }

        TerminalEmulator emu = hc.getEmulator();
        byte[] encoded = KeyEncoder.encodeKey(key, mods, emu.isApplicationCursor());
        if (encoded.length > 0) {
            hc.sendInput(encoded);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        int cp = event.codepoint();
        byte[] encoded = KeyEncoder.encodeChar(cp);
        if (encoded.length > 0) {
            hc.sendInput(encoded);
            return true;
        }
        return super.charTyped(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            double mx = event.x();
            double my = event.y();
            for (int i = regions.size() - 1; i >= 0; i--) {
                ClickRegion r = regions.get(i);
                if (McStyle.hit(mx, my, r.x, r.y, r.w, r.h)) {
                    playClick();
                    r.action.run();
                    return true;
                }
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
        if (McStyle.hit(mx, my, termX, termY, termW, termH)) {
            int lines = (int) Math.round(scrollY * 3);
            if (lines == 0) lines = scrollY > 0 ? 1 : -1;
            hc.getEmulator().scrollBy(lines);
            return true;
        }
        if (!sidebarCollapsed && McStyle.hit(mx, my, sideX, sideY, sideW, sideH)) {
            sidebarScroll = Math.max(0, sidebarScroll - (int) Math.signum(scrollY));
            return true;
        }
        return super.mouseScrolled(mx, my, scrollX, scrollY);
    }

    private void playClick() {
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.value(), 1.0f));
    }

    private void pasteClipboard() {
        String text = minecraft.keyboardHandler.getClipboard();
        if (text != null && !text.isEmpty()) {
            byte[] data = KeyEncoder.encodePaste(text, hc.getEmulator().isBracketedPaste());
            hc.sendInput(data);
        }
    }

    private void copyScreen() {
        String text = hc.getEmulator().getPlainText();
        minecraft.keyboardHandler.setClipboard(text);
        AdeToast.pushSimple("Copied!", "Terminal screen copied", McStyle.TEXT_DIAMOND, "C");
    }

    private void openNewDialog() {
        TerminalInfo cur = hc.getTerminal(selectedAddress);
        String cwd = cur != null ? cur.effectiveCwd() : System.getProperty("user.home", "/");
        minecraft.gui.setScreen(new NewTerminalScreen(this, hc, cwd, termCols, termRows));
    }

    private void switchToHotbarSlot(int index) {
        List<TerminalInfo> live = filteredTerminals().stream().filter(TerminalInfo::isLive).toList();
        if (index >= 0 && index < live.size()) {
            selectTerminal(live.get(index).address());
        }
    }

    private List<TerminalInfo> filteredTerminals() {
        List<TerminalInfo> all = hc.getTerminals();
        if (selectedSpaceId == null) return all;
        return all.stream().filter(t -> selectedSpaceId.equals(t.spaceId())).toList();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        regions.clear();
        hoveredTooltip = null;
        long now = System.currentTimeMillis();

        // Dark obsidian translucent backdrop
        g.fill(0, 0, width, height, McStyle.BG_BACKDROP);

        List<TerminalInfo> allTerminals = hc.getTerminals();
        List<TerminalInfo> visibleTerminals = filteredTerminals();
        TerminalInfo active = hc.getTerminal(selectedAddress);

        drawHeaderBar(g, mouseX, mouseY, active, now);
        if (!sidebarCollapsed) {
            drawSidebar(g, mouseX, mouseY, allTerminals, visibleTerminals, now);
        }
        drawTerminalWell(g, now);
        drawHotbar(g, mouseX, mouseY, visibleTerminals, now);

        // Advancement toast inside ADE screen too
        AdeToast.render(g, font, width);

        if (hoveredTooltip != null && !hoveredTooltip.isEmpty()) {
            int tw = font.width(hoveredTooltip) + 8;
            int tx = Math.min(width - tw - 4, mouseX + 8);
            int ty = Math.max(4, mouseY - 16);
            McStyle.drawRaisedPanel(g, tx, ty, tw, 15, 0xF0181520);
            g.text(font, hoveredTooltip, tx + 4, ty + 4, McStyle.TEXT_WHITE, false);
        }
    }

    private void drawHeaderBar(GuiGraphicsExtractor g, int mx, int my, TerminalInfo active, long now) {
        int x = PAD;
        int y = PAD;
        int w = width - PAD * 2;
        McStyle.drawRaisedPanel(g, x, y, w, HEADER_H, McStyle.PANEL_BG);

        // Sidebar collapse button
        addBtn(g, mx, my, x + 4, y + 4, 18, 18, sidebarCollapsed ? ">" : "<",
                McStyle.BTN_BG, McStyle.BTN_HOVER, () -> {
                    sidebarCollapsed = !sidebarCollapsed;
                    measureTerminalGrid();
                    if (hc.getAttachedAddress() != null) hc.resize(termCols, termRows);
                }, "Toggle Sidebar");

        // Brand / active terminal info
        int tx = x + 26;
        if (active != null) {
            int col = McStyle.stateColor(active.agentState());
            String glyph = McStyle.stateGlyph(active.agentState(), now);
            g.text(font, glyph, tx, y + 9, col, true);
            tx += 10;
            String title = McStyle.clip(font, active.displayName(), Math.max(50, w - 410));
            g.text(font, title, tx, y + 9, McStyle.TEXT_GOLD, true);
            tx += font.width(title) + 8;
            String meta = termCols + "x" + termRows;
            if (tx + font.width(meta) < x + w - 280) {
                g.text(font, meta, tx, y + 9, McStyle.TEXT_MUTED, false);
            }
        } else {
            g.text(font, "Herdr ADE  [Pure Minecraft]", tx, y + 9, McStyle.TEXT_GOLD, true);
        }

        // Right-aligned action buttons
        int bx = x + w - 4;
        bx -= 18;
        addBtn(g, mx, my, bx, y + 4, 18, 18, "X", McStyle.BTN_DANGER, McStyle.BTN_DANGER_HOVER, this::onClose, "Close (F12 / RShift+Esc)");

        bx -= 28;
        addBtn(g, mx, my, bx, y + 4, 26, 18, "Kill", McStyle.BTN_DANGER, McStyle.BTN_DANGER_HOVER, () -> {
            if (selectedAddress != null) hc.kill(selectedAddress);
        }, "Kill active terminal");

        bx -= 26;
        addBtn(g, mx, my, bx, y + 4, 24, 18, "^C", McStyle.BTN_BG, McStyle.BTN_HOVER, () -> {
            if (selectedAddress != null) hc.interrupt(selectedAddress);
            else hc.sendInput(new byte[]{0x03});
        }, "Interrupt (Ctrl+C)");

        bx -= 36;
        addBtn(g, mx, my, bx, y + 4, 34, 18, "Paste", McStyle.BTN_BG, McStyle.BTN_HOVER, this::pasteClipboard, "Paste (Cmd+V)");

        bx -= 32;
        addBtn(g, mx, my, bx, y + 4, 30, 18, "Copy", McStyle.BTN_BG, McStyle.BTN_HOVER, this::copyScreen, "Copy screen");

        bx -= 34;
        addBtn(g, mx, my, bx, y + 4, 32, 18, "+New", McStyle.BTN_ACCENT, McStyle.BTN_ACCENT_HOVER, this::openNewDialog, "New Terminal / Agent (Cmd+N)");

        bx -= 20;
        addBtn(g, mx, my, bx, y + 4, 18, 18, "R", McStyle.BTN_BG, McStyle.BTN_HOVER, hc::refreshNow, "Refresh hc");

        bx -= 18;
        addBtn(g, mx, my, bx, y + 4, 16, 18, "+", McStyle.BTN_BG, McStyle.BTN_HOVER, () -> adjustZoom(0.1f), "Zoom In (Cmd +)");

        String zoomTxt = Math.round(terminalScale * 100f) + "%";
        int zw = font.width(zoomTxt) + 6;
        bx -= zw + 2;
        addBtn(g, mx, my, bx, y + 4, zw, 18, zoomTxt, McStyle.PANEL_BG_DARK, McStyle.BTN_HOVER, this::resetZoom, "Reset Zoom (Cmd 0)");

        bx -= 18;
        addBtn(g, mx, my, bx, y + 4, 16, 18, "-", McStyle.BTN_BG, McStyle.BTN_HOVER, () -> adjustZoom(-0.1f), "Zoom Out (Cmd -)");
    }

    private void drawSidebar(GuiGraphicsExtractor g, int mx, int my, List<TerminalInfo> all, List<TerminalInfo> visible, long now) {
        McStyle.drawRaisedPanel(g, sideX, sideY, sideW, sideH, McStyle.PANEL_BG_DARK);

        int y = sideY + 6;
        g.text(font, "SPACES", sideX + 7, y, McStyle.TEXT_MUTED, false);
        y += 11;

        // ALL pill
        addSlotRow(g, mx, my, sideX + 5, y, sideW - 10, 14, selectedSpaceId == null, McStyle.TEXT_GOLD,
                "ALL (" + all.stream().filter(TerminalInfo::isLive).count() + ")", () -> {
                    selectedSpaceId = null;
                    sidebarScroll = 0;
                }, "Show all spaces");
        y += 16;

        List<SpaceInfo> spaces = hc.getSpaces();
        int maxSpaces = Math.min(spaces.size(), 5);
        for (int i = 0; i < maxSpaces; i++) {
            SpaceInfo sp = spaces.get(i);
            boolean sel = sp.id().equals(selectedSpaceId);
            String label = McStyle.clip(font, sp.displayName(), sideW - 22);
            addSlotRow(g, mx, my, sideX + 5, y, sideW - 10, 14, sel, McStyle.TEXT_DIAMOND,
                    label, () -> {
                        selectedSpaceId = sp.id();
                        sidebarScroll = 0;
                    }, sp.folder());
            y += 15;
        }

        // Divider
        y += 3;
        g.fill(sideX + 5, y, sideX + sideW - 5, y + 1, McStyle.PANEL_HI);
        y += 5;

        g.text(font, "AGENTS", sideX + 7, y, McStyle.TEXT_MUTED, false);
        y += 11;

        int listBottom = sideY + sideH - 5;
        int rowH = 26;
        int maxRows = Math.max(1, (listBottom - y) / (rowH + 2));
        sidebarScroll = Math.max(0, Math.min(sidebarScroll, Math.max(0, visible.size() - maxRows)));

        for (int i = sidebarScroll; i < visible.size() && (y + rowH <= listBottom); i++) {
            TerminalInfo t = visible.get(i);
            boolean sel = t.address().equals(selectedAddress);
            boolean hov = McStyle.hit(mx, my, sideX + 5, y, sideW - 10, rowH);
            int col = McStyle.stateColor(t.agentState());

            McStyle.drawSlot(g, sideX + 5, y, sideW - 10, rowH, sel, hov, col);
            // Left pixel status bar
            g.fill(sideX + 7, y + 2, sideX + 10, y + rowH - 2, col);

            String glyph = McStyle.stateGlyph(t.agentState(), now);
            String name = McStyle.clip(font, t.shortLabel(), sideW - 30);
            g.text(font, glyph + " " + name, sideX + 13, y + 4, t.isLive() ? McStyle.TEXT_WHITE : McStyle.TEXT_MUTED, sel);

            String folder = t.shortFolder();
            String sub = (folder.isEmpty() ? t.agentApp() : folder) + " · " + t.address();
            g.text(font, McStyle.clip(font, sub, sideW - 22), sideX + 13, y + 14, col, false);

            final String addr = t.address();
            String tip = t.displayName() + (folder.isEmpty() ? "" : " (" + folder + ")")
                    + (t.agentMsg().isEmpty() ? "" : "\n" + t.agentMsg());
            regions.add(new ClickRegion(sideX + 5, y, sideW - 10, rowH, () -> selectTerminal(addr), tip));
            if (hov) hoveredTooltip = t.displayName() + (folder.isEmpty() ? "" : " · " + folder);
            y += rowH + 2;
        }
    }

    private void drawTerminalWell(GuiGraphicsExtractor g, long now) {
        McStyle.drawRecessedWell(g, termX, termY, termW, termH, TerminalCell.DEFAULT_BG);

        if (!hc.isConnected()) {
            g.centeredText(font, "herdr-core (hc) offline", termX + termW / 2, termY + termH / 2 - 16, McStyle.TEXT_REDSTONE);
            g.centeredText(font, "Install/start Herdr from https://herdr.dev", termX + termW / 2, termY + termH / 2 - 2, McStyle.TEXT_GOLD);
            String err = hc.getLastError().isEmpty() ? "Reconnecting automatically..." : McStyle.clip(font, hc.getLastError(), termW - 24);
            g.centeredText(font, err, termX + termW / 2, termY + termH / 2 + 12, McStyle.TEXT_MUTED);
            return;
        }

        if (selectedAddress == null) {
            g.centeredText(font, "Select an agent on the left or click [+New]",
                    termX + termW / 2, termY + termH / 2 - 4, McStyle.TEXT_MUTED);
            return;
        }

        TerminalSnapshot snap = hc.getEmulator().snapshot();
        int ox = termX + 5;
        int oy = termY + 4;
        boolean blinkOn = (now / 530L) % 2 == 0;

        g.enableScissor(termX + 2, termY + 2, termX + termW - 2, termY + termH - 2);
        g.pose().pushMatrix();
        g.pose().translate(ox, oy);
        g.pose().scale(terminalScale, terminalScale);

        int maxDrawRows = Math.min(snap.rows, termRows);
        int maxDrawCols = Math.min(snap.cols, termCols);

        for (int r = 0; r < maxDrawRows; r++) {
            TerminalSnapshot.Row row = snap.lines[r];
            int py = r * cellH;

            // 1. Batch background spans for fast rendering
            int c = 0;
            while (c < maxDrawCols) {
                int bg = resolveBg(row.bg[c], row.fg[c], row.flags[c]);
                int end = c + 1;
                while (end < maxDrawCols && resolveBg(row.bg[end], row.fg[end], row.flags[end]) == bg) {
                    end++;
                }
                if (bg != TerminalCell.DEFAULT_BG) {
                    g.fill(c * cellW, py, end * cellW, py + cellH, bg);
                }
                c = end;
            }

            // 2. Render text runs grouped by foreground + style flags
            c = 0;
            while (c < maxDrawCols) {
                int cp = row.codePoints[c];
                if (cp == ' ' && (row.flags[c] & (TerminalCell.UNDERLINE | TerminalCell.STRIKE)) == 0) {
                    c++;
                    continue;
                }
                int fg = resolveFg(row.fg[c], row.bg[c], row.flags[c]);
                byte fl = row.flags[c];
                StringBuilder run = new StringBuilder();
                int startC = c;
                while (c < maxDrawCols
                        && resolveFg(row.fg[c], row.bg[c], row.flags[c]) == fg
                        && row.flags[c] == fl) {
                    int ch = row.codePoints[c];
                    run.appendCodePoint(ch == 0 ? ' ' : ch);
                    c++;
                }
                boolean bold = (fl & TerminalCell.BOLD) != 0;
                boolean italic = (fl & TerminalCell.ITALIC) != 0;
                boolean underline = (fl & TerminalCell.UNDERLINE) != 0;
                boolean strike = (fl & TerminalCell.STRIKE) != 0;
                Component comp = McStyle.monoChar(run.toString(), fg, bold, italic, underline, strike);
                g.text(font, comp, startC * cellW, py + 1, fg, false);
            }
        }

        // 3. Draw blinking block cursor
        if (snap.cursorVisible && blinkOn && snap.cursorRow >= 0 && snap.cursorRow < maxDrawRows && snap.cursorCol >= 0 && snap.cursorCol < maxDrawCols) {
            int cx = snap.cursorCol * cellW;
            int cy = snap.cursorRow * cellH;
            g.fill(cx, cy, cx + cellW, cy + cellH, 0xCC5FE0EE);
            int curCp = snap.lines[snap.cursorRow].codePoints[snap.cursorCol];
            if (curCp > ' ') {
                String ch = new String(Character.toChars(curCp));
                g.text(font, McStyle.monoChar(ch, 0xFF100E16, true, false, false, false), cx, cy + 1, 0xFF100E16, false);
            }
        }

        g.pose().popMatrix();

        // 4. Scrollback indicator badge
        if (snap.scrollOffset > 0) {
            String badge = "SCROLL +" + snap.scrollOffset + " (Shift+PgDn)";
            int bw = font.width(badge) + 8;
            int bx = termX + termW - bw - 6;
            int by = termY + 6;
            McStyle.drawRaisedPanel(g, bx, by, bw, 14, 0xE02A2438);
            g.text(font, badge, bx + 4, by + 3, McStyle.TEXT_GOLD, false);
        }

        g.disableScissor();
    }

    private void drawHotbar(GuiGraphicsExtractor g, int mx, int my, List<TerminalInfo> visible, long now) {
        int x = PAD;
        int y = height - HOTBAR_H - PAD;
        int w = width - PAD * 2;
        McStyle.drawRaisedPanel(g, x, y, w, HOTBAR_H, McStyle.PANEL_BG);

        List<TerminalInfo> live = visible.stream().filter(TerminalInfo::isLive).toList();
        int rightReserve = 165;
        int slotsAreaW = Math.max(100, w - rightReserve);
        int slotCount = 9;
        int slotW = Math.min(112, Math.max(30, (slotsAreaW - 8) / slotCount - 2));
        int slotH = 24;
        int sy = y + 5;

        for (int i = 0; i < slotCount; i++) {
            int sx = x + 6 + i * (slotW + 2);
            TerminalInfo t = i < live.size() ? live.get(i) : null;
            boolean sel = t != null && t.address().equals(selectedAddress);
            boolean hov = McStyle.hit(mx, my, sx, sy, slotW, slotH);
            int accent = t != null ? McStyle.stateColor(t.agentState()) : McStyle.PANEL_HI;

            McStyle.drawSlot(g, sx, sy, slotW, slotH, sel, hov, sel ? McStyle.TEXT_GOLD : accent);
            g.text(font, String.valueOf(i + 1), sx + 3, sy + 2, McStyle.TEXT_MUTED, false);

            if (t != null) {
                g.fill(sx + slotW - 7, sy + 3, sx + slotW - 3, sy + 7, accent);
                String lbl = McStyle.clip(font, t.shortLabel(), slotW - 8);
                g.text(font, lbl, sx + 4, sy + 13, sel ? McStyle.TEXT_WHITE : 0xFFC5C0D2, false);
                final String addr = t.address();
                regions.add(new ClickRegion(sx, sy, slotW, slotH, () -> selectTerminal(addr), t.displayName()));
                if (hov) hoveredTooltip = (i + 1) + ": " + t.displayName() + " [" + t.agentState().label() + "]";
            }
        }

        // Right-hand status counters (like MC XP/status badges)
        int blocked = hc.countByState(AgentState.BLOCKED);
        int working = hc.countByState(AgentState.WORKING);
        int done = hc.countByState(AgentState.DONE);
        int rx = x + w - 8;

        String hcStr = hc.isConnected() ? "HC " + hc.getServerVersion() : "HC OFF";
        rx -= font.width(hcStr);
        g.text(font, hcStr, rx, y + 7, hc.isConnected() ? McStyle.TEXT_EMERALD : McStyle.TEXT_REDSTONE, false);

        String counts = "!" + blocked + " *" + working + " ✓" + done;
        int cx = x + w - 8 - font.width(counts);
        g.text(font, counts, cx, y + 19, blocked > 0 ? McStyle.TEXT_REDSTONE : McStyle.TEXT_DIAMOND, false);
    }

    private void addBtn(GuiGraphicsExtractor g, int mx, int my, int x, int y, int w, int h, String label, int bg, int bgHover, Runnable action, String tip) {
        boolean hov = McStyle.hit(mx, my, x, y, w, h);
        McStyle.drawButton(g, font, x, y, w, h, label, hov, bg, bgHover);
        regions.add(new ClickRegion(x, y, w, h, action, tip));
        if (hov) hoveredTooltip = tip;
    }

    private void addSlotRow(GuiGraphicsExtractor g, int mx, int my, int x, int y, int w, int h, boolean sel, int accent, String label, Runnable action, String tip) {
        boolean hov = McStyle.hit(mx, my, x, y, w, h);
        McStyle.drawSlot(g, x, y, w, h, sel, hov, accent);
        g.text(font, label, x + 5, y + 3, sel ? McStyle.TEXT_WHITE : McStyle.TEXT_MUTED, sel);
        regions.add(new ClickRegion(x, y, w, h, action, tip));
        if (hov && tip != null && !tip.isEmpty()) hoveredTooltip = tip;
    }

    private static int resolveFg(int fg, int bg, byte flags) {
        int c = (flags & TerminalCell.INVERSE) != 0 ? bg : fg;
        if ((flags & TerminalCell.DIM) != 0) {
            int r = ((c >> 16) & 0xFF) * 2 / 3;
            int gr = ((c >> 8) & 0xFF) * 2 / 3;
            int b = (c & 0xFF) * 2 / 3;
            c = 0xFF000000 | (r << 16) | (gr << 8) | b;
        }
        return c;
    }

    private static int resolveBg(int bg, int fg, byte flags) {
        return (flags & TerminalCell.INVERSE) != 0 ? fg : bg;
    }
}
