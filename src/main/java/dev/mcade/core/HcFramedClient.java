package dev.mcade.core;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.*;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Framed binary OpenRPC client for herdr-core (hc).
 * Wire format after {@code hello {framed: true}}:
 *   {@code [channel u32 LE][kind u8][len u32 LE][payload]}
 * Kinds: 0=DATA, 1=CREDIT, 2=CLOSE, 3=RESIZE, 4=FOCUS, 5=FACTS, 6=AUTOMATIC_INPUT, 7=SIZE_CONTROL.
 */
public final class HcFramedClient implements Closeable {
    public static final byte KIND_DATA = 0;
    public static final byte KIND_CREDIT = 1;
    public static final byte KIND_CLOSE = 2;
    public static final byte KIND_RESIZE = 3;
    public static final byte KIND_FOCUS = 4;
    public static final byte KIND_FACTS = 5;
    public static final byte KIND_AUTO_INPUT = 6;
    public static final byte KIND_SIZE_CONTROL = 7;

    private static final Gson GSON = new Gson();

    private final SocketChannel socketChannel;
    private final Process process;
    private final DataInputStream in;
    private final OutputStream out;
    private final Object writeLock = new Object();

    private final AtomicInteger nextId = new AtomicInteger(2);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final ConcurrentHashMap<Integer, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, StreamHandler> pendingAttach = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, StreamHandler> streams = new ConcurrentHashMap<>();

    private final Thread readerThread;
    private final BiConsumer<String, JsonObject> notificationListener;
    private final Consumer<Throwable> disconnectListener;
    private final String serverVersion;

    public interface StreamHandler {
        void onData(byte[] data);
        void onResize(int cols, int rows);
        void onClose();
    }

    private HcFramedClient(
            SocketChannel socketChannel,
            Process process,
            InputStream rawIn,
            OutputStream rawOut,
            BiConsumer<String, JsonObject> notificationListener,
            Consumer<Throwable> disconnectListener
    ) throws IOException {
        this.socketChannel = socketChannel;
        this.process = process;
        this.in = new DataInputStream(new BufferedInputStream(rawIn, 65536));
        this.out = new BufferedOutputStream(rawOut, 65536);
        this.notificationListener = notificationListener;
        this.disconnectListener = disconnectListener;

        // Perform line-delimited hello handshake switching into framed mode
        JsonObject helloReq = new JsonObject();
        helloReq.addProperty("jsonrpc", "2.0");
        helloReq.addProperty("id", 1);
        helloReq.addProperty("method", "hello");
        JsonObject params = new JsonObject();
        params.addProperty("framed", true);
        helloReq.add("params", params);
        byte[] line = (GSON.toJson(helloReq) + "\n").getBytes(StandardCharsets.UTF_8);
        rawOut.write(line);
        rawOut.flush();

        String respLine = readAsciiLine(this.in);
        if (respLine == null) {
            throw new EOFException("hc closed connection during hello");
        }
        JsonObject resp = JsonParser.parseString(respLine).getAsJsonObject();
        if (resp.has("error")) {
            throw new IOException("hc hello error: " + resp.get("error"));
        }
        JsonObject result = resp.getAsJsonObject("result");
        if (result == null || !result.has("framed") || !result.get("framed").getAsBoolean()) {
            throw new IOException("hc refused framed mode: " + respLine);
        }
        this.serverVersion = result.has("version") ? result.get("version").getAsString() : "unknown";

        this.readerThread = Thread.ofVirtual().name("hc-framed-reader").start(this::readLoop);
    }

