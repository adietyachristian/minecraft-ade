package dev.mcade.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.mcade.core.HcManager;
import dev.mcade.core.HcModels.AgentState;
import dev.mcade.core.HcModels.RecentWorkspace;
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

import java.util.*;

/**
 * Full-screen Pure Minecraft Agentic Development Environment (ADE) powered by herdr-core (hc).
 * Full Herdr parity:
 * - Accurate resolved Spaces + Recent Workspaces + Tab Bar
 * - Sub-agent tree grouping + Settled tabs toggle + Live elapsed timers + status.msg
 * - Seen/turn sync (marks DONE -> IDLE in both MCADE & Herdr desktop app)
 * - 2-pane horizontal Split View (Cmd+D or [Split] button)
 * - TUI SGR mouse forwarding (?1000/?1002/?1003/?1006) + Drag-to-select copy
 * - Quick jump shortcuts: Cmd+Left/Right, Cmd+Shift+B (next blocked/error), Cmd+1..9, Cmd+/-/0
 */
public final class AdeScreen extends Screen {
    private static final int PAD = 6;
    private static final int HEADER_H = 26;
    private static final int TAB_BAR_H = 20;
    private static final int HOTBAR_H = 34;
    private static final int SIDEBAR_W_DEFAULT = 186;
    private static float terminalScale = 1.0f;

    private final Screen parent;
    private final HcManager hc;
    private String selectedSpaceId = null; // null = ALL
    private String selectedAddress;
    private String secondaryAddress = null;
    private boolean splitMode = false;
    private boolean focusPrimary = true;
    private boolean sidebarCollapsed = false;
    private boolean showSettled = false;
    private boolean showRecent = false;

    private int sidebarScroll = 0;
    private int cellW = 6;
    private int cellH = 10;

    // Layout geometry
    private int sideX, sideY, sideW, sideH;
    private int tabBarX, tabBarY, tabBarW;
    private int p1X, p1Y, p1W, p1H, p1Cols = 80, p1Rows = 24;
    private int p2X, p2Y, p2W, p2H, p2Cols = 40, p2Rows = 24;

    // Text selection state (in cell coords of focused pane)
    private boolean selecting = false;
    private boolean hasSelection = false;
    private int selStartRow, selStartCol, selEndRow, selEndCol;
    private boolean selOnPrimary = true;

