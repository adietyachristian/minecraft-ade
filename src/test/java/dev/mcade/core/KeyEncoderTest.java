package dev.mcade.core;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class KeyEncoderTest {

    @Test
    void ctrlLettersAndSpecials() {
        assertArrayEquals(new byte[]{0x03}, KeyEncoder.encodeKey(KeyEncoder.KEY_C, KeyEncoder.MOD_CONTROL, false));
        assertArrayEquals(new byte[]{0x04}, KeyEncoder.encodeKey(KeyEncoder.KEY_A + 3, KeyEncoder.MOD_CONTROL, false));
        assertArrayEquals(new byte[]{0x1B}, KeyEncoder.encodeKey(KeyEncoder.KEY_ESCAPE, 0, false));
        assertArrayEquals("\r".getBytes(StandardCharsets.UTF_8), KeyEncoder.encodeKey(KeyEncoder.KEY_ENTER, 0, false));
        assertArrayEquals("\u001b[Z".getBytes(StandardCharsets.UTF_8), KeyEncoder.encodeKey(KeyEncoder.KEY_TAB, KeyEncoder.MOD_SHIFT, false));
    }

    @Test
    void altLetters() {
        assertArrayEquals("\u001bf".getBytes(StandardCharsets.UTF_8), KeyEncoder.encodeKey(KeyEncoder.KEY_A + 5, KeyEncoder.MOD_ALT, false));
        assertArrayEquals("\u001bF".getBytes(StandardCharsets.UTF_8), KeyEncoder.encodeKey(KeyEncoder.KEY_A + 5, KeyEncoder.MOD_ALT | KeyEncoder.MOD_SHIFT, false));
    }

    @Test
    void arrowsHonorAppCursorAndModifiers() {
        assertArrayEquals("\u001b[A".getBytes(StandardCharsets.UTF_8), KeyEncoder.encodeKey(KeyEncoder.KEY_UP, 0, false));
        assertArrayEquals("\u001bOA".getBytes(StandardCharsets.UTF_8), KeyEncoder.encodeKey(KeyEncoder.KEY_UP, 0, true));
        assertArrayEquals("\u001b[1;5C".getBytes(StandardCharsets.UTF_8), KeyEncoder.encodeKey(KeyEncoder.KEY_RIGHT, KeyEncoder.MOD_CONTROL, false));
    }

    @Test
    void bracketedPasteWraps() {
        byte[] raw = KeyEncoder.encodePaste("hello\nworld", false);
        assertEquals("hello\rworld", new String(raw, StandardCharsets.UTF_8));
        byte[] wrapped = KeyEncoder.encodePaste("hello\nworld", true);
        assertEquals("\u001b[200~hello\rworld\u001b[201~", new String(wrapped, StandardCharsets.UTF_8));
    }

    @Test
    void encodesSgrMouseEvents() {
        assertEquals("\u001b[<0;12;5M", new String(KeyEncoder.encodeSgrMouse(0, 12, 5, false, false, 0), StandardCharsets.UTF_8));
        assertEquals("\u001b[<0;12;5m", new String(KeyEncoder.encodeSgrMouse(0, 12, 5, true, false, 0), StandardCharsets.UTF_8));
        assertEquals("\u001b[<32;15;6M", new String(KeyEncoder.encodeSgrMouse(0, 15, 6, false, true, 0), StandardCharsets.UTF_8));
        assertEquals("\u001b[<64;3;4M", new String(KeyEncoder.encodeSgrMouse(64, 3, 4, false, false, 0), StandardCharsets.UTF_8));
        assertEquals("\u001b[<20;1;1M", new String(KeyEncoder.encodeSgrMouse(0, 0, -2, false, false, KeyEncoder.MOD_SHIFT | KeyEncoder.MOD_CONTROL), StandardCharsets.UTF_8));
    }
}