    private static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(512);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
        }
        if (b == -1 && buf.size() == 0) return null;
        return buf.toString(StandardCharsets.UTF_8);
    }

    public static HcFramedClient connect(
            BiConsumer<String, JsonObject> notificationListener,
            Consumer<Throwable> disconnectListener
    ) throws IOException {
        // 1. Try direct Unix domain socket first (zero child process overhead)
        Path sock = defaultSocketPath();
        if (sock != null && Files.exists(sock)) {
            try {
                SocketChannel sc = SocketChannel.open(StandardProtocolFamily.UNIX);
                sc.connect(UnixDomainSocketAddress.of(sock));
                return new HcFramedClient(
                        sc, null,
                        Channels.newInputStream(sc),
                        Channels.newOutputStream(sc),
                        notificationListener, disconnectListener
                );
            } catch (Exception ignored) {
                // Fall back to `hc connect`
            }
        }

        // 2. Fallback: spawn `herdr-core connect`
        String bin = findHcBinary();
        ProcessBuilder pb = new ProcessBuilder(bin, "connect");
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        return new HcFramedClient(
                null, p,
                p.getInputStream(),
                p.getOutputStream(),
                notificationListener, disconnectListener
        );
    }

    public static Path defaultSocketPath() {
        String home = System.getProperty("user.home", "");
        String session = System.getenv("HC_SESSION");
        if (session == null || session.isBlank()) session = "default";
        if (ShellUtils.isWindows()) {
            String localAppData = System.getenv("LOCALAPPDATA");
            if (localAppData != null && !localAppData.isBlank()) {
                return Path.of(localAppData, "herdr-core", session, session + ".sock");
            }
        }
        return Path.of(home, ".local", "state", "herdr-core", session, session + ".sock");
    }

    public static String findHcBinary() {
        String home = System.getProperty("user.home", "");
        if (ShellUtils.isWindows()) {
            String localAppData = System.getenv("LOCALAPPDATA");
            if (localAppData != null && !localAppData.isBlank()) {
                Path winBin = Path.of(localAppData, "herdr-core", "herdr-core.exe");
                if (Files.isExecutable(winBin)) return winBin.toString();
            }
            Path userBin = Path.of(home, ".local", "bin", "herdr-core.exe");
            if (Files.isExecutable(userBin)) return userBin.toString();
            return "herdr-core.exe";
        }
        Path localBin = Path.of(home, ".local", "bin", "herdr-core");
        if (Files.isExecutable(localBin)) return localBin.toString();
        Path localHc = Path.of(home, ".local", "bin", "hc");
        if (Files.isExecutable(localHc)) return localHc.toString();
        Path brewHc = Path.of("/opt/homebrew/bin/hc");
        if (Files.isExecutable(brewHc)) return brewHc.toString();
        Path usrLocal = Path.of("/usr/local/bin/hc");
        if (Files.isExecutable(usrLocal)) return usrLocal.toString();
        return "herdr-core";
    }

    public String getServerVersion() {
        return serverVersion;
    }

    public boolean isClosed() {
        return closed.get();
    }

    public CompletableFuture<JsonObject> call(String method, JsonObject params) {
        return callInternal(method, params, null);
    }

    /**
     * Calls {@code terminal.attach} and registers {@code handler} synchronously on the reader thread
     * before reading the next frame, guaranteeing no initial paint bytes are ever dropped.
     */
    public CompletableFuture<JsonObject> callAndAttach(JsonObject params, StreamHandler handler) {
        return callInternal("terminal.attach", params, handler);
    }

    private CompletableFuture<JsonObject> callInternal(String method, JsonObject params, StreamHandler attachHandler) {
        if (closed.get()) {
            return CompletableFuture.failedFuture(new IOException("hc client closed"));
        }
        int id = nextId.getAndIncrement();
        CompletableFuture<JsonObject> fut = new CompletableFuture<>();
        pending.put(id, fut);
        if (attachHandler != null) {
            pendingAttach.put(id, attachHandler);
        }

        JsonObject req = new JsonObject();
        req.addProperty("jsonrpc", "2.0");
        req.addProperty("id", id);
        req.addProperty("method", method);
        req.add("params", params != null ? params : new JsonObject());

        try {
            byte[] body = GSON.toJson(req).getBytes(StandardCharsets.UTF_8);
            sendFrame(0, KIND_DATA, body);
        } catch (IOException e) {
            pending.remove(id);
            pendingAttach.remove(id);
            fut.completeExceptionally(e);
        }
        return fut;
    }

    public void registerStream(int channel, StreamHandler handler) {
        streams.put(channel, handler);
    }

    public void unregisterStream(int channel) {
        streams.remove(channel);
    }

    public void sendStreamData(int channel, byte[] data) throws IOException {
        if (data == null || data.length == 0) return;
        sendFrame(channel, KIND_DATA, data);
    }

    public void sendAutoInput(int channel, byte[] data) throws IOException {
        if (data == null || data.length == 0) return;
        sendFrame(channel, KIND_AUTO_INPUT, data);
    }

    public void sendCredit(int channel, int bytesConsumed) throws IOException {
        if (bytesConsumed <= 0) return;
        byte[] payload = new byte[4];
        ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).putInt(bytesConsumed);
        sendFrame(channel, KIND_CREDIT, payload);
    }

    public void sendResize(int channel, int cols, int rows) throws IOException {
        byte[] payload = new byte[4];
        ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
                .putShort((short) Math.max(10, cols))
                .putShort((short) Math.max(4, rows));
        sendFrame(channel, KIND_RESIZE, payload);
    }

    public void sendFocus(int channel, boolean focused) throws IOException {
        sendFrame(channel, KIND_FOCUS, new byte[]{(byte) (focused ? 1 : 0)});
    }

    public void sendCloseChannel(int channel) throws IOException {
        sendFrame(channel, KIND_CLOSE, new byte[0]);
    }

    public void sendFrame(int channel, byte kind, byte[] payload) throws IOException {
        if (closed.get()) throw new IOException("hc client closed");
        int len = payload == null ? 0 : payload.length;
        byte[] hdr = encodeHeader(channel, kind, len);
        synchronized (writeLock) {
            out.write(hdr);
            if (len > 0) out.write(payload);
            out.flush();
        }
    }

    public static byte[] encodeHeader(int channel, byte kind, int len) {
        byte[] hdr = new byte[9];
        ByteBuffer bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(channel);
        bb.put(kind);
        bb.putInt(len);
        return hdr;
    }

    private void readLoop() {
        byte[] hdr = new byte[9];
        Throwable failure = null;
        try {
            while (!closed.get()) {
                in.readFully(hdr);
                ByteBuffer bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
                int channel = bb.getInt();
                byte kind = bb.get();
                int len = bb.getInt();
                if (len < 0 || len > 32 * 1024 * 1024) {
                    throw new IOException("Invalid frame length: " + len);
                }
                byte[] payload = len > 0 ? new byte[len] : new byte[0];
                if (len > 0) in.readFully(payload);

                if (channel == 0) {
                    if (kind == KIND_DATA) {
                        handleRpcPayload(payload);
                    }
                } else {
                    handleStreamFrame(channel, kind, payload);
                }
            }
        } catch (Throwable t) {
            if (!closed.get()) failure = t;
        } finally {
            closeInternal(failure);
        }
    }

    private void handleRpcPayload(byte[] payload) {
        String text = new String(payload, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) return;
        JsonObject msg = JsonParser.parseString(text).getAsJsonObject();
        if (msg.has("id") && !msg.get("id").isJsonNull()) {
            int id = msg.get("id").getAsInt();
            CompletableFuture<JsonObject> fut = pending.remove(id);
            StreamHandler attachHandler = pendingAttach.remove(id);
            if (fut != null) {
                if (msg.has("error")) {
                    fut.completeExceptionally(new IOException(msg.get("error").toString()));
                } else {
                    JsonElement res = msg.get("result");
                    JsonObject obj = res != null && res.isJsonObject() ? res.getAsJsonObject() : new JsonObject();
                    // Register stream handler BEFORE returning to readLoop so initial paint frames never drop
                    if (attachHandler != null && obj.has("channel") && !obj.get("channel").isJsonNull()) {
                        streams.put(obj.get("channel").getAsInt(), attachHandler);
                    }
                    fut.complete(obj);
                }
            }
        } else if (msg.has("method") && notificationListener != null) {
            String method = msg.get("method").getAsString();
            JsonObject params = msg.has("params") && msg.get("params").isJsonObject()
                    ? msg.getAsJsonObject("params") : new JsonObject();
            notificationListener.accept(method, params);
        }
    }

    private void handleStreamFrame(int channel, byte kind, byte[] payload) {
        StreamHandler h = streams.get(channel);
        switch (kind) {
            case KIND_DATA -> {
                if (h != null) h.onData(payload);
                // Always return CREDIT immediately so hc keeps streaming
                try {
                    sendCredit(channel, payload.length);
                } catch (IOException ignored) {}
            }
            case KIND_RESIZE -> {
                if (h != null && payload.length >= 4) {
                    ByteBuffer bb = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
                    int c = Short.toUnsignedInt(bb.getShort());
                    int r = Short.toUnsignedInt(bb.getShort());
                    h.onResize(c, r);
                }
            }
            case KIND_CLOSE -> {
                streams.remove(channel);
                if (h != null) h.onClose();
            }
            default -> {}
        }
    }

    @Override
    public void close() {
        closeInternal(null);
    }

    private void closeInternal(Throwable cause) {
        if (!closed.compareAndSet(false, true)) return;
        for (Map.Entry<Integer, CompletableFuture<JsonObject>> e : pending.entrySet()) {
            e.getValue().completeExceptionally(cause != null ? cause : new IOException("hc client closed"));
        }
        pending.clear();
        pendingAttach.clear();
        for (StreamHandler h : streams.values()) {
            try { h.onClose(); } catch (Throwable ignored) {}
        }
        streams.clear();
        try { if (socketChannel != null) socketChannel.close(); } catch (IOException ignored) {}
        if (process != null) process.destroyForcibly();
        if (cause != null && disconnectListener != null) {
            disconnectListener.accept(cause);
        }
    }
}
