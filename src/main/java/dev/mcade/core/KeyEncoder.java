package dev.mcade.core;

import java.nio.charset.StandardCharsets;

/**
 * Encodes Minecraft 26.3 SDL3/USB-HID scancodes ({@code com.mojang.blaze3d.platform.InputConstants})
 * and SDL modifier bitmasks into VT100/xterm terminal byte sequences.
 */
public final class KeyEncoder {
    // USB HID / SDL3 scancodes matching Minecraft 26.3 InputConstants
    public static final int KEY_A = 4;
    public static final int KEY_C = 6;
    public static final int KEY_N = 17;
    public static final int KEY_V = 25;
    public static final int KEY_W = 26;
    public static final int KEY_Z = 29;
    public static final int KEY_1 = 30;
    public static final int KEY_2 = 31;
    public static final int KEY_6 = 35;
    public static final int KEY_9 = 38;
    public static final int KEY_0 = 39;

    public static final int KEY_ENTER = 40;
    public static final int KEY_ESCAPE = 41;
    public static final int KEY_BACKSPACE = 42;
    public static final int KEY_TAB = 43;
    public static final int KEY_SPACE = 44;
    public static final int KEY_MINUS = 45;
    public static final int KEY_LEFT_BRACKET = 47;
    public static final int KEY_RIGHT_BRACKET = 48;
    public static final int KEY_BACKSLASH = 49;
    public static final int KEY_SLASH = 56;

    public static final int KEY_F1 = 58;
    public static final int KEY_F2 = 59;
    public static final int KEY_F3 = 60;
    public static final int KEY_F4 = 61;
    public static final int KEY_F5 = 62;
    public static final int KEY_F6 = 63;
    public static final int KEY_F7 = 64;
    public static final int KEY_F8 = 65;
    public static final int KEY_F9 = 66;
    public static final int KEY_F10 = 67;
    public static final int KEY_F11 = 68;
    public static final int KEY_F12 = 69;

    public static final int KEY_INSERT = 73;
    public static final int KEY_HOME = 74;
    public static final int KEY_PAGE_UP = 75;
    public static final int KEY_DELETE = 76;
    public static final int KEY_END = 77;
    public static final int KEY_PAGE_DOWN = 78;
    public static final int KEY_RIGHT = 79;
    public static final int KEY_LEFT = 80;
    public static final int KEY_DOWN = 81;
    public static final int KEY_UP = 82;
    public static final int KEY_KP_ENTER = 88;
    public static final int KEY_RSHIFT = 229;

    // SDL3 modifier bitmasks matching Minecraft 26.3 InputConstants
    public static final int MOD_SHIFT = 3;
    public static final int MOD_CONTROL = 192;
    public static final int MOD_ALT = 768;
    public static final int MOD_SUPER = 3072;

    private static final byte[] EMPTY = new byte[0];

    private KeyEncoder() {}

    public static byte[] encodeKey(int key, int mods, boolean applicationCursor) {
        boolean shift = (mods & MOD_SHIFT) != 0;
        boolean ctrl = (mods & MOD_CONTROL) != 0;
        boolean alt = (mods & MOD_ALT) != 0;
        boolean sup = (mods & MOD_SUPER) != 0;

        // Ignore Command-shortcuts (handled by caller for copy/paste/close)
        if (sup) return EMPTY;

        int xtermMod = 1 + (shift ? 1 : 0) + (alt ? 2 : 0) + (ctrl ? 4 : 0);

        if (ctrl && !alt) {
            if (key >= KEY_A && key <= KEY_Z) {
                return new byte[]{(byte) (key - KEY_A + 1)};
            }
            return switch (key) {
                case KEY_SPACE, KEY_2 -> new byte[]{0x00};
                case KEY_LEFT_BRACKET -> new byte[]{0x1B};
                case KEY_BACKSLASH -> new byte[]{0x1C};
                case KEY_RIGHT_BRACKET -> new byte[]{0x1D};
                case KEY_6 -> new byte[]{0x1E};
                case KEY_MINUS, KEY_SLASH -> new byte[]{0x1F};
                default -> encodeSpecial(key, shift, xtermMod, applicationCursor);
            };
        }

        // Ctrl+Alt+<letter>
        if (ctrl && alt && key >= KEY_A && key <= KEY_Z) {
            return new byte[]{0x1B, (byte) (key - KEY_A + 1)};
        }

        // Alt+<letter/digit>
        if (alt && !ctrl) {
            if (key >= KEY_A && key <= KEY_Z) {
                char base = shift ? (char) ('A' + (key - KEY_A)) : (char) ('a' + (key - KEY_A));
                return new byte[]{0x1B, (byte) base};
            }
            if (key >= KEY_1 && key <= KEY_9) {
                return new byte[]{0x1B, (byte) ('1' + (key - KEY_1))};
            }
            if (key == KEY_0) {
                return new byte[]{0x1B, '0'};
            }
        }

        return encodeSpecial(key, shift, xtermMod, applicationCursor);
    }

