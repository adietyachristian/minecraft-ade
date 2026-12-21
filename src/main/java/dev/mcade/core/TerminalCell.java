package dev.mcade.core;

public final class TerminalCell {
    public static final byte BOLD = 1;
    public static final byte DIM = 1 << 1;
    public static final byte ITALIC = 1 << 2;
    public static final byte UNDERLINE = 1 << 3;
    public static final byte INVERSE = 1 << 4;
    public static final byte STRIKE = 1 << 5;

    public static final int DEFAULT_FG = 0xFFE8E6F0;
    public static final int DEFAULT_BG = 0xFF100E16;

    private TerminalCell() {}
}
