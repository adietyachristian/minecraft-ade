package dev.mcade.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.function.Consumer;

/**
 * Pure Java VT100/VT220/xterm-256color/truecolor terminal emulator.
 * Thread-safe: synchronized on {@code this} for feed/resize/scroll/snapshot.
 */
public final class TerminalEmulator {
    private static final int MAX_SCROLLBACK = 1000;

    private static final int[] ANSI_16 = {
            0xFF282433, // 0 black
            0xFFE06C75, // 1 red
            0xFF7BE082, // 2 green
            0xFFF2CC60, // 3 yellow
            0xFF6CB6FF, // 4 blue
            0xFFD2A8FF, // 5 magenta
            0xFF5FE0EE, // 6 cyan
            0xFFD8D5E4, // 7 white
            0xFF635D78, // 8 bright black
            0xFFFF8890, // 9 bright red
            0xFF98F59C, // 10 bright green
            0xFFFFE07A, // 11 bright yellow
            0xFF8CCBFF, // 12 bright blue
            0xFFE5C4FF, // 13 bright magenta
            0xFF84F2FF, // 14 bright cyan
            0xFFFFFFFF  // 15 bright white
    };

    private static final int[] XTERM_256 = buildXterm256();

    private static int[] buildXterm256() {
        int[] p = new int[256];
        System.arraycopy(ANSI_16, 0, p, 0, 16);
        int[] levels = {0, 95, 135, 175, 215, 255};
        int idx = 16;
        for (int r = 0; r < 6; r++) {
            for (int g = 0; g < 6; g++) {
                for (int b = 0; b < 6; b++) {
                    p[idx++] = 0xFF000000 | (levels[r] << 16) | (levels[g] << 8) | levels[b];
                }
            }
        }
        for (int i = 0; i < 24; i++) {
            int v = 8 + i * 10;
            p[idx++] = 0xFF000000 | (v << 16) | (v << 8) | v;
        }
        return p;
    }

    private static final class Line {
        int[] cp;
        int[] fg;
        int[] bg;
        byte[] flags;

        Line(int cols) {
            cp = new int[cols];
            fg = new int[cols];
            bg = new int[cols];
            flags = new byte[cols];
            clear(0, cols, TerminalCell.DEFAULT_FG, TerminalCell.DEFAULT_BG);
        }

        void clear(int from, int to, int defFg, int defBg) {
            int s = Math.max(0, from);
            int e = Math.min(cp.length, to);
            if (s >= e) return;
            Arrays.fill(cp, s, e, ' ');
            Arrays.fill(fg, s, e, defFg);
            Arrays.fill(bg, s, e, defBg);
            Arrays.fill(flags, s, e, (byte) 0);
        }

        void resize(int newCols, int defFg, int defBg) {
            if (newCols == cp.length) return;
            int old = cp.length;
            cp = Arrays.copyOf(cp, newCols);
            fg = Arrays.copyOf(fg, newCols);
            bg = Arrays.copyOf(bg, newCols);
            flags = Arrays.copyOf(flags, newCols);
            if (newCols > old) clear(old, newCols, defFg, defBg);
        }

        TerminalSnapshot.Row copy(int cols) {
            int[] c = new int[cols];
            int[] f = new int[cols];
            int[] b = new int[cols];
            byte[] fl = new byte[cols];
            int len = Math.min(cols, cp.length);
            System.arraycopy(cp, 0, c, 0, len);
            System.arraycopy(fg, 0, f, 0, len);
            System.arraycopy(bg, 0, b, 0, len);
            System.arraycopy(flags, 0, fl, 0, len);
            if (len < cols) {
                Arrays.fill(c, len, cols, ' ');
                Arrays.fill(f, len, cols, TerminalCell.DEFAULT_FG);
                Arrays.fill(b, len, cols, TerminalCell.DEFAULT_BG);
            }
            return new TerminalSnapshot.Row(c, f, b, fl);
        }
    }

    private enum State {
        GROUND, ESCAPE, ESC_INTERMEDIATE, CSI_ENTRY, CSI_PARAM, OSC_STRING, OSC_ESC, DCS_STRING, DCS_ESC
    }

    private int cols;
    private int rows;

    private Line[] primaryScreen;
    private Line[] altScreen;
    private Line[] activeScreen;
    private boolean usingAltScreen = false;

    private final Deque<Line> scrollback = new ArrayDeque<>();
    private int scrollOffset = 0;

    private int cursorRow = 0;
    private int cursorCol = 0;
    private boolean pendingWrap = false;
    private boolean cursorVisible = true;
    private boolean autoWrap = true;
    private boolean applicationCursor = false;
    private boolean bracketedPaste = false;
    private boolean originMode = false;
    private int mouseMode = 0; // 0, 1000, 1002, 1003
    private boolean sgrMouse = false;