    private static byte[] encodeSpecial(int key, boolean shift, int xtermMod, boolean appCursor) {
        String seq = switch (key) {
            case KEY_ENTER, KEY_KP_ENTER -> "\r";
            case KEY_BACKSPACE -> xtermMod == 1 ? "\u007f" : (shift ? "\u007f" : "\u001b\u007f");
            case KEY_ESCAPE -> "\u001b";
            case KEY_TAB -> shift ? "\u001b[Z" : "\t";
            case KEY_UP -> cursorSeq('A', xtermMod, appCursor);
            case KEY_DOWN -> cursorSeq('B', xtermMod, appCursor);
            case KEY_RIGHT -> cursorSeq('C', xtermMod, appCursor);
            case KEY_LEFT -> cursorSeq('D', xtermMod, appCursor);
            case KEY_HOME -> homeEndSeq('H', xtermMod, appCursor);
            case KEY_END -> homeEndSeq('F', xtermMod, appCursor);
            case KEY_INSERT -> tildeSeq(2, xtermMod);
            case KEY_DELETE -> tildeSeq(3, xtermMod);
            case KEY_PAGE_UP -> tildeSeq(5, xtermMod);
            case KEY_PAGE_DOWN -> tildeSeq(6, xtermMod);
            case KEY_F1 -> xtermMod == 1 ? "\u001bOP" : "\u001b[1;" + xtermMod + "P";
            case KEY_F2 -> xtermMod == 1 ? "\u001bOQ" : "\u001b[1;" + xtermMod + "Q";
            case KEY_F3 -> xtermMod == 1 ? "\u001bOR" : "\u001b[1;" + xtermMod + "R";
            case KEY_F4 -> xtermMod == 1 ? "\u001bOS" : "\u001b[1;" + xtermMod + "S";
            case KEY_F5 -> tildeSeq(15, xtermMod);
            case KEY_F6 -> tildeSeq(17, xtermMod);
            case KEY_F7 -> tildeSeq(18, xtermMod);
            case KEY_F8 -> tildeSeq(19, xtermMod);
            case KEY_F9 -> tildeSeq(20, xtermMod);
            case KEY_F10 -> tildeSeq(21, xtermMod);
            case KEY_F11 -> tildeSeq(23, xtermMod);
            case KEY_F12 -> tildeSeq(24, xtermMod);
            default -> null;
        };
        return seq == null ? EMPTY : seq.getBytes(StandardCharsets.UTF_8);
    }

    private static String cursorSeq(char dir, int mod, boolean appCursor) {
        if (mod == 1) return (appCursor ? "\u001bO" : "\u001b[") + dir;
        return "\u001b[1;" + mod + dir;
    }

    private static String homeEndSeq(char dir, int mod, boolean appCursor) {
        if (mod == 1) return (appCursor ? "\u001bO" : "\u001b[") + dir;
        return "\u001b[1;" + mod + dir;
    }

    private static String tildeSeq(int code, int mod) {
        if (mod == 1) return "\u001b[" + code + "~";
        return "\u001b[" + code + ";" + mod + "~";
    }

    public static byte[] encodeChar(int codePoint) {
        if (codePoint < 32 || codePoint == 127) return EMPTY;
        return new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] encodePaste(String text, boolean bracketedPaste) {
        if (text == null || text.isEmpty()) return EMPTY;
        String normalized = text.replace("\r\n", "\r").replace("\n", "\r");
        if (bracketedPaste) {
            return ("\u001b[200~" + normalized + "\u001b[201~").getBytes(StandardCharsets.UTF_8);
        }
        return normalized.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Encodes an SGR mouse event ({@code CSI < btn ; col ; row M/m}) for TUI apps (vim, htop, Claude Code, tmux).
     * {@code button}: 0=left, 1=middle, 2=right, 64=wheel up, 65=wheel down.
     */
    public static byte[] encodeSgrMouse(int button, int col1Based, int row1Based, boolean release, boolean drag, int mods) {
        int cb = button;
        if (drag) cb += 32;
        if ((mods & MOD_SHIFT) != 0) cb += 4;
        if ((mods & MOD_ALT) != 0) cb += 8;
        if ((mods & MOD_CONTROL) != 0) cb += 16;
        int col = Math.max(1, col1Based);
        int row = Math.max(1, row1Based);
        char suffix = release ? 'm' : 'M';
        return ("\u001b[<" + cb + ";" + col + ";" + row + suffix).getBytes(StandardCharsets.UTF_8);
    }
}
