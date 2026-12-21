package dev.mcade.core;

public final class TerminalSnapshot {
    public static final class Row {
        public final int[] codePoints;
        public final int[] fg;
        public final int[] bg;
        public final byte[] flags;

        public Row(int[] codePoints, int[] fg, int[] bg, byte[] flags) {
            this.codePoints = codePoints;
            this.fg = fg;
            this.bg = bg;
            this.flags = flags;
        }
    }

    public final int cols;
    public final int rows;
    public final int cursorRow;
    public final int cursorCol;
    public final boolean cursorVisible;
    public final int scrollOffset;
    public final int scrollbackSize;
    public final boolean altScreen;
    public final boolean bracketedPaste;
    public final boolean applicationCursor;
    public final int mouseMode; // 0=off, 1000=normal, 1002=button, 1003=any
    public final boolean sgrMouse;
    public final String title;
    public final int defaultFg;
    public final int defaultBg;
    public final Row[] lines;

    public TerminalSnapshot(
            int cols,
            int rows,
            int cursorRow,
            int cursorCol,
            boolean cursorVisible,
            int scrollOffset,
            int scrollbackSize,
            boolean altScreen,
            boolean bracketedPaste,
            boolean applicationCursor,
            int mouseMode,
            boolean sgrMouse,
            String title,
            int defaultFg,
            int defaultBg,
            Row[] lines
    ) {
        this.cols = cols;
        this.rows = rows;
        this.cursorRow = cursorRow;
        this.cursorCol = cursorCol;
        this.cursorVisible = cursorVisible;
        this.scrollOffset = scrollOffset;
        this.scrollbackSize = scrollbackSize;
        this.altScreen = altScreen;
        this.bracketedPaste = bracketedPaste;
        this.applicationCursor = applicationCursor;
        this.mouseMode = mouseMode;
        this.sgrMouse = sgrMouse;
        this.title = title;
        this.defaultFg = defaultFg;
        this.defaultBg = defaultBg;
        this.lines = lines;
    }

    public String lineText(int row) {
        if (row < 0 || row >= lines.length) return "";
        int[] cps = lines[row].codePoints;
        int end = cps.length;
        while (end > 0 && cps[end - 1] == ' ') end--;
        if (end == 0) return "";
        return new String(cps, 0, end);
    }

    public String allText() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) sb.append('\n');
            sb.append(lineText(i));
        }
        return sb.toString();
    }

    public String extractSelection(int r1, int c1, int r2, int c2) {
        if (lines.length == 0) return "";
        if (r1 > r2 || (r1 == r2 && c1 > c2)) {
            int tr = r1, tc = c1;
            r1 = r2; c1 = c2;
            r2 = tr; c2 = tc;
        }
        r1 = Math.max(0, Math.min(lines.length - 1, r1));
        r2 = Math.max(0, Math.min(lines.length - 1, r2));
        StringBuilder sb = new StringBuilder();
        for (int r = r1; r <= r2; r++) {
            if (r > r1) sb.append('\n');
            int[] cps = lines[r].codePoints;
            int sc = (r == r1) ? Math.max(0, Math.min(cps.length, c1)) : 0;
            int ec = (r == r2) ? Math.max(0, Math.min(cps.length, c2 + 1)) : cps.length;
            while (ec > sc && cps[ec - 1] == ' ') ec--;
            if (ec > sc) {
                sb.append(new String(cps, sc, ec - sc));
            }
        }
        return sb.toString();
    }
}
