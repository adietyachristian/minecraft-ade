package dev.mcade.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class HcFramedClientTest {

    @Test
    void encodeHeaderLittleEndian() {
        byte[] hdr = HcFramedClient.encodeHeader(7, HcFramedClient.KIND_DATA, 256);
        assertEquals(9, hdr.length);
        ByteBuffer bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(7, bb.getInt());
        assertEquals(0, bb.get());
        assertEquals(256, bb.getInt());
    }

    @Test
    void liveRoundTripWithHerdrCore() throws Exception {
        if (!Files.exists(HcFramedClient.defaultSocketPath())) {
            return; // skip if hc is not running
        }
        try (HcFramedClient client = HcFramedClient.connect((m, p) -> {}, t -> {})) {
            assertNotNull(client.getServerVersion());
            JsonObject list = client.call("terminal.list", new JsonObject()).get(5, TimeUnit.SECONDS);
            assertTrue(list.has("terminals"));

            // Spawn a short-lived test terminal, attach, verify ANSI decoded by TerminalEmulator, then kill
            JsonObject runParams = new JsonObject();
            JsonArray argv = new JsonArray();
            argv.add("/bin/sh");
            argv.add("-c");
            argv.add("printf '\\033[32mMCADE_LIVE_OK\\033[0m\\r\\n'; sleep 10");
            runParams.add("argv", argv);
            runParams.addProperty("name", "mcade-junit-smoke");
            runParams.addProperty("rm", true);
            JsonObject sz = new JsonObject();
            sz.addProperty("cols", 80);
            sz.addProperty("rows", 24);
            runParams.add("size", sz);

            JsonObject runRes = client.call("terminal.run", runParams).get(5, TimeUnit.SECONDS);
            String tid = runRes.get("address").getAsString();
            assertNotNull(tid);

            try {
                TerminalEmulator emu = new TerminalEmulator(80, 24);
                CountDownLatch found = new CountDownLatch(1);

                JsonObject att = new JsonObject();
                att.addProperty("terminal", tid);
                att.addProperty("cols", 80);
                att.addProperty("rows", 24);
                att.addProperty("history", 0);
                att.addProperty("observe", false);
                JsonObject attRes = client.callAndAttach(att, new HcFramedClient.StreamHandler() {
                    @Override
                    public void onData(byte[] data) {
                        emu.feed(data, 0, data.length);
                        if (emu.getPlainText().contains("MCADE_LIVE_OK")) {
                            found.countDown();
                        }
                    }
                    @Override public void onResize(int cols, int rows) {}
                    @Override public void onClose() {}
                }).get(5, TimeUnit.SECONDS);
                assertTrue(attRes.has("channel"));
                int ch = attRes.get("channel").getAsInt();

                assertTrue(found.await(5, TimeUnit.SECONDS), "Expected MCADE_LIVE_OK in attached stream; got:\n" + emu.getPlainText());
                assertTrue(emu.snapshot().allText().contains("MCADE_LIVE_OK"));

                // Verify interactive input (typing) works end-to-end on attach channel
                CountDownLatch typedFound = new CountDownLatch(1);
                client.registerStream(ch, new HcFramedClient.StreamHandler() {
                    @Override
                    public void onData(byte[] data) {
                        emu.feed(data, 0, data.length);
                        if (emu.getPlainText().contains("TYPED_OK")) {
                            typedFound.countDown();
                        }
                    }
                    @Override public void onResize(int cols, int rows) {}
                    @Override public void onClose() {}
                });
                client.sendStreamData(ch, "TYPED_OK".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                // Echoed back by PTY line discipline when terminal is in canonical mode (default for sleep)
                assertTrue(typedFound.await(5, TimeUnit.SECONDS), "Expected TYPED_OK echo; got:\n" + emu.getPlainText());
            } finally {
                try {
                    JsonObject kp = new JsonObject();
                    kp.addProperty("terminal", tid);
                    client.call("terminal.kill", kp).get(5, TimeUnit.SECONDS);
                } catch (Exception ignored) {}
            }
        }
    }
}
