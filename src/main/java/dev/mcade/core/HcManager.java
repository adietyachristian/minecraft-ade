package dev.mcade.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.mcade.core.HcModels.AgentState;
import dev.mcade.core.HcModels.RecentWorkspace;
import dev.mcade.core.HcModels.SpaceInfo;
import dev.mcade.core.HcModels.StatusNotification;
import dev.mcade.core.HcModels.TabInfo;
import dev.mcade.core.HcModels.TerminalInfo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * High-level stateful manager around {@link HcFramedClient}.
 * Tracks terminals, Herdr spaces/tabs (with accurate resolved names, settled flags, and seen/turn sync),
 * sub-agent hierarchy, working durations, recent workspaces, primary + split secondary streams,
 * and background 3D monitor streams.
 */
public final class HcManager {
    private static final int DEFAULT_COLS = 100;
    private static final int DEFAULT_ROWS = 30;
    private static final int MONITOR_COLS = 88;
    private static final int MONITOR_ROWS = 26;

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
    private final ConcurrentHashMap<String, Long> workingSinceMap = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, MonitorStream> monitorStreams = new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<SpaceInfo> customSpaces = new CopyOnWriteArrayList<>();

    private volatile List<SpaceInfo> rawSpaces = List.of();
    private volatile Map<String, TabInfo> tabs = Map.of();
    private volatile Set<String> settledTabIds = Set.of();
    private volatile List<RecentWorkspace> recentWorkspaces = List.of();

    private volatile HcFramedClient client;
    private volatile boolean connected = false;
    private volatile String lastError = "";
    private volatile String serverVersion = "";

    // Primary interactive pane
    private volatile int attachedChannel = -1;
    private volatile String attachedAddress = null;
    private volatile TerminalEmulator emulator = new TerminalEmulator(DEFAULT_COLS, DEFAULT_ROWS, this::sendAutoInputQuiet);

    // Secondary interactive pane (for split view)
    private volatile int secondaryChannel = -1;
    private volatile String secondaryAddress = null;
    private volatile TerminalEmulator secondaryEmulator = new TerminalEmulator(60, DEFAULT_ROWS, this::sendSecondaryAutoInputQuiet);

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
        loadHerdrViewMetadata();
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

    public String getSecondaryAddress() {
        return secondaryAddress;
    }

    public TerminalEmulator getEmulator() {
        return emulator;
    }

    public TerminalEmulator getSecondaryEmulator() {
        return secondaryEmulator;
    }

