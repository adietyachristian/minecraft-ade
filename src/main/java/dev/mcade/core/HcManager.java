package dev.mcade.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.mcade.core.HcModels.AgentState;
import dev.mcade.core.HcModels.SpaceInfo;
import dev.mcade.core.HcModels.StatusNotification;
import dev.mcade.core.HcModels.TabInfo;
import dev.mcade.core.HcModels.TerminalInfo;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * High-level stateful manager around {@link HcFramedClient}.
 * Tracks terminals, Herdr spaces/tabs (from doc "herdr-app"), agent state transitions,
 * and the currently attached live PTY stream.
 */
public final class HcManager {
    private static final int DEFAULT_COLS = 100;
    private static final int DEFAULT_ROWS = 30;
    private static final int MONITOR_COLS = 64;
    private static final int MONITOR_ROWS = 20;

    private static final class MonitorStream {
        final String address;
        final TerminalEmulator emulator;
        volatile int channel = -1;
        volatile boolean attaching = false;
        volatile long lastAttemptMs = 0L;

        MonitorStream(String address) {
            this.address = address;
            this.emulator = new TerminalEmulator(MONITOR_COLS, MONITOR_ROWS);
        }
    }

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "hc-manager");
        t.setDaemon(true);
        return t;
    });

    private final ConcurrentHashMap<String, TerminalInfo> terminals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AgentState> lastStates = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, MonitorStream> monitorStreams = new ConcurrentHashMap<>();
    private volatile List<SpaceInfo> spaces = List.of();
    private volatile Map<String, TabInfo> tabs = Map.of();

    private volatile HcFramedClient client;
    private volatile boolean connected = false;
    private volatile String lastError = "";
    private volatile String serverVersion = "";

    private volatile int attachedChannel = -1;
    private volatile String attachedAddress = null;
    private volatile TerminalEmulator emulator = new TerminalEmulator(DEFAULT_COLS, DEFAULT_ROWS, this::sendAutoInputQuiet);
    private final AtomicBoolean reconnecting = new AtomicBoolean(false);
    private final AtomicBoolean started = new AtomicBoolean(false);

    private volatile Consumer<StatusNotification> notificationListener;
    private volatile Runnable stateChangeListener;

    public void setNotificationListener(Consumer<StatusNotification> listener) {
        this.notificationListener = listener;
    }

    public void setStateChangeListener(Runnable listener) {
        this.stateChangeListener = listener;
    }

    public void start() {
        if (!started.compareAndSet(false, true)) return;
        scheduler.scheduleAtFixedRate(this::ensureConnected, 0, 3, TimeUnit.SECONDS);
    }

    public void stop() {
        scheduler.shutdownNow();
        monitorStreams.clear();
        HcFramedClient c = this.client;
        this.client = null;
        this.connected = false;
        if (c != null) c.close();
    }

    /**
     * Returns the best live {@link TerminalEmulator} for a 3D monitor showing {@code address}:
     * reuses the active AdeScreen stream if attached, otherwise uses the background monitor stream.
     */
    public TerminalEmulator getEmulatorFor(String address) {
        if (address == null || address.isBlank()) return null;
        if (address.equals(this.attachedAddress)) {
            return this.emulator;
        }
        MonitorStream ms = monitorStreams.get(address);
        return ms != null ? ms.emulator : null;
    }

    /**
     * Keeps lightweight read-only background streams attached for all terminals pinned as 3D monitors.
     */
    public void syncMonitorStreams(Set<String> wantedAddresses) {
        Set<String> wanted = wantedAddresses == null ? Set.of() : wantedAddresses;
        HcFramedClient c = this.client;

        // Close streams no longer pinned
        for (Iterator<Map.Entry<String, MonitorStream>> it = monitorStreams.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, MonitorStream> e = it.next();
            if (!wanted.contains(e.getKey())) {
                MonitorStream ms = e.getValue();
                int ch = ms.channel;
                if (c != null && !c.isClosed() && ch >= 0) {
                    c.unregisterStream(ch);
                    try { c.sendCloseChannel(ch); } catch (IOException ignored) {}
                }
                it.remove();
            }
        }

        if (c == null || c.isClosed()) return;
        long now = System.currentTimeMillis();

        for (String addr : wanted) {
            if (addr == null || addr.isBlank() || addr.equals(this.attachedAddress)) continue;
            MonitorStream ms = monitorStreams.computeIfAbsent(addr, MonitorStream::new);
            if (ms.channel >= 0 || ms.attaching || (now - ms.lastAttemptMs) < 5000L) continue;
            TerminalInfo info = terminals.get(addr);
            if (info != null && !info.isLive()) continue;

            ms.attaching = true;
            ms.lastAttemptMs = now;
            JsonObject params = new JsonObject();
            params.addProperty("terminal", addr);
            params.addProperty("cols", MONITOR_COLS);
            params.addProperty("rows", MONITOR_ROWS);
            params.addProperty("history", 0);
            params.addProperty("observe", true);

            HcFramedClient.StreamHandler handler = new HcFramedClient.StreamHandler() {
                @Override
                public void onData(byte[] data) {
                    ms.emulator.feed(data, 0, data.length);
                }
                @Override
                public void onResize(int newCols, int newRows) {
                    // Keep monitor grid bounded for crisp 3D display
                    ms.emulator.resize(Math.min(MONITOR_COLS, Math.max(20, newCols)),
                            Math.min(MONITOR_ROWS, Math.max(6, newRows)));
                }
                @Override
                public void onClose() {
                    ms.channel = -1;
                }
            };

            c.callAndAttach(params, handler).whenComplete((res, err) -> {
                ms.attaching = false;
                if (err != null || res == null || !res.has("channel")) {
                    // Fallback: snapshot via terminal.read so monitor still displays latest screen
                    readLines(addr, MONITOR_ROWS).thenAccept(text -> {
                        if (text != null && !text.isBlank()) {
                            ms.emulator.reset();
                            ms.emulator.feedText(text.replace("\n", "\r\n"));
                        }
                    });
                    return;
                }
                int ch = res.get("channel").getAsInt();
                if (!monitorStreams.containsKey(addr)) {
                    c.unregisterStream(ch);
                    try { c.sendCloseChannel(ch); } catch (IOException ignored) {}
                    return;
                }
                ms.channel = ch;
            });
        }
    }

    public boolean isConnected() {
        return connected && client != null && !client.isClosed();
    }

    public String getLastError() {
        return lastError;
    }

    public String getServerVersion() {
        return serverVersion;
    }

    public String getAttachedAddress() {
        return attachedAddress;
    }

    public TerminalEmulator getEmulator() {
        return emulator;
    }

    public List<TerminalInfo> getTerminals() {
        List<TerminalInfo> list = new ArrayList<>(terminals.values());
        list.sort((a, b) -> {
            int liveCmp = Boolean.compare(b.isLive(), a.isLive());
            if (liveCmp != 0) return liveCmp;
            int rankA = stateRank(a.agentState());
            int rankB = stateRank(b.agentState());
            if (rankA != rankB) return Integer.compare(rankA, rankB);
            return Long.compare(b.createdMs(), a.createdMs());
        });
        return list;
    }

    private static int stateRank(AgentState s) {
        return switch (s) {
            case BLOCKED -> 0;
            case WORKING -> 1;
            case DONE -> 2;
            case IDLE -> 3;
            case UNKNOWN -> 4;
        };
    }

    public TerminalInfo getTerminal(String address) {
        return address == null ? null : terminals.get(address);
    }

    public List<SpaceInfo> getSpaces() {
        return spaces;
    }

    public TabInfo getTab(String tabId) {
        return tabId == null ? null : tabs.get(tabId);
    }

    public int countByState(AgentState state) {
        int n = 0;
        for (TerminalInfo t : terminals.values()) {
            if (t.isLive() && t.agentState() == state) n++;
        }
        return n;
    }

    private void ensureConnected() {
        if (isConnected()) return;
        if (!reconnecting.compareAndSet(false, true)) return;
        try {
            HcFramedClient next = HcFramedClient.connect(this::onNotification, this::onDisconnect);
            this.client = next;
            this.serverVersion = next.getServerVersion();
            this.connected = true;
            this.lastError = "";

            // Subscribe to live events + herdr-app document
            JsonObject subParams = new JsonObject();
            JsonArray docs = new JsonArray();
            docs.add("herdr-app");
            subParams.add("docs", docs);
            next.call("events.subscribe", subParams).whenComplete((res, err) -> {
                if (res != null) applySubscribeSnapshot(res);
            });

            // Also fetch initial terminal list & herdr-app doc explicitly
            refreshNow();
            notifyStateChanged();
        } catch (Throwable t) {
            this.connected = false;
            this.lastError = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
            notifyStateChanged();
        } finally {
            reconnecting.set(false);
        }
    }

    public void refreshNow() {
        HcFramedClient c = this.client;
        if (c == null || c.isClosed()) {
            ensureConnected();
            return;
        }
        c.call("terminal.list", new JsonObject()).whenComplete((res, err) -> {
            if (err != null || res == null) return;
            if (res.has("terminals") && res.get("terminals").isJsonArray()) {
                Set<String> seen = new HashSet<>();
                for (JsonElement el : res.getAsJsonArray("terminals")) {
                    if (!el.isJsonObject()) continue;
                    TerminalInfo info = parseTerminal(el.getAsJsonObject());
                    if (info != null) {
                        seen.add(info.address());
                        upsertTerminal(info, false);
                    }
                }
                terminals.keySet().removeIf(k -> !seen.contains(k));
                notifyStateChanged();
            }
        });
        JsonObject docParams = new JsonObject();
        docParams.addProperty("name", "herdr-app");
        c.call("doc.get", docParams).whenComplete((res, err) -> {
            if (res != null && res.has("value") && res.get("value").isJsonObject()) {
                parseHerdrAppDoc(res.getAsJsonObject("value"));
                notifyStateChanged();
            }
        });
    }

    private void onDisconnect(Throwable cause) {
        this.connected = false;
        this.attachedChannel = -1;
        for (MonitorStream ms : monitorStreams.values()) {
            ms.channel = -1;
            ms.attaching = false;
        }
        this.lastError = cause != null && cause.getMessage() != null ? cause.getMessage() : "disconnected";
        notifyStateChanged();
    }

    private void onNotification(String method, JsonObject params) {
        if (!"event".equals(method)) return;
        String kind = str(params, "kind", "");
        if ("doc".equals(kind)) {
            if ("herdr-app".equals(str(params, "name", "")) && params.has("value") && params.get("value").isJsonObject()) {
                parseHerdrAppDoc(params.getAsJsonObject("value"));
                notifyStateChanged();
            }
            return;
        }
        if ("removed".equals(kind)) {
            String addr = str(params, "terminal", "");
            if (!addr.isEmpty()) {
                terminals.remove(addr);
                lastStates.remove(addr);
                if (addr.equals(attachedAddress)) {
                    attachedAddress = null;
                    attachedChannel = -1;
                }
                notifyStateChanged();
            }
            return;
        }
        if (params.has("terminal") && params.get("terminal").isJsonObject()) {
            TerminalInfo info = parseTerminal(params.getAsJsonObject("terminal"));
            if (info != null) {
                upsertTerminal(info, true);
                notifyStateChanged();
            }
        }
        if (params.has("doc") && params.get("doc").isJsonObject()) {
            JsonObject doc = params.getAsJsonObject("doc");
            if ("herdr-app".equals(str(doc, "name", "")) && doc.has("value") && doc.get("value").isJsonObject()) {
                parseHerdrAppDoc(doc.getAsJsonObject("value"));
                notifyStateChanged();
            }
        }
    }

    private void applySubscribeSnapshot(JsonObject res) {
        if (res.has("terminals") && res.get("terminals").isJsonArray()) {
            for (JsonElement el : res.getAsJsonArray("terminals")) {
                if (el.isJsonObject()) {
                    TerminalInfo info = parseTerminal(el.getAsJsonObject());
                    if (info != null) upsertTerminal(info, false);
                }
            }
        }
        if (res.has("docs") && res.get("docs").isJsonArray()) {
            for (JsonElement el : res.getAsJsonArray("docs")) {
                if (el.isJsonObject()) {
                    JsonObject doc = el.getAsJsonObject();
                    if ("herdr-app".equals(str(doc, "name", "")) && doc.has("value") && doc.get("value").isJsonObject()) {
                        parseHerdrAppDoc(doc.getAsJsonObject("value"));
                    }
                }
            }
        }
        notifyStateChanged();
    }

    private void upsertTerminal(TerminalInfo info, boolean allowNotify) {
        AgentState prev = lastStates.put(info.address(), info.agentState());
        terminals.put(info.address(), info);
        if (allowNotify && prev != null && prev != info.agentState()) {
            if (info.agentState() == AgentState.BLOCKED || info.agentState() == AgentState.DONE) {
                Consumer<StatusNotification> listener = this.notificationListener;
                if (listener != null) {
                    listener.accept(new StatusNotification(info, prev, info.agentState()));
                }
            }
        }
    }

    private void parseHerdrAppDoc(JsonObject val) {
        if (!val.has("spaces") || !val.get("spaces").isJsonArray()) return;
        List<SpaceInfo> parsedSpaces = new ArrayList<>();
        Map<String, TabInfo> parsedTabs = new HashMap<>();
        for (JsonElement el : val.getAsJsonArray("spaces")) {
            if (!el.isJsonObject()) continue;
            JsonObject so = el.getAsJsonObject();
            String id = str(so, "id", "");
            String name = str(so, "name", "");
            String folder = str(so, "folder", "");
            List<String> tabIds = new ArrayList<>();
            if (so.has("tabs") && so.get("tabs").isJsonArray()) {
                for (JsonElement te : so.getAsJsonArray("tabs")) {
                    if (!te.isJsonObject()) continue;
                    JsonObject to = te.getAsJsonObject();
                    String tid = str(to, "id", "");
                    String tname = str(to, "name", "");
                    if (!tid.isEmpty()) {
                        tabIds.add(tid);
                        parsedTabs.put(tid, new TabInfo(tid, tname, id));
                    }
                }
            }
            if (!id.isEmpty()) {
                parsedSpaces.add(new SpaceInfo(id, name, folder, tabIds));
            }
        }
        this.spaces = parsedSpaces;
        this.tabs = parsedTabs;
    }

    private static TerminalInfo parseTerminal(JsonObject o) {
        String addr = str(o, "address", "");
        if (addr.isEmpty()) return null;
        String name = str(o, "name", null);
        String title = str(o, "title", "");
        String cwd = str(o, "cwd", "");
        String fgCwd = "";
        if (o.has("foreground") && o.get("foreground").isJsonObject()) {
            fgCwd = str(o.getAsJsonObject("foreground"), "cwd", "");
        }
        String state = str(o, "state", "live");
        AgentState agentState = AgentState.UNKNOWN;
        String agentApp = "";
        String agentMsg = "";
        if (o.has("status") && o.get("status").isJsonObject()) {
            JsonObject st = o.getAsJsonObject("status");
            agentState = AgentState.parse(str(st, "state", ""));
            agentApp = str(st, "app", "");
            agentMsg = str(st, "msg", "");
        }
        int cols = o.has("cols") && !o.get("cols").isJsonNull() ? o.get("cols").getAsInt() : DEFAULT_COLS;
        int rows = o.has("rows") && !o.get("rows").isJsonNull() ? o.get("rows").getAsInt() : DEFAULT_ROWS;
        String spaceId = "";
        String tabId = "";
        String where = "";
        if (o.has("labels") && o.get("labels").isJsonObject()) {
            JsonObject lb = o.getAsJsonObject("labels");
            spaceId = str(lb, "herdr.space", "");
            tabId = str(lb, "herdr.tab", "");
            where = str(lb, "where", "");
        }
        Integer exitCode = o.has("exit_code") && !o.get("exit_code").isJsonNull() ? o.get("exit_code").getAsInt() : null;
        long statusMs = o.has("status_ms") && !o.get("status_ms").isJsonNull() ? o.get("status_ms").getAsLong() : 0L;
        long createdMs = o.has("created_ms") && !o.get("created_ms").isJsonNull() ? o.get("created_ms").getAsLong() : 0L;
        return new TerminalInfo(addr, name, title, cwd, fgCwd, state, agentState, agentApp, agentMsg, cols, rows, spaceId, tabId, where, exitCode, statusMs, createdMs);
    }

    public CompletableFuture<Boolean> attach(String address, int cols, int rows) {
        HcFramedClient c = this.client;
        if (c == null || c.isClosed() || address == null || address.isBlank()) {
            return CompletableFuture.completedFuture(false);
        }
        if (address.equals(attachedAddress) && attachedChannel >= 0) {
            resize(cols, rows);
            return CompletableFuture.completedFuture(true);
        }
        detach();

        int safeCols = Math.max(20, cols);
        int safeRows = Math.max(6, rows);
        TerminalEmulator nextEmu = new TerminalEmulator(safeCols, safeRows, this::sendAutoInputQuiet);
        this.emulator = nextEmu;
        this.attachedAddress = address;

        JsonObject params = new JsonObject();
        params.addProperty("terminal", address);
        params.addProperty("cols", safeCols);
        params.addProperty("rows", safeRows);
        params.addProperty("history", 200);
        params.addProperty("observe", false);
        params.addProperty("resize_notifications", true);

        final java.util.concurrent.atomic.AtomicInteger channelRef = new java.util.concurrent.atomic.AtomicInteger(-1);
        HcFramedClient.StreamHandler handler = new HcFramedClient.StreamHandler() {
            @Override
            public void onData(byte[] data) {
                if (address.equals(attachedAddress)) {
                    nextEmu.feed(data, 0, data.length);
                }
            }

            @Override
            public void onResize(int newCols, int newRows) {
                if (address.equals(attachedAddress)) {
                    nextEmu.resize(newCols, newRows);
                }
            }

            @Override
            public void onClose() {
                int ch = channelRef.get();
                if (ch >= 0 && ch == attachedChannel) {
                    attachedChannel = -1;
                    notifyStateChanged();
                }
            }
        };

        return c.callAndAttach(params, handler).thenApply(res -> {
            if (!res.has("channel")) return false;
            int ch = res.get("channel").getAsInt();
            channelRef.set(ch);
            if (!address.equals(this.attachedAddress)) {
                c.unregisterStream(ch);
                try { c.sendCloseChannel(ch); } catch (IOException ignored) {}
                return false;
            }
            this.attachedChannel = ch;
            try {
                c.sendFocus(ch, true);
            } catch (IOException ignored) {}
            notifyStateChanged();
            return true;
        }).exceptionally(err -> {
            nextEmu.feedText("\r\n\u001b[31m[mcade] Failed to attach to " + address + ": " + err.getMessage() + "\u001b[0m\r\n");
            // Fallback: fetch static screen text via terminal.read
            readLines(address, 100).thenAccept(text -> {
                if (text != null && !text.isEmpty() && address.equals(this.attachedAddress)) {
                    nextEmu.feedText(text.replace("\n", "\r\n"));
                }
            });
            return false;
        });
    }

    public void detach() {
        int ch = this.attachedChannel;
        this.attachedChannel = -1;
        this.attachedAddress = null;
        HcFramedClient c = this.client;
        if (c != null && !c.isClosed() && ch >= 0) {
            c.unregisterStream(ch);
            try { c.sendCloseChannel(ch); } catch (IOException ignored) {}
        }
    }

    public void sendInput(byte[] data) {
        if (data == null || data.length == 0) return;
        HcFramedClient c = this.client;
        int ch = this.attachedChannel;
        if (c == null || c.isClosed() || ch < 0) return;
        try {
            emulator.resetScroll();
            c.sendStreamData(ch, data);
        } catch (IOException ignored) {}
    }

    private void sendAutoInputQuiet(byte[] data) {
        HcFramedClient c = this.client;
        int ch = this.attachedChannel;
        if (c == null || c.isClosed() || ch < 0) return;
        try {
            c.sendAutoInput(ch, data);
        } catch (IOException ignored) {}
    }

    public void resize(int cols, int rows) {
        int safeCols = Math.max(20, cols);
        int safeRows = Math.max(6, rows);
        emulator.resize(safeCols, safeRows);
        HcFramedClient c = this.client;
        int ch = this.attachedChannel;
        if (c != null && !c.isClosed() && ch >= 0) {
            try {
                c.sendResize(ch, safeCols, safeRows);
            } catch (IOException ignored) {}
        }
    }

    public CompletableFuture<TerminalInfo> runTerminal(List<String> argv, String cwd, String name, int cols, int rows) {
        HcFramedClient c = this.client;
        if (c == null || c.isClosed()) {
            return CompletableFuture.failedFuture(new IOException("hc not connected"));
        }
        JsonObject p = new JsonObject();
        JsonArray arr = new JsonArray();
        for (String a : argv) arr.add(a);
        p.add("argv", arr);
        if (cwd != null && !cwd.isBlank()) p.addProperty("cwd", cwd);
        if (name != null && !name.isBlank()) p.addProperty("name", name);
        p.addProperty("outlive_parent", true);
        JsonObject sz = new JsonObject();
        sz.addProperty("cols", Math.max(20, cols));
        sz.addProperty("rows", Math.max(6, rows));
        p.add("size", sz);
        return c.call("terminal.run", p).thenApply(res -> {
            TerminalInfo info = parseTerminal(res);
            if (info != null) {
                upsertTerminal(info, false);
                notifyStateChanged();
            }
            return info;
        });
    }

    public CompletableFuture<Void> sendText(String address, String text) {
        HcFramedClient c = this.client;
        if (c == null || c.isClosed()) return CompletableFuture.failedFuture(new IOException("hc not connected"));
        JsonObject p = new JsonObject();
        p.addProperty("terminal", address);
        p.addProperty("text", text);
        return c.call("terminal.send", p).thenAccept(ignored -> {});
    }

    public CompletableFuture<Void> sendKeys(String address, List<String> keys) {
        HcFramedClient c = this.client;
        if (c == null || c.isClosed()) return CompletableFuture.failedFuture(new IOException("hc not connected"));
        JsonObject p = new JsonObject();
        p.addProperty("terminal", address);
        JsonArray arr = new JsonArray();
        for (String k : keys) arr.add(k);
        p.add("keys", arr);
        return c.call("terminal.keys", p).thenAccept(ignored -> {});
    }

    public CompletableFuture<Void> interrupt(String address) {
        HcFramedClient c = this.client;
        if (c == null || c.isClosed()) return CompletableFuture.failedFuture(new IOException("hc not connected"));
        JsonObject p = new JsonObject();
        p.addProperty("terminal", address);
        return c.call("terminal.interrupt", p).thenAccept(ignored -> {});
    }

    public CompletableFuture<Void> kill(String address) {
        HcFramedClient c = this.client;
        if (c == null || c.isClosed()) return CompletableFuture.failedFuture(new IOException("hc not connected"));
        JsonObject p = new JsonObject();
        p.addProperty("terminal", address);
        return c.call("terminal.kill", p).thenAccept(ignored -> refreshNow());
    }

    public CompletableFuture<String> readLines(String address, int lines) {
        HcFramedClient c = this.client;
        if (c == null || c.isClosed()) return CompletableFuture.failedFuture(new IOException("hc not connected"));
        JsonObject p = new JsonObject();
        p.addProperty("terminal", address);
        p.addProperty("lines", Math.max(0, lines));
        return c.call("terminal.read", p).thenApply(res -> str(res, "text", ""));
    }

    private void notifyStateChanged() {
        Runnable r = this.stateChangeListener;
        if (r != null) r.run();
    }

    private static String str(JsonObject o, String key, String def) {
        if (!o.has(key) || o.get(key).isJsonNull()) return def;
        JsonElement el = o.get(key);
        return el.isJsonPrimitive() ? el.getAsString() : def;
    }
}