    private int savedRow = 0, savedCol = 0;
    private int savedFg = TerminalCell.DEFAULT_FG, savedBg = TerminalCell.DEFAULT_BG;
    private byte savedFlags = 0;
    private int savedAltRow = 0, savedAltCol = 0;
    private int savedAltFg = TerminalCell.DEFAULT_FG, savedAltBg = TerminalCell.DEFAULT_BG;
    private byte savedAltFlags = 0;

    private int scrollTop = 0;
    private int scrollBottom;

    private int curFg = TerminalCell.DEFAULT_FG;
    private int curBg = TerminalCell.DEFAULT_BG;
    private byte curFlags = 0;

    private String title = "";

    private State state = State.GROUND;
    private final StringBuilder csiParams = new StringBuilder();
    private final StringBuilder escIntermediate = new StringBuilder();
    private final StringBuilder oscBuffer = new StringBuilder();
    private boolean csiPrivate = false;

    // Incremental UTF-8 decoder state
    private int utf8CodePoint = 0;
    private int utf8Remaining = 0;

    private final Consumer<byte[]> autoReply;
    private volatile boolean dirty = true;

    public TerminalEmulator(int cols, int rows) {
        this(cols, rows, null);
    }

    public TerminalEmulator(int cols, int rows, Consumer<byte[]> autoReply) {
        this.cols = Math.max(10, cols);
        this.rows = Math.max(4, rows);
        this.autoReply = autoReply;
        this.primaryScreen = allocScreen(this.rows, this.cols);
        this.altScreen = allocScreen(this.rows, this.cols);
        this.activeScreen = this.primaryScreen;
        this.scrollBottom = this.rows - 1;
    }

    private Line[] allocScreen(int r, int c) {
        Line[] s = new Line[r];
        for (int i = 0; i < r; i++) s[i] = new Line(c);
        return s;
    }

    public synchronized int getCols() {
        return cols;
    }

    public synchronized int getRows() {
        return rows;
    }

    public synchronized boolean isApplicationCursor() {
        return applicationCursor;
    }

    public synchronized boolean isBracketedPaste() {
        return bracketedPaste;
    }

    public synchronized int getMouseMode() {
        return mouseMode;
    }

    public synchronized boolean isSgrMouse() {
        return sgrMouse;
    }

    public boolean consumeDirty() {
        boolean d = dirty;
        dirty = false;
        return d;
    }

    public synchronized void reset() {
        primaryScreen = allocScreen(rows, cols);
        altScreen = allocScreen(rows, cols);
        activeScreen = primaryScreen;
        usingAltScreen = false;
        scrollback.clear();
        scrollOffset = 0;
        softReset();
        dirty = true;
    }

    private void softReset() {
        cursorRow = 0;
        cursorCol = 0;
        pendingWrap = false;
        cursorVisible = true;
        autoWrap = true;
        applicationCursor = false;
        bracketedPaste = false;
        originMode = false;
        mouseMode = 0;
        sgrMouse = false;
        scrollTop = 0;
        scrollBottom = rows - 1;
        curFg = TerminalCell.DEFAULT_FG;
        curBg = TerminalCell.DEFAULT_BG;
        curFlags = 0;
        state = State.GROUND;
        csiParams.setLength(0);
        escIntermediate.setLength(0);
        oscBuffer.setLength(0);
        utf8Remaining = 0;
    }

    public synchronized void resize(int newCols, int newRows) {
        newCols = Math.max(10, newCols);
        newRows = Math.max(4, newRows);
        if (newCols == cols && newRows == rows) return;

        primaryScreen = resizeScreen(primaryScreen, cols, rows, newCols, newRows, !usingAltScreen);
        altScreen = resizeScreen(altScreen, cols, rows, newCols, newRows, false);
        activeScreen = usingAltScreen ? altScreen : primaryScreen;

        cols = newCols;
        rows = newRows;
        scrollTop = 0;
        scrollBottom = rows - 1;
        cursorRow = clamp(cursorRow, 0, rows - 1);
        cursorCol = clamp(cursorCol, 0, cols - 1);
        pendingWrap = false;
        scrollOffset = clamp(scrollOffset, 0, scrollback.size());
        dirty = true;
    }

