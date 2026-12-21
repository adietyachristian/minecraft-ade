package dev.mcade.core;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class TerminalEmulatorTest {

    @Test
    void basicTextAndColors() {
        TerminalEmulator emu = new TerminalEmulator(40, 10);
        emu.feedText("\u001b[32;1mHello\u001b[0m \u001b[38;2;255;100;50mMC\u001b[0m");
        TerminalSnapshot snap = emu.snapshot();
        assertEquals("Hello MC", snap.lineText(0));
        assertEquals(0xFF7BE082, snap.lines[0].fg[0]);
        assertTrue((snap.lines[0].flags[0] & TerminalCell.BOLD) != 0);
        assertEquals(0xFFFF6432, snap.lines[0].fg[6]);
        assertEquals(0, snap.lines[0].flags[6]);
    }

    @Test
    void cursorMovementAndErase() {
        TerminalEmulator emu = new TerminalEmulator(20, 5);
        emu.feedText("ABCDEFGH\r\n12345678");
        emu.feedText("\u001b[1;3HXY");
        emu.feedText("\u001b[2;5H\u001b[K");
        TerminalSnapshot snap = emu.snapshot();
        assertEquals("ABXYEFGH", snap.lineText(0));
        assertEquals("1234", snap.lineText(1));
    }

    @Test
    void splitUtf8AcrossChunks() {
        TerminalEmulator emu = new TerminalEmulator(20, 4);
        byte[] box = "╭─●─╮".getBytes(StandardCharsets.UTF_8);
        // Feed one byte at a time to simulate arbitrary framed PTY splits
        for (byte b : box) {
            emu.feed(new byte[]{b}, 0, 1);
        }
        assertEquals("╭─●─╮", emu.snapshot().lineText(0));
    }

    @Test
    void altScreenPreservesPrimaryAndCursor() {
        TerminalEmulator emu = new TerminalEmulator(20, 5);
        emu.feedText("PRIMARY");
        int savedCol = emu.snapshot().cursorCol;
        emu.feedText("\u001b[?1049h\u001b[2;1HALT_TUI");
        assertTrue(emu.snapshot().altScreen);
        assertEquals("ALT_TUI", emu.snapshot().lineText(1));
        emu.feedText("\u001b[?1049l");
        assertFalse(emu.snapshot().altScreen);
        assertEquals("PRIMARY", emu.snapshot().lineText(0));
        assertEquals(savedCol, emu.snapshot().cursorCol);
    }

    @Test
    void scrollbackWorks() {
        TerminalEmulator emu = new TerminalEmulator(20, 4);
        for (int i = 1; i <= 8; i++) {
            emu.feedText("line " + i + (i < 8 ? "\r\n" : ""));
        }
        assertEquals("line 5", emu.snapshot().lineText(0));
        assertEquals("line 8", emu.snapshot().lineText(3));
        emu.scrollBy(2);
        assertEquals("line 3", emu.snapshot().lineText(0));
        emu.resetScroll();
        assertEquals("line 5", emu.snapshot().lineText(0));
    }

    @Test
    void dsrAutoReplyAndOscTitle() {
        AtomicReference<String> reply = new AtomicReference<>("");
        TerminalEmulator emu = new TerminalEmulator(30, 10, bytes -> reply.set(new String(bytes, StandardCharsets.UTF_8)));
        emu.feedText("\u001b]2;Claude Code\u0007\u001b[4;7H\u001b[6n");
        assertEquals("Claude Code", emu.snapshot().title);
        assertEquals("\u001b[4;7R", reply.get());
    }

    @Test
    void canAbortsSequenceLikeHcInitialPaint() {
        TerminalEmulator emu = new TerminalEmulator(30, 6);
        emu.feedText("\u0018\u001b[!p\u001b[?2026l\u001b[32mREADY\u001b[0m");
        assertEquals("READY", emu.snapshot().lineText(0));
    }

    @Test
    void ignoresKittyGraphicsApcAndPmAndSos() {
        TerminalEmulator emu = new TerminalEmulator(40, 6);
        // Simulate Kitty graphics protocol APC split across two chunks (like Claude Code / Ghostty sends)
        emu.feedText("BEFORE ");
        emu.feedText("\u001b_Ga=T,f=100,i=1;RWEJUPAgVuAhDuVC9");
        emu.feedText("Duv/UeOjxFy3A8+820iSfEvARaWJ4=\u001b\\");
        // Also simulate PM (ESC ^) and SOS (ESC X) and DCS (ESC P)
        emu.feedText("\u001b^SECRET\u001b\\\u001bXIGNORED\u001b\\\u001bP1$r0m\u001b\\\u001b[=5;1uAFTER");
        assertEquals("BEFORE AFTER", emu.snapshot().lineText(0));
    }

    @Test
    void tracksMouseModeAndSgrMouse() {
        TerminalEmulator emu = new TerminalEmulator(40, 6);
        assertEquals(0, emu.getMouseMode());
        assertFalse(emu.isSgrMouse());
        emu.feedText("\u001b[?1000h\u001b[?1006h");
        assertEquals(1000, emu.getMouseMode());
        assertTrue(emu.isSgrMouse());
        assertEquals(1000, emu.snapshot().mouseMode);
        assertTrue(emu.snapshot().sgrMouse);
        emu.feedText("\u001b[?1002h");
        assertEquals(1002, emu.getMouseMode());
        // Disabling 1000 should not clear active 1002
        emu.feedText("\u001b[?1000l");
        assertEquals(1002, emu.getMouseMode());
        emu.feedText("\u001b[?1002l\u001b[?1006l");
        assertEquals(0, emu.getMouseMode());
        assertFalse(emu.isSgrMouse());
    }

    @Test
    void extractsForwardAndReversedSelections() {
        TerminalEmulator emu = new TerminalEmulator(20, 4);
        emu.feedText("Hello world\r\nSecond line\r\nThird line");
        TerminalSnapshot snap = emu.snapshot();
        assertEquals("world", snap.extractSelection(0, 6, 0, 10));
        assertEquals("world", snap.extractSelection(0, 10, 0, 6));
        assertEquals("world\nSecond line\nThi", snap.extractSelection(0, 6, 2, 2));
        assertEquals("world\nSecond line\nThi", snap.extractSelection(2, 2, 0, 6));
    }
}