    /**
     * Returns the best live {@link TerminalEmulator} for a 3D monitor showing {@code address}.
     */
    public TerminalEmulator getEmulatorFor(String address) {
        if (address == null || address.isBlank()) return null;
        if (address.equals(this.attachedAddress)) return this.emulator;
        if (address.equals(this.secondaryAddress)) return this.secondaryEmulator;
        MonitorStream ms = monitorStreams.get(address);
        return ms != null ? ms.emulator : null;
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
            case ERROR -> 1;
            case WORKING -> 2;
            case DONE -> 3;
            case IDLE -> 4;
            case UNKNOWN -> 5;
        };
    }

    public TerminalInfo getTerminal(String address) {
        return address == null ? null : terminals.get(address);
    }

    public List<RecentWorkspace> getRecentWorkspaces() {
        if (!recentWorkspaces.isEmpty()) return recentWorkspaces;
        // Fallback: derive unique folders from known terminals
        LinkedHashMap<String, RecentWorkspace> seen = new LinkedHashMap<>();
        for (TerminalInfo t : getTerminals()) {
            String f = t.effectiveCwd();
            if (!f.isBlank() && !seen.containsKey(f)) {
                seen.put(f, new RecentWorkspace(t.shortFolder(), f));
            }
        }
        return new ArrayList<>(seen.values());
    }

    /**
     * Resolves spaces using Herdr's own naming rule:
     * explicit space name -> terminal `where` prefix before " / " -> terminal folder -> space folder -> id.
     */
    public List<SpaceInfo> getSpaces() {
        List<SpaceInfo> combined = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (SpaceInfo sp : rawSpaces) {
            String resolvedName = resolveSpaceName(sp);
            combined.add(new SpaceInfo(sp.id(), resolvedName, sp.folder(), sp.tabIds()));
            ids.add(sp.id());
        }
        for (SpaceInfo sp : customSpaces) {
            if (!ids.contains(sp.id())) {
                combined.add(sp);
                ids.add(sp.id());
            }
        }
        return combined;
    }

    public String resolveSpaceName(SpaceInfo sp) {
        if (sp.name() != null && !sp.name().isBlank()) return sp.name();
        // Look at live terminals assigned to this space for the real `where` label prefix (matches herdr-app ls!)
        for (TerminalInfo t : terminals.values()) {
            if (sp.id().equals(t.spaceId())) {
                String w = t.whereSpaceName();
                if (!w.isBlank()) return w;
            }
        }
        for (TerminalInfo t : terminals.values()) {
            if (sp.id().equals(t.spaceId())) {
                String f = t.shortFolder();
                if (!f.isBlank()) return f;
            }
        }
        return sp.displayName();
    }

    public SpaceInfo findSpace(String spaceId) {
        if (spaceId == null || spaceId.isBlank()) return null;
        for (SpaceInfo sp : getSpaces()) {
            if (sp.id().equals(spaceId)) return sp;
        }
        return null;
    }

    public SpaceInfo createSpace(String name, String folder) {
        String id = "mc-" + UUID.randomUUID().toString().substring(0, 8);
        SpaceInfo sp = new SpaceInfo(id, name, folder == null ? "" : folder, List.of());
        customSpaces.add(sp);
        notifyStateChanged();
        return sp;
    }

    public TabInfo getTab(String tabId) {
        return tabId == null ? null : tabs.get(tabId);
    }

    public boolean isSettled(TerminalInfo t) {
        if (t == null || t.tabId().isEmpty()) return false;
        if (t.agentState() == AgentState.BLOCKED || t.agentState() == AgentState.ERROR || t.agentState() == AgentState.WORKING) {
            return false; // active/urgent tabs auto-surface just like Herdr
        }
        TabInfo tab = tabs.get(t.tabId());
        return (tab != null && tab.settled()) || settledTabIds.contains(t.tabId());
    }

    public int countByState(AgentState state) {
        int n = 0;
        for (TerminalInfo t : terminals.values()) {
            if (t.isLive() && t.agentState() == state) n++;
        }
        return n;
    }

    public String findNextUrgent(String current) {
        List<TerminalInfo> list = getTerminals().stream()
                .filter(t -> t.isLive() && (t.agentState() == AgentState.BLOCKED || t.agentState() == AgentState.ERROR))
                .toList();
        if (list.isEmpty()) return null;
        int idx = -1;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).address().equals(current)) {
                idx = i;
                break;
            }
        }
        return list.get((idx + 1) % list.size()).address();
    }

    public String cycleTerminal(List<TerminalInfo> visible, String current, int delta) {
        List<TerminalInfo> live = visible.stream().filter(TerminalInfo::isLive).toList();
        if (live.isEmpty()) return null;
        int idx = 0;
        for (int i = 0; i < live.size(); i++) {
            if (live.get(i).address().equals(current)) {
                idx = i;
                break;
            }
        }
        int next = (idx + delta) % live.size();
        if (next < 0) next += live.size();
        return live.get(next).address();
    }

    /**
     * Marks a DONE terminal as seen in herdr-core (sets label {@code herdr.seen = turn})
     * so both MCADE and Herdr desktop app agree that it is now IDLE.
     */
    public void markSeen(String address) {
        TerminalInfo t = getTerminal(address);
        HcFramedClient c = this.client;
        if (t == null || c == null || c.isClosed()) return;
        if (t.turn() <= 0 || t.seenTurn() >= t.turn()) return;
        if (t.agentState() != AgentState.DONE) return;

        // Optimistically update local record
        TerminalInfo updated = new TerminalInfo(
                t.address(), t.name(), t.title(), t.cwd(), t.foregroundCwd(),
                t.state(), AgentState.IDLE, t.agentApp(), t.agentMsg(),
                t.cols(), t.rows(), t.spaceId(), t.tabId(), t.where(), t.parent(),
                t.turn(), t.turn(), t.exitCode(), t.statusMs(), 0L, t.createdMs()
        );
        terminals.put(address, updated);
        lastStates.put(address, AgentState.IDLE);
        notifyStateChanged();

        JsonObject p = new JsonObject();
        p.addProperty("terminal", address);
        JsonObject labels = new JsonObject();
        labels.addProperty("herdr.seen", String.valueOf(t.turn()));
        p.add("labels", labels);
        c.call("terminal.label", p);
    }

    public void syncMonitorStreams(Set<String> wantedAddresses) {
        Set<String> wanted = wantedAddresses == null ? Set.of() : wantedAddresses;
        HcFramedClient c = this.client;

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
            if (addr == null || addr.isBlank() || addr.equals(this.attachedAddress) || addr.equals(this.secondaryAddress)) continue;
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

    private void ensureConnected() {
        if (isConnected()) return;
        if (!reconnecting.compareAndSet(false, true)) return;
        try {
            HcFramedClient next = HcFramedClient.connect(this::onNotification, this::onDisconnect);
            this.client = next;
            this.serverVersion = next.getServerVersion();
            this.connected = true;
            this.lastError = "";

            JsonObject subParams = new JsonObject();
            JsonArray docs = new JsonArray();
            docs.add("herdr-app");
            subParams.add("docs", docs);
            next.call("events.subscribe", subParams).whenComplete((res, err) -> {
                if (res != null) applySubscribeSnapshot(res);
            });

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
        loadHerdrViewMetadata();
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

    /**
     * Reads optional local Herdr UI metadata (`~/.config/herdr-app/shared.json` & `view.json`)
     * for recent workspaces and settled tabs. Safe no-op when absent.
     */
    private void loadHerdrViewMetadata() {
        String home = System.getProperty("user.home", "");
        if (home.isBlank()) return;
        Path appDir = Path.of(home, ".config", "herdr-app");
        try {
            Path viewFile = appDir.resolve("view.json");
            if (Files.exists(viewFile)) {
                JsonObject obj = JsonParser.parseString(Files.readString(viewFile, StandardCharsets.UTF_8)).getAsJsonObject();
                Set<String> settled = new HashSet<>();
                if (obj.has("settled") && obj.get("settled").isJsonObject()) {
                    for (Map.Entry<String, JsonElement> e : obj.getAsJsonObject("settled").entrySet()) {
                        settled.add(e.getKey());
                    }
                }
                this.settledTabIds = settled;
            }
        } catch (Exception ignored) {}

        try {
            Path sharedFile = appDir.resolve("shared.json");
            if (Files.exists(sharedFile)) {
                JsonObject obj = JsonParser.parseString(Files.readString(sharedFile, StandardCharsets.UTF_8)).getAsJsonObject();
                List<RecentWorkspace> recents = new ArrayList<>();
                if (obj.has("recent") && obj.get("recent").isJsonArray()) {
                    for (JsonElement el : obj.getAsJsonArray("recent")) {
                        if (!el.isJsonObject()) continue;
                        JsonObject ro = el.getAsJsonObject();
                        String n = str(ro, "name", "");
                        String f = str(ro, "folder", "");
                        if (!f.isBlank()) recents.add(new RecentWorkspace(n, f));
                    }
                }
                this.recentWorkspaces = recents;
            }
        } catch (Exception ignored) {}
    }

    private void onDisconnect(Throwable cause) {
        this.connected = false;
        this.attachedChannel = -1;
        this.secondaryChannel = -1;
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
                workingSinceMap.remove(addr);
                if (addr.equals(attachedAddress)) {
                    attachedAddress = null;
                    attachedChannel = -1;
                }
                if (addr.equals(secondaryAddress)) {
                    secondaryAddress = null;
                    secondaryChannel = -1;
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
            if (info.agentState() == AgentState.BLOCKED
                    || info.agentState() == AgentState.ERROR
                    || info.agentState() == AgentState.DONE) {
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
                    boolean settled = to.has("settled") && !to.get("settled").isJsonNull() && to.get("settled").getAsBoolean();
                    if (!tid.isEmpty()) {
                        tabIds.add(tid);
                        parsedTabs.put(tid, new TabInfo(tid, tname, id, settled));
                    }
                }
            }
            if (!id.isEmpty()) {
                parsedSpaces.add(new SpaceInfo(id, name, folder, tabIds));
            }
        }
        this.rawSpaces = parsedSpaces;
        this.tabs = parsedTabs;
    }

    private TerminalInfo parseTerminal(JsonObject o) {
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
        AgentState rawState = AgentState.UNKNOWN;
        String agentApp = "";
        String agentMsg = "";
        if (o.has("status") && o.get("status").isJsonObject()) {
            JsonObject st = o.getAsJsonObject("status");
            rawState = AgentState.parse(str(st, "state", ""));
            agentApp = str(st, "app", "");
            agentMsg = str(st, "msg", "");
        }
        long turn = longVal(o, "turn", 0L);
        long seenTurn = 0L;
        String spaceId = "";
        String tabId = "";
        String where = "";
        if (o.has("labels") && o.get("labels").isJsonObject()) {
            JsonObject lb = o.getAsJsonObject("labels");
            spaceId = str(lb, "herdr.space", "");
            tabId = str(lb, "herdr.tab", "");
            where = str(lb, "where", "");
            String seenStr = str(lb, "herdr.seen", "");
            if (!seenStr.isBlank()) {
                try { seenTurn = Long.parseLong(seenStr.trim()); } catch (NumberFormatException ignored) {}
            }
        }
        // Sync DONE vs IDLE exactly with Herdr: seen DONE turns display as IDLE
        AgentState effectiveState = (rawState == AgentState.DONE && turn > 0 && seenTurn >= turn)
                ? AgentState.IDLE
                : rawState;

        long statusMs = longVal(o, "status_ms", 0L);
        long workingSinceMs = 0L;
        if (effectiveState == AgentState.WORKING) {
            Long prev = workingSinceMap.get(addr);
            if (prev != null && prev > 0) {
                workingSinceMs = prev;
            } else {
                workingSinceMs = statusMs > 0 ? statusMs : System.currentTimeMillis();
                workingSinceMap.put(addr, workingSinceMs);
            }
        } else {
            workingSinceMap.remove(addr);
        }

        String parent = str(o, "parent", "");
        int cols = o.has("cols") && !o.get("cols").isJsonNull() ? o.get("cols").getAsInt() : DEFAULT_COLS;
        int rows = o.has("rows") && !o.get("rows").isJsonNull() ? o.get("rows").getAsInt() : DEFAULT_ROWS;
        Integer exitCode = o.has("exit_code") && !o.get("exit_code").isJsonNull() ? o.get("exit_code").getAsInt() : null;
        long createdMs = longVal(o, "created_ms", 0L);
        return new TerminalInfo(
                addr, name, title, cwd, fgCwd, state, effectiveState,
                agentApp, agentMsg, cols, rows, spaceId, tabId, where,
                parent, turn, seenTurn, exitCode, statusMs, workingSinceMs, createdMs
        );
    }

    public CompletableFuture<Boolean> attach(String address, int cols, int rows) {
        return attachSlot(address, cols, rows, true);
    }

    public CompletableFuture<Boolean> attachSecondary(String address, int cols, int rows) {
        return attachSlot(address, cols, rows, false);
    }

    private CompletableFuture<Boolean> attachSlot(String address, int cols, int rows, boolean primary) {
        HcFramedClient c = this.client;
        if (c == null || c.isClosed() || address == null || address.isBlank()) {
            return CompletableFuture.completedFuture(false);
        }
        String curAddr = primary ? attachedAddress : secondaryAddress;
        int curCh = primary ? attachedChannel : secondaryChannel;
        if (address.equals(curAddr) && curCh >= 0) {
            if (primary) resize(cols, rows);
            else resizeSecondary(cols, rows);
            return CompletableFuture.completedFuture(true);
        }
        if (primary) detach();
        else detachSecondary();

        int safeCols = Math.max(20, cols);
        int safeRows = Math.max(6, rows);
        TerminalEmulator nextEmu = new TerminalEmulator(
                safeCols, safeRows,
                primary ? this::sendAutoInputQuiet : this::sendSecondaryAutoInputQuiet
        );
        if (primary) {
            this.emulator = nextEmu;
            this.attachedAddress = address;
        } else {
            this.secondaryEmulator = nextEmu;
            this.secondaryAddress = address;
        }

        JsonObject params = new JsonObject();
        params.addProperty("terminal", address);
        params.addProperty("cols", safeCols);
        params.addProperty("rows", safeRows);
        params.addProperty("history", 200);
        params.addProperty("observe", false);
        params.addProperty("resize_notifications", true);

        final AtomicInteger channelRef = new AtomicInteger(-1);
        HcFramedClient.StreamHandler handler = new HcFramedClient.StreamHandler() {
            @Override
            public void onData(byte[] data) {
                String activeAddr = primary ? attachedAddress : secondaryAddress;
                if (address.equals(activeAddr)) {
                    nextEmu.feed(data, 0, data.length);
                }
            }

            @Override
            public void onResize(int newCols, int newRows) {
                String activeAddr = primary ? attachedAddress : secondaryAddress;
                if (address.equals(activeAddr)) {
                    nextEmu.resize(newCols, newRows);
                }
            }

            @Override
            public void onClose() {
                int ch = channelRef.get();
                if (primary && ch >= 0 && ch == attachedChannel) {
                    attachedChannel = -1;
                    notifyStateChanged();
                } else if (!primary && ch >= 0 && ch == secondaryChannel) {
                    secondaryChannel = -1;
                    notifyStateChanged();
                }
            }
        };

        return c.callAndAttach(params, handler).thenApply(res -> {
            if (!res.has("channel")) return false;
            int ch = res.get("channel").getAsInt();
            channelRef.set(ch);
            String activeAddr = primary ? attachedAddress : secondaryAddress;
            if (!address.equals(activeAddr)) {
                c.unregisterStream(ch);
                try { c.sendCloseChannel(ch); } catch (IOException ignored) {}
                return false;
            }
            if (primary) this.attachedChannel = ch;
            else this.secondaryChannel = ch;
            try { c.sendFocus(ch, true); } catch (IOException ignored) {}
            notifyStateChanged();
            return true;
        }).exceptionally(err -> {
            nextEmu.feedText("\r\n\u001b[31m[mcade] Failed to attach to " + address + ": " + err.getMessage() + "\u001b[0m\r\n");
            readLines(address, 100).thenAccept(text -> {
                String activeAddr = primary ? attachedAddress : secondaryAddress;
                if (text != null && !text.isEmpty() && address.equals(activeAddr)) {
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
        closeChannelQuiet(ch);
    }

    public void detachSecondary() {
        int ch = this.secondaryChannel;
        this.secondaryChannel = -1;
        this.secondaryAddress = null;
        closeChannelQuiet(ch);
    }

    private void closeChannelQuiet(int ch) {
        HcFramedClient c = this.client;
        if (c != null && !c.isClosed() && ch >= 0) {
            c.unregisterStream(ch);
            try { c.sendCloseChannel(ch); } catch (IOException ignored) {}
        }
    }

    public void sendInput(byte[] data) {
        sendSlotInput(data, true);
    }

    public void sendSecondaryInput(byte[] data) {
        sendSlotInput(data, false);
    }

    private void sendSlotInput(byte[] data, boolean primary) {
        if (data == null || data.length == 0) return;
        HcFramedClient c = this.client;
        int ch = primary ? this.attachedChannel : this.secondaryChannel;
        if (c == null || c.isClosed() || ch < 0) return;
        try {
            (primary ? emulator : secondaryEmulator).resetScroll();
            c.sendStreamData(ch, data);
        } catch (IOException ignored) {}
    }

    private void sendAutoInputQuiet(byte[] data) {
        HcFramedClient c = this.client;
        int ch = this.attachedChannel;
        if (c == null || c.isClosed() || ch < 0) return;
        try { c.sendAutoInput(ch, data); } catch (IOException ignored) {}
    }

    private void sendSecondaryAutoInputQuiet(byte[] data) {
        HcFramedClient c = this.client;
        int ch = this.secondaryChannel;
        if (c == null || c.isClosed() || ch < 0) return;
        try { c.sendAutoInput(ch, data); } catch (IOException ignored) {}
    }

    public void resize(int cols, int rows) {
        resizeSlot(cols, rows, true);
    }

    public void resizeSecondary(int cols, int rows) {
        resizeSlot(cols, rows, false);
    }

    private void resizeSlot(int cols, int rows, boolean primary) {
        int safeCols = Math.max(20, cols);
        int safeRows = Math.max(6, rows);
        (primary ? emulator : secondaryEmulator).resize(safeCols, safeRows);
        HcFramedClient c = this.client;
        int ch = primary ? this.attachedChannel : this.secondaryChannel;
        if (c != null && !c.isClosed() && ch >= 0) {
            try { c.sendResize(ch, safeCols, safeRows); } catch (IOException ignored) {}
        }
    }

    public CompletableFuture<TerminalInfo> runTerminal(List<String> argv, String cwd, String name, int cols, int rows) {
        return runTerminal(argv, cwd, name, cols, rows, Map.of());
    }

    public CompletableFuture<TerminalInfo> runTerminal(List<String> argv, String cwd, String name, int cols, int rows, Map<String, String> labels) {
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
        if (labels != null && !labels.isEmpty()) {
            JsonObject lb = new JsonObject();
            for (Map.Entry<String, String> e : labels.entrySet()) {
                if (e.getValue() != null && !e.getValue().isBlank()) lb.addProperty(e.getKey(), e.getValue());
            }
            if (!lb.isEmpty()) p.add("labels", lb);
        }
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

    private static long longVal(JsonObject o, String key, long def) {
        if (!o.has(key) || o.get(key).isJsonNull()) return def;
        try {
            return o.get(key).getAsLong();
        } catch (Exception e) {
            return def;
        }
    }
}