    private Line[] resizeScreen(Line[] oldScreen, int oldCols, int oldRows, int newCols, int newRows, boolean useScrollback) {
        Line[] next = new Line[newRows];
        if (newRows >= oldRows) {
            int start = 0;
            if (useScrollback && !scrollback.isEmpty()) {
                int pull = Math.min(newRows - oldRows, scrollback.size());
                Line[] pulled = new Line[pull];
                for (int i = pull - 1; i >= 0; i--) {
                    Line l = scrollback.pollLast();
                    l.resize(newCols, TerminalCell.DEFAULT_FG, TerminalCell.DEFAULT_BG);
                    pulled[i] = l;
                }
                for (int i = 0; i < pull; i++) next[start++] = pulled[i];
                cursorRow += pull;
            }
            for (int i = 0; i < oldRows; i++) {
                Line l = oldScreen[i];
                l.resize(newCols, TerminalCell.DEFAULT_FG, TerminalCell.DEFAULT_BG);
                next[start++] = l;
            }
            while (start < newRows) next[start++] = new Line(newCols);
        } else {
            int drop = oldRows - newRows;
            if (useScrollback) {
                int keepAtBottom = Math.min(drop, Math.max(0, oldRows - 1 - cursorRow));
                int pushTop = drop - keepAtBottom;
                for (int i = 0; i < pushTop; i++) pushScrollback(oldScreen[i]);
                for (int i = 0; i < newRows; i++) {
                    Line l = oldScreen[pushTop + i];
                    l.resize(newCols, TerminalCell.DEFAULT_FG, TerminalCell.DEFAULT_BG);
                    next[i] = l;
                }
                cursorRow = Math.max(0, cursorRow - pushTop);
            } else {
                for (int i = 0; i < newRows; i++) {
                    Line l = oldScreen[i];
                    l.resize(newCols, TerminalCell.DEFAULT_FG, TerminalCell.DEFAULT_BG);
                    next[i] = l;
                }
            }
        }
        return next;
    }

    public synchronized void scrollBy(int deltaLines) {
        if (usingAltScreen) {
            scrollOffset = 0;
            return;
        }
        int next = clamp(scrollOffset + deltaLines, 0, scrollback.size());
        if (next != scrollOffset) {
            scrollOffset = next;
            dirty = true;
        }
    }

    public synchronized void resetScroll() {
        if (scrollOffset != 0) {
            scrollOffset = 0;
            dirty = true;
        }
    }

    public synchronized void feed(byte[] data, int offset, int length) {
        for (int i = 0; i < length; i++) {
            int b = data[offset + i] & 0xFF;
            if (b < 0x80) {
                if (utf8Remaining > 0) {
                    utf8Remaining = 0;
                }
                processCodePoint(b);
            } else if ((b & 0xC0) == 0x80) {
                if (utf8Remaining > 0) {
                    utf8CodePoint = (utf8CodePoint << 6) | (b & 0x3F);
                    utf8Remaining--;
                    if (utf8Remaining == 0) {
                        processCodePoint(utf8CodePoint);
                    }
                }
            } else if ((b & 0xE0) == 0xC0) {
                utf8CodePoint = b & 0x1F;
                utf8Remaining = 1;
            } else if ((b & 0xF0) == 0xE0) {
                utf8CodePoint = b & 0x0F;
                utf8Remaining = 2;
            } else if ((b & 0xF8) == 0xF0) {
                utf8CodePoint = b & 0x07;
                utf8Remaining = 3;
            }
        }
        dirty = true;
    }

    public synchronized void feedText(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        feed(bytes, 0, bytes.length);
    }