    // TUI mouse tracking button press state
    private int activeMouseBtn = -1;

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
        if (address == null || address.isBlank()) return;
        clearSelection();
        if (focusPrimary || !splitMode) {
            this.selectedAddress = address;
            hc.attach(address, p1Cols, p1Rows);
        } else {
            this.secondaryAddress = address;
            hc.attachSecondary(address, p2Cols, p2Rows);
        }
        hc.markSeen(address);
    }

    private String focusedAddress() {
        return (splitMode && !focusPrimary) ? secondaryAddress : selectedAddress;
    }

    private TerminalEmulator focusedEmulator() {
        return (splitMode && !focusPrimary) ? hc.getSecondaryEmulator() : hc.getEmulator();
    }

    private void sendFocusedInput(byte[] data) {
        if (splitMode && !focusPrimary) hc.sendSecondaryInput(data);
        else hc.sendInput(data);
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
            for (TerminalInfo t : hc.getTerminals()) {
                if (t.isLive()) {
                    selectedAddress = t.address();
                    break;
                }
            }
        }
        if (selectedAddress != null && !selectedAddress.isBlank()) {
            hc.attach(selectedAddress, p1Cols, p1Rows);
            hc.markSeen(selectedAddress);
        }
        if (splitMode && secondaryAddress != null && !secondaryAddress.isBlank()) {
            hc.attachSecondary(secondaryAddress, p2Cols, p2Rows);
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
        if (hc.getAttachedAddress() != null) hc.resize(p1Cols, p1Rows);
        if (splitMode && hc.getSecondaryAddress() != null) hc.resizeSecondary(p2Cols, p2Rows);
    }

    private void measureTerminalGrid() {
        int measured = font.width(McStyle.monoChar("M", 0xFFFFFFFF, false, false, false, false));
        cellW = Math.max(5, measured);
        cellH = Math.max(9, font.lineHeight + 1);

        sideW = sidebarCollapsed ? 0 : Math.min(SIDEBAR_W_DEFAULT, Math.max(120, width / 4));
        sideX = PAD;
        sideY = PAD + HEADER_H + 4;
        sideH = Math.max(40, height - sideY - HOTBAR_H - PAD - 4);

        tabBarX = sidebarCollapsed ? PAD : sideX + sideW + 4;
        tabBarY = sideY;
        tabBarW = Math.max(80, width - tabBarX - PAD);

        int areaY = tabBarY + TAB_BAR_H + 3;
        int areaH = Math.max(40, sideH - TAB_BAR_H - 3);

        if (splitMode) {
            int gap = 4;
            int half = Math.max(60, (tabBarW - gap) / 2);
            p1X = tabBarX; p1Y = areaY; p1W = half; p1H = areaH;
            p2X = tabBarX + half + gap; p2Y = areaY; p2W = Math.max(60, tabBarW - half - gap); p2H = areaH;
        } else {
            p1X = tabBarX; p1Y = areaY; p1W = tabBarW; p1H = areaH;
            p2X = 0; p2Y = 0; p2W = 0; p2H = 0;
        }

        p1Cols = Math.max(20, (int) (Math.max(20, p1W - 10) / (cellW * terminalScale)));
        p1Rows = Math.max(6, (int) (Math.max(20, p1H - 8) / (cellH * terminalScale)));
        if (splitMode) {
            p2Cols = Math.max(20, (int) (Math.max(20, p2W - 10) / (cellW * terminalScale)));
            p2Rows = Math.max(6, (int) (Math.max(20, p2H - 8) / (cellH * terminalScale)));
        }
    }

    private void toggleSplit() {
        splitMode = !splitMode;
        if (splitMode) {
            if (secondaryAddress == null || secondaryAddress.equals(selectedAddress)) {
                for (TerminalInfo t : filteredTerminals(false)) {
                    if (t.isLive() && !t.address().equals(selectedAddress)) {
                        secondaryAddress = t.address();
                        break;
                    }
                }
            }
            measureTerminalGrid();
            if (hc.getAttachedAddress() != null) hc.resize(p1Cols, p1Rows);
            if (secondaryAddress != null) hc.attachSecondary(secondaryAddress, p2Cols, p2Rows);
        } else {
            focusPrimary = true;
            hc.detachSecondary();
            measureTerminalGrid();
            if (hc.getAttachedAddress() != null) hc.resize(p1Cols, p1Rows);
        }
    }

    private void adjustZoom(float delta) {
        float next = Math.round(Math.max(0.5f, Math.min(2.2f, terminalScale + delta)) * 10f) / 10f;
        if (next != terminalScale) {
            terminalScale = next;
            measureTerminalGrid();
            if (hc.getAttachedAddress() != null) hc.resize(p1Cols, p1Rows);
            if (splitMode && hc.getSecondaryAddress() != null) hc.resizeSecondary(p2Cols, p2Rows);
        }
    }

    private void resetZoom() {
        if (terminalScale != 1.0f) {
            terminalScale = 1.0f;
            measureTerminalGrid();
            if (hc.getAttachedAddress() != null) hc.resize(p1Cols, p1Rows);
            if (splitMode && hc.getSecondaryAddress() != null) hc.resizeSecondary(p2Cols, p2Rows);
        }
    }

    private void clearSelection() {
        selecting = false;
        hasSelection = false;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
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
        boolean sup = (mods & KeyEncoder.MOD_SUPER) != 0;

        if (key == KeyEncoder.KEY_F12) {
            onClose();
            return true;
        }
        if (key == KeyEncoder.KEY_ESCAPE && event.hasShiftDown() && (event.hasControlDown() || event.hasAltDown() || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT))) {
            onClose();
            return true;
        }

        if (event.isPaste() || (sup && key == KeyEncoder.KEY_V)) {
            pasteClipboard();
            return true;
        }
        if (sup && key == KeyEncoder.KEY_C) {
            copySelectionOrScreen();
            return true;
        }
        if (sup && key == KeyEncoder.KEY_N) {
            openNewDialog(null);
            return true;
        }
        if (sup && key == KeyEncoder.KEY_W) {
            onClose();
            return true;
        }
        // Cmd+D: toggle Split Pane
        if (sup && key == KeyEncoder.KEY_A + 3) { // D
            toggleSplit();
            return true;
        }
        // Cmd+Shift+B: jump to next BLOCKED / ERROR agent
        if (sup && event.hasShiftDown() && key == KeyEncoder.KEY_A + 1) { // B
            jumpToNextUrgent();
            return true;
        }
        // Cmd+Left / Cmd+Right: cycle previous/next live terminal
        if (sup && key == KeyEncoder.KEY_LEFT) {
            String prev = hc.cycleTerminal(filteredTerminals(false), focusedAddress(), -1);
            if (prev != null) selectTerminal(prev);
            return true;
        }
        if (sup && key == KeyEncoder.KEY_RIGHT) {
            String next = hc.cycleTerminal(filteredTerminals(false), focusedAddress(), 1);
            if (next != null) selectTerminal(next);
            return true;
        }
        if (sup && key >= KeyEncoder.KEY_1 && key <= KeyEncoder.KEY_9) {
            switchToHotbarSlot(key - KeyEncoder.KEY_1);
            return true;
        }
        if (sup && (key == InputConstants.KEY_EQUALS || key == InputConstants.KEY_ADD)) {
            adjustZoom(0.1f);
            return true;
        }
        if (sup && (key == InputConstants.KEY_MINUS || key == 86)) {
            adjustZoom(-0.1f);
            return true;
        }
        if (sup && (key == InputConstants.KEY_0 || key == InputConstants.KEY_NUMPAD0)) {
            resetZoom();
            return true;
        }

        TerminalEmulator emu = focusedEmulator();
        if (event.hasShiftDown() && key == KeyEncoder.KEY_PAGE_UP) {
            emu.scrollBy(Math.max(1, (focusPrimary ? p1Rows : p2Rows) - 2));
            return true;
        }
        if (event.hasShiftDown() && key == KeyEncoder.KEY_PAGE_DOWN) {
            emu.scrollBy(-Math.max(1, (focusPrimary ? p1Rows : p2Rows) - 2));
            return true;
        }

        byte[] encoded = KeyEncoder.encodeKey(key, mods, emu.isApplicationCursor());
        if (encoded.length > 0) {
            clearSelection();
            sendFocusedInput(encoded);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        byte[] encoded = KeyEncoder.encodeChar(event.codepoint());
        if (encoded.length > 0) {
            clearSelection();
            sendFocusedInput(encoded);
            return true;
        }
        return super.charTyped(event);
    }

    private int[] cellAt(double mx, double my, boolean primary) {
        int px = primary ? p1X : p2X;
        int py = primary ? p1Y : p2Y;
        int cols = primary ? p1Cols : p2Cols;
        int rows = primary ? p1Rows : p2Rows;
        int col = (int) ((mx - (px + 5)) / (cellW * terminalScale));
        int row = (int) ((my - (py + 4)) / (cellH * terminalScale));
        col = Math.max(0, Math.min(cols - 1, col));
        row = Math.max(0, Math.min(rows - 1, row));
        return new int[]{row, col};
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mx = event.x();
        double my = event.y();
        int btn = event.button();

        if (btn == InputConstants.MOUSE_BUTTON_LEFT) {
            // 1. Check UI buttons / sidebar / tabs / hotbar / bottom pill first
            for (int i = regions.size() - 1; i >= 0; i--) {
                ClickRegion r = regions.get(i);
                if (McStyle.hit(mx, my, r.x, r.y, r.w, r.h)) {
                    playClick();
                    r.action.run();
                    return true;
                }
            }
        }

        // 2. Pane click -> focus pane + forward SGR mouse or begin drag selection
        boolean inP1 = McStyle.hit(mx, my, p1X, p1Y, p1W, p1H);
        boolean inP2 = splitMode && McStyle.hit(mx, my, p2X, p2Y, p2W, p2H);
        if (inP1 || inP2) {
            focusPrimary = inP1;
            TerminalEmulator emu = focusedEmulator();
            String addr = focusedAddress();
            if (addr != null) hc.markSeen(addr);

            boolean shift = event.hasShiftDown();
            int[] rc = cellAt(mx, my, focusPrimary);

            if (!shift && emu.getMouseMode() > 0 && emu.isSgrMouse()) {
                int sgrBtn = switch (btn) {
                    case InputConstants.MOUSE_BUTTON_MIDDLE -> 1;
                    case InputConstants.MOUSE_BUTTON_RIGHT -> 2;
                    default -> 0;
                };
                activeMouseBtn = sgrBtn;
                sendFocusedInput(KeyEncoder.encodeSgrMouse(sgrBtn, rc[1] + 1, rc[0] + 1, false, false, event.modifiers()));
                return true;
            }
            if (btn == InputConstants.MOUSE_BUTTON_LEFT) {
                selecting = true;
                hasSelection = false;
                selOnPrimary = focusPrimary;
                selStartRow = rc[0];
                selStartCol = rc[1];
                selEndRow = rc[0];
                selEndCol = rc[1];
                return true;
            }
        }

        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        double mx = event.x();
        double my = event.y();
        if (activeMouseBtn >= 0) {
            TerminalEmulator emu = focusedEmulator();
            if (emu.getMouseMode() >= 1002 && emu.isSgrMouse()) {
                int[] rc = cellAt(mx, my, focusPrimary);
                sendFocusedInput(KeyEncoder.encodeSgrMouse(activeMouseBtn, rc[1] + 1, rc[0] + 1, false, true, event.modifiers()));
                return true;
            }
        }
        if (selecting) {
            int[] rc = cellAt(mx, my, selOnPrimary);
            selEndRow = rc[0];
            selEndCol = rc[1];
            hasSelection = (selStartRow != selEndRow || selStartCol != selEndCol);
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (activeMouseBtn >= 0) {
            TerminalEmulator emu = focusedEmulator();
            if (emu.getMouseMode() > 0 && emu.isSgrMouse()) {
                int[] rc = cellAt(event.x(), event.y(), focusPrimary);
                sendFocusedInput(KeyEncoder.encodeSgrMouse(activeMouseBtn, rc[1] + 1, rc[0] + 1, true, false, event.modifiers()));
            }
            activeMouseBtn = -1;
            return true;
        }
        if (selecting) {
            selecting = false;
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double scrollX, double scrollY) {
        boolean inP1 = McStyle.hit(mx, my, p1X, p1Y, p1W, p1H);
        boolean inP2 = splitMode && McStyle.hit(mx, my, p2X, p2Y, p2W, p2H);
        if (inP1 || inP2) {
            boolean primary = inP1;
            TerminalEmulator emu = primary ? hc.getEmulator() : hc.getSecondaryEmulator();
            if (emu.getMouseMode() > 0 && emu.isSgrMouse()) {
                int[] rc = cellAt(mx, my, primary);
                int btn = scrollY > 0 ? 64 : 65;
                byte[] seq = KeyEncoder.encodeSgrMouse(btn, rc[1] + 1, rc[0] + 1, false, false, 0);
                if (primary) hc.sendInput(seq);
                else hc.sendSecondaryInput(seq);
                return true;
            }
            int lines = (int) Math.round(scrollY * 3);
            if (lines == 0) lines = scrollY > 0 ? 1 : -1;
            emu.scrollBy(lines);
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
            sendFocusedInput(KeyEncoder.encodePaste(text, focusedEmulator().isBracketedPaste()));
        }
    }

    private void copySelectionOrScreen() {
        if (hasSelection) {
            TerminalEmulator emu = selOnPrimary ? hc.getEmulator() : hc.getSecondaryEmulator();
            String sel = emu.snapshot().extractSelection(selStartRow, selStartCol, selEndRow, selEndCol);
            if (!sel.isEmpty()) {
                minecraft.keyboardHandler.setClipboard(sel);
                AdeToast.pushSimple("Copied Selection!", sel.length() + " chars", McStyle.TEXT_DIAMOND, "C");
                return;
            }
        }
        minecraft.keyboardHandler.setClipboard(focusedEmulator().getPlainText());
        AdeToast.pushSimple("Copied!", "Terminal screen copied", McStyle.TEXT_DIAMOND, "C");
    }

    private void openNewDialog(String overrideCwd) {
        TerminalInfo cur = hc.getTerminal(focusedAddress());
        SpaceInfo sp = hc.findSpace(selectedSpaceId);
        String cwd = overrideCwd != null ? overrideCwd
                : (cur != null ? cur.effectiveCwd() : (sp != null && !sp.folder().isBlank() ? sp.folder() : System.getProperty("user.home", "/")));
        int cols = (splitMode && !focusPrimary) ? p2Cols : p1Cols;
        int rows = (splitMode && !focusPrimary) ? p2Rows : p1Rows;
        minecraft.gui.setScreen(new NewTerminalScreen(this, hc, selectedSpaceId, cwd, cols, rows));
    }

    private void jumpToNextUrgent() {
        String addr = hc.findNextUrgent(focusedAddress());
        if (addr != null) {
            selectTerminal(addr);
        } else {
            AdeToast.pushSimple("All Clear", "No blocked or error agents", McStyle.TEXT_EMERALD, "✓");
        }
    }

    private void switchToHotbarSlot(int index) {
        List<TerminalInfo> live = filteredTerminals(false).stream().filter(TerminalInfo::isLive).toList();
        if (index >= 0 && index < live.size()) {
            selectTerminal(live.get(index).address());
        }
    }

    private List<TerminalInfo> filteredTerminals(boolean includeSettled) {
        List<TerminalInfo> all = hc.getTerminals();
        List<TerminalInfo> out = new ArrayList<>();
        for (TerminalInfo t : all) {
            if (selectedSpaceId != null && !selectedSpaceId.equals(t.spaceId())) continue;
            if (!includeSettled && !showSettled && hc.isSettled(t)) continue;
            out.add(t);
        }
        return out;
    }

    private List<TerminalInfo> buildTreeList(List<TerminalInfo> list) {
        Map<String, List<TerminalInfo>> children = new HashMap<>();
        Set<String> present = new HashSet<>();
        for (TerminalInfo t : list) present.add(t.address());
        List<TerminalInfo> roots = new ArrayList<>();
        for (TerminalInfo t : list) {
            if (t.isSubAgent() && present.contains(t.parent())) {
                children.computeIfAbsent(t.parent(), k -> new ArrayList<>()).add(t);
            } else {
                roots.add(t);
            }
        }
        List<TerminalInfo> ordered = new ArrayList<>();
        for (TerminalInfo r : roots) {
            ordered.add(r);
            List<TerminalInfo> ch = children.get(r.address());
            if (ch != null) ordered.addAll(ch);
        }
        return ordered;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        regions.clear();
        hoveredTooltip = null;
        long now = System.currentTimeMillis();

        g.fill(0, 0, width, height, McStyle.BG_BACKDROP);

        List<TerminalInfo> allTerminals = hc.getTerminals();
        List<TerminalInfo> visibleTerminals = filteredTerminals(false);
        TerminalInfo active = hc.getTerminal(focusedAddress());

        drawHeaderBar(g, mouseX, mouseY, active, now);
        if (!sidebarCollapsed) {
            drawSidebar(g, mouseX, mouseY, allTerminals, visibleTerminals, now);
        }
        drawTabBar(g, mouseX, mouseY, visibleTerminals, now);

        drawPane(g, mouseX, mouseY, p1X, p1Y, p1W, p1H, p1Cols, p1Rows,
                selectedAddress, hc.getEmulator(), true, (!splitMode || focusPrimary), now);
        if (splitMode) {
            drawPane(g, mouseX, mouseY, p2X, p2Y, p2W, p2H, p2Cols, p2Rows,
                    secondaryAddress, hc.getSecondaryEmulator(), false, !focusPrimary, now);
        }

        drawHotbar(g, mouseX, mouseY, visibleTerminals, now);
        AdeToast.render(g, font, width, 40);

        if (hoveredTooltip != null && !hoveredTooltip.isEmpty()) {
            String[] lines = hoveredTooltip.split("\n");
            int tw = 0;
            for (String l : lines) tw = Math.max(tw, font.width(l));
            tw = Math.min(width - 20, tw + 10);
            int th = lines.length * 10 + 6;
            int tx = Math.min(width - tw - 4, mouseX + 8);
            int ty = Math.max(4, mouseY - th - 4);
            McStyle.drawRaisedPanel(g, tx, ty, tw, th, 0xF0181520);
            for (int i = 0; i < lines.length; i++) {
                g.text(font, McStyle.clip(font, lines[i], tw - 8), tx + 5, ty + 4 + i * 10, i == 0 ? McStyle.TEXT_WHITE : McStyle.TEXT_MUTED, false);
            }
        }
    }

    private void drawHeaderBar(GuiGraphicsExtractor g, int mx, int my, TerminalInfo active, long now) {
        int x = PAD;
        int y = PAD;
        int w = width - PAD * 2;
        McStyle.drawRaisedPanel(g, x, y, w, HEADER_H, McStyle.PANEL_BG);

        addBtn(g, mx, my, x + 4, y + 4, 18, 18, sidebarCollapsed ? ">" : "<",
                McStyle.BTN_BG, McStyle.BTN_HOVER, () -> {
                    sidebarCollapsed = !sidebarCollapsed;
                    measureTerminalGrid();
                    if (hc.getAttachedAddress() != null) hc.resize(p1Cols, p1Rows);
                    if (splitMode && hc.getSecondaryAddress() != null) hc.resizeSecondary(p2Cols, p2Rows);
                }, "Toggle Sidebar");

        int tx = x + 26;
        if (active != null) {
            int col = McStyle.stateColor(active.agentState());
            g.text(font, McStyle.stateGlyph(active.agentState(), now), tx, y + 9, col, true);
            tx += 10;
            String title = McStyle.clip(font, active.displayName(), Math.max(50, w - 470));
            g.text(font, title, tx, y + 9, McStyle.TEXT_GOLD, true);
            tx += font.width(title) + 8;

            String elapsed = active.elapsedLabel(now);
            int cols = (splitMode && !focusPrimary) ? p2Cols : p1Cols;
            int rows = (splitMode && !focusPrimary) ? p2Rows : p1Rows;
            String meta = (elapsed.isEmpty() ? "" : elapsed + " · ") + cols + "x" + rows;
            if (tx + font.width(meta) < x + w - 330) {
                g.text(font, meta, tx, y + 9, elapsed.isEmpty() ? McStyle.TEXT_MUTED : McStyle.TEXT_DIAMOND, false);
            }
        } else {
            g.text(font, "Minecraft ADE", tx, y + 9, McStyle.TEXT_GOLD, true);
        }

        int bx = x + w - 4;
        bx -= 18;
        addBtn(g, mx, my, bx, y + 4, 18, 18, "X", McStyle.BTN_DANGER, McStyle.BTN_DANGER_HOVER, this::onClose, "Close (F12 / RShift+Esc)");
        bx -= 26;
        addBtn(g, mx, my, bx, y + 4, 24, 18, "Kill", McStyle.BTN_DANGER, McStyle.BTN_DANGER_HOVER, () -> {
            String a = focusedAddress();
            if (a != null) hc.kill(a);
        }, "Kill focused terminal");
        bx -= 24;
        addBtn(g, mx, my, bx, y + 4, 22, 18, "^C", McStyle.BTN_BG, McStyle.BTN_HOVER, () -> {
            String a = focusedAddress();
            if (a != null) hc.interrupt(a);
            else sendFocusedInput(new byte[]{0x03});
        }, "Interrupt (Ctrl+C)");
        bx -= 34;
        addBtn(g, mx, my, bx, y + 4, 32, 18, "Paste", McStyle.BTN_BG, McStyle.BTN_HOVER, this::pasteClipboard, "Paste (Cmd+V)");
        bx -= 30;
        addBtn(g, mx, my, bx, y + 4, 28, 18, "Copy", McStyle.BTN_BG, McStyle.BTN_HOVER, this::copySelectionOrScreen, "Copy selection or screen (Cmd+C)");
        bx -= 34;
        addBtn(g, mx, my, bx, y + 4, 32, 18, splitMode ? "1Pane" : "Split",
                splitMode ? McStyle.BTN_ACCENT : McStyle.BTN_BG, McStyle.BTN_ACCENT_HOVER, this::toggleSplit, "Toggle 2-pane split (Cmd+D)");
        bx -= 34;
        addBtn(g, mx, my, bx, y + 4, 32, 18, "+New", McStyle.BTN_ACCENT, McStyle.BTN_ACCENT_HOVER, () -> openNewDialog(null), "New Terminal / Agent (Cmd+N)");
        bx -= 18;
        addBtn(g, mx, my, bx, y + 4, 16, 18, "R", McStyle.BTN_BG, McStyle.BTN_HOVER, hc::refreshNow, "Refresh hc");
        bx -= 18;
        addBtn(g, mx, my, bx, y + 4, 16, 18, "+", McStyle.BTN_BG, McStyle.BTN_HOVER, () -> adjustZoom(0.1f), "Zoom In (Cmd +)");
        String zoomTxt = Math.round(terminalScale * 100f) + "%";
        int zw = font.width(zoomTxt) + 6;
        bx -= zw + 2;
        addBtn(g, mx, my, bx, y + 4, zw, 18, zoomTxt, McStyle.PANEL_BG_DARK, McStyle.BTN_HOVER, this::resetZoom, "Reset Zoom (Cmd 0)");
        bx -= 18;
        addBtn(g, mx, my, bx, y + 4, 16, 18, "-", McStyle.BTN_BG, McStyle.BTN_HOVER, () -> adjustZoom(-0.1f), "Zoom Out (Cmd -)");
    }

    private void drawTabBar(GuiGraphicsExtractor g, int mx, int my, List<TerminalInfo> visible, long now) {
        McStyle.drawRaisedPanel(g, tabBarX, tabBarY, tabBarW, TAB_BAR_H, McStyle.PANEL_BG_DARK);
        List<TerminalInfo> live = visible.stream().filter(TerminalInfo::isLive).toList();
        int tx = tabBarX + 3;
        int maxX = tabBarX + tabBarW - 24;
        int count = Math.min(live.size(), 8);
        int tabW = count == 0 ? 0 : Math.min(132, Math.max(46, (maxX - tx) / count - 2));

        for (int i = 0; i < count; i++) {
            TerminalInfo t = live.get(i);
            boolean sel = t.address().equals(focusedAddress());
            boolean hov = McStyle.hit(mx, my, tx, tabBarY + 2, tabW, TAB_BAR_H - 4);
            int col = McStyle.stateColor(t.agentState());
            McStyle.drawSlot(g, tx, tabBarY + 2, tabW, TAB_BAR_H - 4, sel, hov, sel ? McStyle.TEXT_DIAMOND : col);
            g.fill(tx + 2, tabBarY + TAB_BAR_H - 4, tx + tabW - 2, tabBarY + TAB_BAR_H - 2, sel ? col : 0x00000000);
            String txt = McStyle.stateGlyph(t.agentState(), now) + " " + McStyle.clip(font, t.shortLabel(), tabW - 18);
            g.text(font, txt, tx + 4, tabBarY + 6, sel ? McStyle.TEXT_WHITE : McStyle.TEXT_MUTED, sel);
            final String addr = t.address();
            regions.add(new ClickRegion(tx, tabBarY + 2, tabW, TAB_BAR_H - 4, () -> selectTerminal(addr), t.displayName()));
            if (hov) hoveredTooltip = t.displayName() + " [" + t.agentState().label() + "]";
            tx += tabW + 2;
        }

        // Quick + button at end of tab bar
        addBtn(g, mx, my, tabBarX + tabBarW - 19, tabBarY + 2, 16, TAB_BAR_H - 4, "+", McStyle.BTN_ACCENT, McStyle.BTN_ACCENT_HOVER, () -> openNewDialog(null), "New Tab / Terminal");
    }

    private void drawSidebar(GuiGraphicsExtractor g, int mx, int my, List<TerminalInfo> all, List<TerminalInfo> visible, long now) {
        McStyle.drawRaisedPanel(g, sideX, sideY, sideW, sideH, McStyle.PANEL_BG_DARK);

        int y = sideY + 5;
        g.text(font, "SPACES", sideX + 7, y, McStyle.TEXT_MUTED, false);
        addBtn(g, mx, my, sideX + sideW - 44, y - 1, 38, 10, showRecent ? "Live" : "Recent",
                McStyle.PANEL_BG, McStyle.BTN_HOVER, () -> showRecent = !showRecent, "Toggle Recent Workspaces");
        y += 12;

        if (showRecent) {
            List<RecentWorkspace> recents = hc.getRecentWorkspaces();
            for (int i = 0; i < Math.min(recents.size(), 8); i++) {
                RecentWorkspace rw = recents.get(i);
                String lbl = McStyle.clip(font, rw.displayName(), sideW - 22);
                addSlotRow(g, mx, my, sideX + 5, y, sideW - 10, 15, false, McStyle.TEXT_GOLD, "+ " + lbl, () -> {
                    showRecent = false;
                    openNewDialog(rw.folder());
                }, "Open new terminal in " + rw.folder());
                y += 17;
            }
            return;
        }

        long liveAll = all.stream().filter(TerminalInfo::isLive).count();
        addSlotRow(g, mx, my, sideX + 5, y, sideW - 10, 14, selectedSpaceId == null, McStyle.TEXT_GOLD,
                "ALL (" + liveAll + ")", () -> {
                    selectedSpaceId = null;
                    sidebarScroll = 0;
                }, "Show all spaces");
        y += 15;

        List<SpaceInfo> spaces = hc.getSpaces();
        int maxSpaces = Math.min(spaces.size(), 6);
        for (int i = 0; i < maxSpaces; i++) {
            SpaceInfo sp = spaces.get(i);
            boolean sel = sp.id().equals(selectedSpaceId);
            long cnt = all.stream().filter(t -> t.isLive() && sp.id().equals(t.spaceId())).count();
            String label = McStyle.clip(font, sp.displayName(), sideW - 36) + " (" + cnt + ")";
            addSlotRow(g, mx, my, sideX + 5, y, sideW - 10, 14, sel, McStyle.TEXT_DIAMOND,
                    label, () -> {
                        selectedSpaceId = sp.id();
                        sidebarScroll = 0;
                    }, sp.folder());
            y += 15;
        }

        y += 3;
        g.fill(sideX + 5, y, sideX + sideW - 5, y + 1, McStyle.PANEL_HI);
        y += 5;

        g.text(font, "AGENTS", sideX + 7, y, McStyle.TEXT_MUTED, false);
        y += 11;

        long settledCount = hc.getTerminals().stream()
                .filter(t -> (selectedSpaceId == null || selectedSpaceId.equals(t.spaceId())) && hc.isSettled(t))
                .count();
        int reserveBottom = settledCount > 0 ? 18 : 5;
        int listBottom = sideY + sideH - reserveBottom;

        List<TerminalInfo> tree = buildTreeList(visible);
        int rowH = 29;
        int maxRows = Math.max(1, (listBottom - y) / (rowH + 2));
        sidebarScroll = Math.max(0, Math.min(sidebarScroll, Math.max(0, tree.size() - maxRows)));

        for (int i = sidebarScroll; i < tree.size() && (y + rowH <= listBottom); i++) {
            TerminalInfo t = tree.get(i);
            boolean sub = t.isSubAgent();
            boolean sel = t.address().equals(selectedAddress) || (splitMode && t.address().equals(secondaryAddress));
            boolean hov = McStyle.hit(mx, my, sideX + 5, y, sideW - 10, rowH);
            int col = McStyle.stateColor(t.agentState());
            int indent = sub ? 10 : 0;

            McStyle.drawSlot(g, sideX + 5 + indent, y, sideW - 10 - indent, rowH, sel, hov, col);
            g.fill(sideX + 7 + indent, y + 2, sideX + 10 + indent, y + rowH - 2, col);

            String glyph = McStyle.stateGlyph(t.agentState(), now);
            String elapsed = t.elapsedLabel(now);
            String rightBadge = elapsed.isEmpty() ? "" : " " + elapsed;
            String title = McStyle.clip(font, (sub ? "└ " : "") + t.shortLabel(), sideW - 32 - indent - font.width(rightBadge));
            g.text(font, glyph + " " + title, sideX + 13 + indent, y + 4, t.isLive() ? McStyle.TEXT_WHITE : McStyle.TEXT_MUTED, sel);
            if (!rightBadge.isEmpty()) {
                g.text(font, rightBadge, sideX + sideW - 9 - font.width(rightBadge), y + 4, McStyle.TEXT_DIAMOND, false);
            }

            // Show live status.msg directly on row when present; otherwise show folder · id
            String folder = t.shortFolder();
            String subLine = (t.agentMsg() != null && !t.agentMsg().isBlank())
                    ? t.agentMsg()
                    : ((folder.isEmpty() ? t.agentApp() : folder) + " · " + t.address());
            g.text(font, McStyle.clip(font, subLine, sideW - 22 - indent), sideX + 13 + indent, y + 16,
                    (t.agentMsg() != null && !t.agentMsg().isBlank()) ? McStyle.TEXT_GOLD : col, false);

            final String addr = t.address();
            String tip = t.displayName() + " [" + t.agentState().label() + "]"
                    + (folder.isEmpty() ? "" : "\n" + folder + " · " + t.address())
                    + (t.agentMsg().isEmpty() ? "" : "\n" + t.agentMsg());
            regions.add(new ClickRegion(sideX + 5 + indent, y, sideW - 10 - indent, rowH, () -> selectTerminal(addr), tip));
            if (hov) hoveredTooltip = tip;
            y += rowH + 2;
        }

        if (settledCount > 0) {
            String lbl = showSettled ? "Hide settled" : "Show settled (" + settledCount + ")";
            addBtn(g, mx, my, sideX + 5, sideY + sideH - 16, sideW - 10, 12, lbl,
                    McStyle.PANEL_BG, McStyle.BTN_HOVER, () -> showSettled = !showSettled, "Toggle settled tabs");
        }
    }

    private void drawPane(
            GuiGraphicsExtractor g, int mx, int my,
            int tx, int ty, int tw, int th, int cols, int rows,
            String addr, TerminalEmulator emu, boolean isPrimary, boolean focused, long now
    ) {
        McStyle.drawRecessedWell(g, tx, ty, tw, th, TerminalCell.DEFAULT_BG);
        if (focused && splitMode) {
            // Subtle diamond highlight ring around the focused split pane
            g.fill(tx, ty, tx + tw, ty + 1, McStyle.TEXT_DIAMOND);
            g.fill(tx, ty + th - 1, tx + tw, ty + th, McStyle.TEXT_DIAMOND);
            g.fill(tx, ty, tx + 1, ty + th, McStyle.TEXT_DIAMOND);
            g.fill(tx + tw - 1, ty, tx + tw, ty + th, McStyle.TEXT_DIAMOND);
        }

        if (!hc.isConnected()) {
            g.centeredText(font, "herdr-core (hc) offline", tx + tw / 2, ty + th / 2 - 16, McStyle.TEXT_REDSTONE);
            g.centeredText(font, "Install/start Herdr from https://herdr.dev", tx + tw / 2, ty + th / 2 - 2, McStyle.TEXT_GOLD);
            String err = hc.getLastError().isEmpty() ? "Reconnecting automatically..." : McStyle.clip(font, hc.getLastError(), tw - 24);
            g.centeredText(font, err, tx + tw / 2, ty + th / 2 + 12, McStyle.TEXT_MUTED);
            return;
        }

        if (addr == null) {
            g.centeredText(font, isPrimary ? "Select an agent on the left or click [+New]" : "Click an agent to open in split pane",
                    tx + tw / 2, ty + th / 2 - 4, McStyle.TEXT_MUTED);
            return;
        }

        TerminalSnapshot snap = emu.snapshot();
        int ox = tx + 5;
        int oy = ty + 4;
        boolean blinkOn = (now / 530L) % 2 == 0;

        int sr1 = -1, sc1 = -1, sr2 = -1, sc2 = -1;
        if (hasSelection && selOnPrimary == isPrimary) {
            sr1 = selStartRow; sc1 = selStartCol;
            sr2 = selEndRow; sc2 = selEndCol;
            if (sr1 > sr2 || (sr1 == sr2 && sc1 > sc2)) {
                int tr = sr1, tc = sc1; sr1 = sr2; sc1 = tc; sr2 = tr; sc2 = tc;
            }
        }

        g.enableScissor(tx + 2, ty + 2, tx + tw - 2, ty + th - 2);
        g.pose().pushMatrix();
        g.pose().translate(ox, oy);
        g.pose().scale(terminalScale, terminalScale);

        int maxDrawRows = Math.min(snap.rows, rows);
        int maxDrawCols = Math.min(snap.cols, cols);

        for (int r = 0; r < maxDrawRows; r++) {
            TerminalSnapshot.Row row = snap.lines[r];
            int py = r * cellH;

            int c = 0;
            while (c < maxDrawCols) {
                int bg = resolveBg(row.bg[c], row.fg[c], row.flags[c]);
                int end = c + 1;
                while (end < maxDrawCols && resolveBg(row.bg[end], row.fg[end], row.flags[end]) == bg) end++;
                if (bg != TerminalCell.DEFAULT_BG) {
                    g.fill(c * cellW, py, end * cellW, py + cellH, bg);
                }
                c = end;
            }

            // Selection highlight overlay
            if (sr1 >= 0 && r >= sr1 && r <= sr2) {
                int hlStart = (r == sr1) ? Math.max(0, sc1) : 0;
                int hlEnd = (r == sr2) ? Math.min(maxDrawCols, sc2 + 1) : maxDrawCols;
                if (hlEnd > hlStart) {
                    g.fill(hlStart * cellW, py, hlEnd * cellW, py + cellH, 0x665FE0EE);
                }
            }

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
                while (c < maxDrawCols && resolveFg(row.fg[c], row.bg[c], row.flags[c]) == fg && row.flags[c] == fl) {
                    int ch = row.codePoints[c];
                    run.appendCodePoint(ch == 0 ? ' ' : ch);
                    c++;
                }
                Component comp = McStyle.monoChar(run.toString(), fg,
                        (fl & TerminalCell.BOLD) != 0,
                        (fl & TerminalCell.ITALIC) != 0,
                        (fl & TerminalCell.UNDERLINE) != 0,
                        (fl & TerminalCell.STRIKE) != 0);
                g.text(font, comp, startC * cellW, py + 1, fg, false);
            }
        }

        if (focused && snap.cursorVisible && blinkOn && snap.cursorRow >= 0 && snap.cursorRow < maxDrawRows && snap.cursorCol >= 0 && snap.cursorCol < maxDrawCols) {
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
        g.disableScissor();

        // Clickable "↓ Bottom" button when scrolled up in history
        if (snap.scrollOffset > 0) {
            String badge = "↓ Bottom (+" + snap.scrollOffset + ")";
            int bw = font.width(badge) + 10;
            int bx = tx + tw - bw - 6;
            int by = ty + th - 20;
            addBtn(g, mx, my, bx, by, bw, 14, badge, McStyle.BTN_ACCENT, McStyle.BTN_ACCENT_HOVER, emu::resetScroll, "Jump to latest output");
        }
    }

    private void drawHotbar(GuiGraphicsExtractor g, int mx, int my, List<TerminalInfo> visible, long now) {
        int x = PAD;
        int y = height - HOTBAR_H - PAD;
        int w = width - PAD * 2;
        McStyle.drawRaisedPanel(g, x, y, w, HOTBAR_H, McStyle.PANEL_BG);

        List<TerminalInfo> live = visible.stream().filter(TerminalInfo::isLive).toList();
        int rightReserve = 178;
        int slotsAreaW = Math.max(100, w - rightReserve);
        int slotCount = 9;
        int slotW = Math.min(112, Math.max(30, (slotsAreaW - 8) / slotCount - 2));
        int slotH = 24;
        int sy = y + 5;

        for (int i = 0; i < slotCount; i++) {
            int sx = x + 6 + i * (slotW + 2);
            TerminalInfo t = i < live.size() ? live.get(i) : null;
            boolean sel = t != null && t.address().equals(focusedAddress());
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

        int blocked = hc.countByState(AgentState.BLOCKED);
        int errors = hc.countByState(AgentState.ERROR);
        int working = hc.countByState(AgentState.WORKING);
        int done = hc.countByState(AgentState.DONE);

        String hcStr = hc.isConnected() ? "HC " + hc.getServerVersion() : "HC OFF";
        g.text(font, hcStr, x + w - 8 - font.width(hcStr), y + 7, hc.isConnected() ? McStyle.TEXT_EMERALD : McStyle.TEXT_REDSTONE, false);

        String counts = "!" + (blocked + errors) + " *" + working + " ✓" + done;
        int cw = font.width(counts) + 6;
        int cx = x + w - 8 - cw;
        boolean urgent = (blocked + errors) > 0;
        addBtn(g, mx, my, cx, y + 17, cw, 12, counts,
                urgent ? McStyle.BTN_DANGER : McStyle.PANEL_BG_DARK,
                urgent ? McStyle.BTN_DANGER_HOVER : McStyle.BTN_HOVER,
                this::jumpToNextUrgent, "Jump to next blocked/error agent (Cmd+Shift+B)");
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