    private void processCodePoint(int cp) {
        switch (state) {
            case OSC_STRING -> {
                if (cp == 0x07) {
                    dispatchOsc();
                    state = State.GROUND;
                } else if (cp == 0x1B) {
                    state = State.OSC_ESC;
                } else if (oscBuffer.length() < 4096) {
                    oscBuffer.appendCodePoint(cp);
                }
                return;
            }
            case OSC_ESC -> {
                if (cp == '\\') {
                    dispatchOsc();
                    state = State.GROUND;
                } else {
                    state = State.ESCAPE;
                    handleEscape(cp);
                }
                return;
            }
            case DCS_STRING -> {
                if (cp == 0x1B) {
                    state = State.DCS_ESC;
                } else if (cp == 0x07 || cp == 0x18 || cp == 0x1A) {
                    state = State.GROUND;
                }
                return;
            }
            case DCS_ESC -> {
                if (cp == '\\') {
                    state = State.GROUND;
                } else if (cp == 0x1B) {
                    state = State.DCS_ESC;
                } else {
                    state = State.DCS_STRING;
                }
                return;
            }
            default -> {}
        }

        // C0 controls handled anywhere outside OSC/DCS
        if (cp < 0x20) {
            switch (cp) {
                case 0x1B -> {
                    state = State.ESCAPE;
                    escIntermediate.setLength(0);
                    csiParams.setLength(0);
                    csiPrivate = false;
                }
                case 0x18, 0x1A -> state = State.GROUND; // CAN / SUB cancels sequence
                case '\r' -> {
                    cursorCol = 0;
                    pendingWrap = false;
                }
                case '\n', 0x0B, 0x0C -> lineFeed();
                case '\b' -> {
                    pendingWrap = false;
                    if (cursorCol > 0) cursorCol--;
                }
                case '\t' -> {
                    pendingWrap = false;
                    int nextTab = ((cursorCol / 8) + 1) * 8;
                    cursorCol = Math.min(cols - 1, nextTab);
                }
                default -> {}
            }
            return;
        }

        if (cp == 0x7F) return;

        switch (state) {
            case GROUND -> putChar(cp);
            case ESCAPE -> handleEscape(cp);
            case ESC_INTERMEDIATE -> {
                if (cp >= 0x20 && cp <= 0x2F) {
                    escIntermediate.append((char) cp);
                } else {
                    state = State.GROUND;
                }
            }
            case CSI_ENTRY -> {
                if (cp == '?' || cp == '>' || cp == '!' || cp == '<' || cp == '=') {
                    csiPrivate = (cp == '?');
                    escIntermediate.append((char) cp);
                    state = State.CSI_PARAM;
                } else if ((cp >= '0' && cp <= '9') || cp == ';' || cp == ':') {
                    csiParams.append((char) cp);
                    state = State.CSI_PARAM;
                } else if (cp >= 0x20 && cp <= 0x2F) {
                    escIntermediate.append((char) cp);
                    state = State.CSI_PARAM;
                } else if (cp >= 0x40 && cp <= 0x7E) {
                    dispatchCsi((char) cp);
                    state = State.GROUND;
                } else {
                    state = State.GROUND;
                }
            }
            case CSI_PARAM -> {
                if ((cp >= '0' && cp <= '9') || cp == ';' || cp == ':') {
                    if (csiParams.length() < 256) csiParams.append((char) cp);
                } else if (cp >= 0x20 && cp <= 0x2F) {
                    escIntermediate.append((char) cp);
                } else if (cp >= 0x40 && cp <= 0x7E) {
                    dispatchCsi((char) cp);
                    state = State.GROUND;
                } else {
                    state = State.GROUND;
                }
            }
            default -> state = State.GROUND;
        }
    }

    private void handleEscape(int cp) {
        switch (cp) {
            case '[' -> {
                csiParams.setLength(0);
                escIntermediate.setLength(0);
                csiPrivate = false;
                state = State.CSI_ENTRY;
            }
            case ']' -> {
                oscBuffer.setLength(0);
                state = State.OSC_STRING;
            }
            case 'P', '_', '^', 'X' -> state = State.DCS_STRING; // DCS, APC (Kitty graphics), PM, SOS
            case '\\' -> state = State.GROUND; // stray ST
            case '7' -> {
                saveCursor();
                state = State.GROUND;
            }
            case '8' -> {
                restoreCursor();
                state = State.GROUND;
            }
            case 'D' -> {
                lineFeed();
                state = State.GROUND;
            }
            case 'E' -> {
                cursorCol = 0;
                lineFeed();
                state = State.GROUND;
            }
            case 'M' -> {
                reverseIndex();
                state = State.GROUND;
            }
            case 'c' -> {
                reset();
                state = State.GROUND;
            }
            case '(', ')', '*', '+' -> state = State.ESC_INTERMEDIATE;
            case '=', '>' -> state = State.GROUND; // keypad modes
            default -> state = State.GROUND;
        }
    }

    private void dispatchOsc() {
        String s = oscBuffer.toString();
        oscBuffer.setLength(0);
        int semi = s.indexOf(';');
        if (semi <= 0) return;
        String code = s.substring(0, semi);
        String val = s.substring(semi + 1);
        if ("0".equals(code) || "1".equals(code) || "2".equals(code)) {
            this.title = val;
        }
    }

    private void dispatchCsi(char cmd) {
        String raw = csiParams.toString();
        String inter = escIntermediate.toString();
        csiParams.setLength(0);
        escIntermediate.setLength(0);

        if ("!".equals(inter) && cmd == 'p') {
            softReset();
            return;
        }

        if (csiPrivate && (cmd == 'h' || cmd == 'l')) {
            boolean enable = cmd == 'h';
            for (int p : parseParams(raw)) {
                handleDecPrivateMode(p, enable);
            }
            return;
        }

        // Ignore secondary/private/Kitty keyboard protocol queries except DA
        if (">".equals(inter) || "<".equals(inter) || "=".equals(inter)) {
            if (">".equals(inter) && cmd == 'c' && autoReply != null) {
                autoReply.accept("\u001b[>0;10;1c".getBytes(StandardCharsets.UTF_8));
            }
            return;
        }

        int[] params = parseParams(raw);
        switch (cmd) {
            case 'A' -> { // CUU
                pendingWrap = false;
                int n = paramOr(params, 0, 1);
                int minRow = originMode ? scrollTop : 0;
                cursorRow = Math.max(minRow, cursorRow - n);
            }
            case 'B', 'e' -> { // CUD / VPR
                pendingWrap = false;
                int n = paramOr(params, 0, 1);
                int maxRow = originMode ? scrollBottom : rows - 1;
                cursorRow = Math.min(maxRow, cursorRow + n);
            }
            case 'C', 'a' -> { // CUF / HPR
                pendingWrap = false;
                cursorCol = Math.min(cols - 1, cursorCol + paramOr(params, 0, 1));
            }
            case 'D' -> { // CUB
                pendingWrap = false;
                cursorCol = Math.max(0, cursorCol - paramOr(params, 0, 1));
            }
            case 'E' -> { // CNL
                pendingWrap = false;
                cursorRow = Math.min(rows - 1, cursorRow + paramOr(params, 0, 1));
                cursorCol = 0;
            }
            case 'F' -> { // CPL
                pendingWrap = false;
                cursorRow = Math.max(0, cursorRow - paramOr(params, 0, 1));
                cursorCol = 0;
            }
            case 'G', '`' -> { // CHA / HPA
                pendingWrap = false;
                cursorCol = clamp(paramOr(params, 0, 1) - 1, 0, cols - 1);
            }
            case 'H', 'f' -> { // CUP / HVP
                pendingWrap = false;
                int r = paramOr(params, 0, 1) - 1;
                int c = paramOr(params, 1, 1) - 1;
                if (originMode) {
                    cursorRow = clamp(scrollTop + r, scrollTop, scrollBottom);
                } else {
                    cursorRow = clamp(r, 0, rows - 1);
                }
                cursorCol = clamp(c, 0, cols - 1);
            }
            case 'd' -> { // VPA
                pendingWrap = false;
                int r = paramOr(params, 0, 1) - 1;
                cursorRow = originMode ? clamp(scrollTop + r, scrollTop, scrollBottom) : clamp(r, 0, rows - 1);
            }
            case 'J' -> eraseDisplay(paramOrDefaultZero(params, 0));
            case 'K' -> eraseLine(paramOrDefaultZero(params, 0));
            case 'L' -> insertLines(paramOr(params, 0, 1));
            case 'M' -> deleteLines(paramOr(params, 0, 1));
            case 'P' -> deleteChars(paramOr(params, 0, 1));
            case '@' -> insertChars(paramOr(params, 0, 1));
            case 'X' -> eraseChars(paramOr(params, 0, 1));
            case 'S' -> scrollUp(scrollTop, scrollBottom, paramOr(params, 0, 1), false);
            case 'T' -> scrollDown(scrollTop, scrollBottom, paramOr(params, 0, 1));
            case 'r' -> { // DECSTBM
                int top = paramOr(params, 0, 1) - 1;
                int bot = paramOr(params, 1, rows) - 1;
                if (top < 0) top = 0;
                if (bot >= rows) bot = rows - 1;
                if (top < bot) {
                    scrollTop = top;
                    scrollBottom = bot;
                }
                cursorRow = originMode ? scrollTop : 0;
                cursorCol = 0;
                pendingWrap = false;
            }
            case 's' -> saveCursor();
            case 'u' -> restoreCursor();
            case 'm' -> handleSgr(raw);
            case 'n' -> { // DSR
                if (autoReply != null) {
                    int mode = paramOrDefaultZero(params, 0);
                    if (mode == 6) {
                        String resp = "\u001b[" + (cursorRow + 1) + ";" + (cursorCol + 1) + "R";
                        autoReply.accept(resp.getBytes(StandardCharsets.UTF_8));
                    } else if (mode == 5) {
                        autoReply.accept("\u001b[0n".getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
            case 'c' -> { // DA
                if (autoReply != null && !csiPrivate) {
                    autoReply.accept("\u001b[?62;22c".getBytes(StandardCharsets.UTF_8));
                }
            }
            default -> {}
        }
    }

    private void handleDecPrivateMode(int mode, boolean enable) {
        switch (mode) {
            case 1 -> applicationCursor = enable;
            case 6 -> {
                originMode = enable;
                cursorRow = enable ? scrollTop : 0;
                cursorCol = 0;
                pendingWrap = false;
            }
            case 7 -> autoWrap = enable;
            case 25 -> cursorVisible = enable;
            case 47, 1047 -> switchAltScreen(enable, false);
            case 1049 -> switchAltScreen(enable, true);
            case 1000, 1002, 1003 -> mouseMode = enable ? mode : (mouseMode == mode ? 0 : mouseMode);
            case 1006 -> sgrMouse = enable;
            case 2004 -> bracketedPaste = enable;
            default -> {}
        }
    }

    private void switchAltScreen(boolean toAlt, boolean saveRestore) {
        if (toAlt == usingAltScreen) return;
        if (toAlt) {
            if (saveRestore) {
                savedRow = cursorRow;
                savedCol = cursorCol;
                savedFg = curFg;
                savedBg = curBg;
                savedFlags = curFlags;
            }
            usingAltScreen = true;
            activeScreen = altScreen;
            scrollOffset = 0;
            for (int r = 0; r < rows; r++) {
                activeScreen[r].clear(0, cols, TerminalCell.DEFAULT_FG, TerminalCell.DEFAULT_BG);
            }
            cursorRow = 0;
            cursorCol = 0;
            scrollTop = 0;
            scrollBottom = rows - 1;
            pendingWrap = false;
        } else {
            usingAltScreen = false;
            activeScreen = primaryScreen;
            scrollTop = 0;
            scrollBottom = rows - 1;
            if (saveRestore) {
                cursorRow = clamp(savedRow, 0, rows - 1);
                cursorCol = clamp(savedCol, 0, cols - 1);
                curFg = savedFg;
                curBg = savedBg;
                curFlags = savedFlags;
            }
            pendingWrap = false;
        }
    }

    private void saveCursor() {
        if (usingAltScreen) {
            savedAltRow = cursorRow;
            savedAltCol = cursorCol;
            savedAltFg = curFg;
            savedAltBg = curBg;
            savedAltFlags = curFlags;
        } else {
            savedRow = cursorRow;
            savedCol = cursorCol;
            savedFg = curFg;
            savedBg = curBg;
            savedFlags = curFlags;
        }
    }

    private void restoreCursor() {
        if (usingAltScreen) {
            cursorRow = clamp(savedAltRow, 0, rows - 1);
            cursorCol = clamp(savedAltCol, 0, cols - 1);
            curFg = savedAltFg;
            curBg = savedAltBg;
            curFlags = savedAltFlags;
        } else {
            cursorRow = clamp(savedRow, 0, rows - 1);
            cursorCol = clamp(savedCol, 0, cols - 1);
            curFg = savedFg;
            curBg = savedBg;
            curFlags = savedFlags;
        }
        pendingWrap = false;
    }

    private void handleSgr(String raw) {
        if (raw.isEmpty()) {
            curFg = TerminalCell.DEFAULT_FG;
            curBg = TerminalCell.DEFAULT_BG;
            curFlags = 0;
            return;
        }
        String[] parts = raw.split(";", -1);
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty()) {
                resetSgr();
                continue;
            }
            // Handle colon-separated subparams like 38:2::r:g:b or 38:5:n
            if (part.indexOf(':') >= 0) {
                String[] sub = part.split(":", -1);
                int code = parseIntSafe(sub[0], 0);
                if ((code == 38 || code == 48) && sub.length >= 3) {
                    int mode = parseIntSafe(sub[1], -1);
                    int color = -1;
                    if (mode == 5) {
                        int idx = clamp(parseIntSafe(sub[2], 0), 0, 255);
                        color = XTERM_256[idx];
                    } else if (mode == 2) {
                        int off = sub.length >= 6 ? 3 : 2;
                        if (sub.length >= off + 3) {
                            int r = clamp(parseIntSafe(sub[off], 0), 0, 255);
                            int g = clamp(parseIntSafe(sub[off + 1], 0), 0, 255);
                            int b = clamp(parseIntSafe(sub[off + 2], 0), 0, 255);
                            color = 0xFF000000 | (r << 16) | (g << 8) | b;
                        }
                    }
                    if (color != -1) {
                        if (code == 38) curFg = color;
                        else curBg = color;
                    }
                } else if (code == 4) {
                    if (sub.length > 1 && parseIntSafe(sub[1], 1) == 0) curFlags &= ~TerminalCell.UNDERLINE;
                    else curFlags |= TerminalCell.UNDERLINE;
                }
                continue;
            }

            int code = parseIntSafe(part, 0);
            if (code == 0) {
                resetSgr();
            } else if (code == 1) {
                curFlags |= TerminalCell.BOLD;
            } else if (code == 2) {
                curFlags |= TerminalCell.DIM;
            } else if (code == 3) {
                curFlags |= TerminalCell.ITALIC;
            } else if (code == 4) {
                curFlags |= TerminalCell.UNDERLINE;
            } else if (code == 7) {
                curFlags |= TerminalCell.INVERSE;
            } else if (code == 9) {
                curFlags |= TerminalCell.STRIKE;
            } else if (code == 22) {
                curFlags &= ~(TerminalCell.BOLD | TerminalCell.DIM);
            } else if (code == 23) {
                curFlags &= ~TerminalCell.ITALIC;
            } else if (code == 24) {
                curFlags &= ~TerminalCell.UNDERLINE;
            } else if (code == 27) {
                curFlags &= ~TerminalCell.INVERSE;
            } else if (code == 29) {
                curFlags &= ~TerminalCell.STRIKE;
            } else if (code >= 30 && code <= 37) {
                curFg = ANSI_16[code - 30];
            } else if (code == 39) {
                curFg = TerminalCell.DEFAULT_FG;
            } else if (code >= 40 && code <= 47) {
                curBg = ANSI_16[code - 40];
            } else if (code == 49) {
                curBg = TerminalCell.DEFAULT_BG;
            } else if (code >= 90 && code <= 97) {
                curFg = ANSI_16[code - 90 + 8];
            } else if (code >= 100 && code <= 107) {
                curBg = ANSI_16[code - 100 + 8];
            } else if (code == 38 || code == 48) {
                boolean isFg = code == 38;
                if (i + 1 < parts.length) {
                    int mode = parseIntSafe(parts[i + 1], -1);
                    if (mode == 5 && i + 2 < parts.length) {
                        int idx = clamp(parseIntSafe(parts[i + 2], 0), 0, 255);
                        if (isFg) curFg = XTERM_256[idx];
                        else curBg = XTERM_256[idx];
                        i += 2;
                    } else if (mode == 2 && i + 4 < parts.length) {
                        int r = clamp(parseIntSafe(parts[i + 2], 0), 0, 255);
                        int g = clamp(parseIntSafe(parts[i + 3], 0), 0, 255);
                        int b = clamp(parseIntSafe(parts[i + 4], 0), 0, 255);
                        int col = 0xFF000000 | (r << 16) | (g << 8) | b;
                        if (isFg) curFg = col;
                        else curBg = col;
                        i += 4;
                    }
                }
            }
        }
    }

    private void resetSgr() {
        curFg = TerminalCell.DEFAULT_FG;
        curBg = TerminalCell.DEFAULT_BG;
        curFlags = 0;
    }

    private void putChar(int cp) {
        if (isZeroWidth(cp)) return;
        if (pendingWrap) {
            if (autoWrap) {
                cursorCol = 0;
                lineFeed();
            }
            pendingWrap = false;
        }
        Line line = activeScreen[cursorRow];
        line.cp[cursorCol] = cp;
        line.fg[cursorCol] = curFg;
        line.bg[cursorCol] = curBg;
        line.flags[cursorCol] = curFlags;

        if (cursorCol == cols - 1) {
            if (autoWrap) {
                pendingWrap = true;
            }
        } else {
            cursorCol++;
        }
    }

    private static boolean isZeroWidth(int cp) {
        int type = Character.getType(cp);
        return type == Character.NON_SPACING_MARK
                || type == Character.ENCLOSING_MARK
                || type == Character.FORMAT;
    }

    private void lineFeed() {
        pendingWrap = false;
        if (cursorRow == scrollBottom) {
            scrollUp(scrollTop, scrollBottom, 1, !usingAltScreen && scrollTop == 0 && scrollBottom == rows - 1);
        } else if (cursorRow < rows - 1) {
            cursorRow++;
        }
    }

    private void reverseIndex() {
        pendingWrap = false;
        if (cursorRow == scrollTop) {
            scrollDown(scrollTop, scrollBottom, 1);
        } else if (cursorRow > 0) {
            cursorRow--;
        }
    }

    private void scrollUp(int top, int bot, int n, boolean saveToScrollback) {
        n = Math.min(n, bot - top + 1);
        for (int k = 0; k < n; k++) {
            Line evicted = activeScreen[top];
            if (saveToScrollback) {
                pushScrollback(evicted);
            }
            for (int r = top; r < bot; r++) {
                activeScreen[r] = activeScreen[r + 1];
            }
            Line fresh = saveToScrollback ? new Line(cols) : evicted;
            fresh.clear(0, cols, curFg, curBg);
            activeScreen[bot] = fresh;
        }
    }

    private void scrollDown(int top, int bot, int n) {
        n = Math.min(n, bot - top + 1);
        for (int k = 0; k < n; k++) {
            Line reused = activeScreen[bot];
            for (int r = bot; r > top; r--) {
                activeScreen[r] = activeScreen[r - 1];
            }
            reused.clear(0, cols, curFg, curBg);
            activeScreen[top] = reused;
        }
    }

    private void pushScrollback(Line line) {
        scrollback.addLast(line);
        while (scrollback.size() > MAX_SCROLLBACK) {
            scrollback.removeFirst();
        }
        if (scrollOffset > 0) {
            scrollOffset = Math.min(scrollOffset + 1, scrollback.size());
        }
    }

    private void eraseDisplay(int mode) {
        pendingWrap = false;
        switch (mode) {
            case 0 -> {
                activeScreen[cursorRow].clear(cursorCol, cols, curFg, curBg);
                for (int r = cursorRow + 1; r < rows; r++) activeScreen[r].clear(0, cols, curFg, curBg);
            }
            case 1 -> {
                for (int r = 0; r < cursorRow; r++) activeScreen[r].clear(0, cols, curFg, curBg);
                activeScreen[cursorRow].clear(0, cursorCol + 1, curFg, curBg);
            }
            case 2 -> {
                for (int r = 0; r < rows; r++) activeScreen[r].clear(0, cols, curFg, curBg);
            }
            case 3 -> {
                for (int r = 0; r < rows; r++) activeScreen[r].clear(0, cols, curFg, curBg);
                if (!usingAltScreen) {
                    scrollback.clear();
                    scrollOffset = 0;
                }
            }
            default -> {}
        }
    }

    private void eraseLine(int mode) {
        pendingWrap = false;
        Line line = activeScreen[cursorRow];
        switch (mode) {
            case 0 -> line.clear(cursorCol, cols, curFg, curBg);
            case 1 -> line.clear(0, cursorCol + 1, curFg, curBg);
            case 2 -> line.clear(0, cols, curFg, curBg);
            default -> {}
        }
    }

    private void insertLines(int n) {
        if (cursorRow < scrollTop || cursorRow > scrollBottom) return;
        scrollDown(cursorRow, scrollBottom, n);
    }

    private void deleteLines(int n) {
        if (cursorRow < scrollTop || cursorRow > scrollBottom) return;
        scrollUp(cursorRow, scrollBottom, n, false);
    }

    private void insertChars(int n) {
        Line line = activeScreen[cursorRow];
        n = Math.min(n, cols - cursorCol);
        for (int c = cols - 1; c >= cursorCol + n; c--) {
            line.cp[c] = line.cp[c - n];
            line.fg[c] = line.fg[c - n];
            line.bg[c] = line.bg[c - n];
            line.flags[c] = line.flags[c - n];
        }
        line.clear(cursorCol, cursorCol + n, curFg, curBg);
    }

    private void deleteChars(int n) {
        Line line = activeScreen[cursorRow];
        n = Math.min(n, cols - cursorCol);
        for (int c = cursorCol; c < cols - n; c++) {
            line.cp[c] = line.cp[c + n];
            line.fg[c] = line.fg[c + n];
            line.bg[c] = line.bg[c + n];
            line.flags[c] = line.flags[c + n];
        }
        line.clear(cols - n, cols, curFg, curBg);
    }

    private void eraseChars(int n) {
        Line line = activeScreen[cursorRow];
        line.clear(cursorCol, Math.min(cols, cursorCol + n), curFg, curBg);
    }

    public synchronized TerminalSnapshot snapshot() {
        TerminalSnapshot.Row[] out = new TerminalSnapshot.Row[rows];
        int offset = usingAltScreen ? 0 : clamp(scrollOffset, 0, scrollback.size());
        if (offset == 0) {
            for (int r = 0; r < rows; r++) out[r] = activeScreen[r].copy(cols);
        } else {
            Line[] sbArr = scrollback.toArray(new Line[0]);
            int sbLen = sbArr.length;
            for (int r = 0; r < rows; r++) {
                int virtualIdx = sbLen - offset + r;
                if (virtualIdx >= 0 && virtualIdx < sbLen) {
                    out[r] = sbArr[virtualIdx].copy(cols);
                } else {
                    int screenRow = virtualIdx - sbLen;
                    if (screenRow >= 0 && screenRow < rows) {
                        out[r] = activeScreen[screenRow].copy(cols);
                    } else {
                        out[r] = new Line(cols).copy(cols);
                    }
                }
            }
        }
        int visibleCursorRow = (offset == 0) ? cursorRow : -1;
        return new TerminalSnapshot(
                cols, rows,
                visibleCursorRow, cursorCol, cursorVisible && offset == 0,
                offset, scrollback.size(),
                usingAltScreen, bracketedPaste, applicationCursor,
                mouseMode, sgrMouse,
                title, TerminalCell.DEFAULT_FG, TerminalCell.DEFAULT_BG,
                out
        );
    }

    public synchronized String getPlainText() {
        return snapshot().allText();
    }

    private static int[] parseParams(String raw) {
        if (raw.isEmpty()) return new int[0];
        String[] parts = raw.split(";", -1);
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            int colon = p.indexOf(':');
            if (colon >= 0) p = p.substring(0, colon);
            out[i] = p.isEmpty() ? 0 : parseIntSafe(p, 0);
        }
        return out;
    }

    private static int paramOr(int[] params, int idx, int def) {
        if (idx >= params.length || params[idx] <= 0) return def;
        return params[idx];
    }

    private static int paramOrDefaultZero(int[] params, int idx) {
        if (idx >= params.length) return 0;
        return Math.max(0, params[idx]);
    }

    private static int parseIntSafe(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
