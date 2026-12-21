package dev.mcade.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe JSON store for per-server/per-world client-side 3D anchors.
 */
public final class AnchorStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type LIST_TYPE = new TypeToken<List<WorldAnchor>>() {}.getType();

    private final Path file;
    private final CopyOnWriteArrayList<WorldAnchor> anchors = new CopyOnWriteArrayList<>();
    private final AtomicInteger seq = new AtomicInteger(1);

    public AnchorStore(Path file) {
        this.file = file;
    }

    public void load() {
        anchors.clear();
        if (file == null || !Files.exists(file)) return;
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            List<WorldAnchor> loaded = GSON.fromJson(raw, LIST_TYPE);
            if (loaded != null) {
                int maxNum = 0;
                for (WorldAnchor a : loaded) {
                    if (a != null && a.id() != null && a.worldKey() != null && a.terminalAddress() != null && a.kind() != null) {
                        anchors.add(a);
                        if (a.id().startsWith("a")) {
                            try {
                                maxNum = Math.max(maxNum, Integer.parseInt(a.id().substring(1)));
                            } catch (NumberFormatException ignored) {}
                        }
                    }
                }
                seq.set(maxNum + 1);
            }
        } catch (Exception ignored) {
            // Corrupt config shouldn't crash client startup
        }
    }

    public void save() {
        if (file == null) return;
        try {
            Files.createDirectories(file.getParent());
            String json = GSON.toJson(new ArrayList<>(anchors), LIST_TYPE);
            Files.writeString(file, json, StandardCharsets.UTF_8);
        } catch (IOException ignored) {}
    }

    public WorldAnchor add(WorldAnchor.Kind kind, String terminalAddress, String worldKey,
                           double x, double y, double z, float yawDeg, float width, float height) {
        String id = "a" + seq.getAndIncrement();
        WorldAnchor anchor = new WorldAnchor(id, kind, terminalAddress, worldKey, x, y, z, yawDeg, width, height);
        anchors.add(anchor);
        save();
        return anchor;
    }

    public boolean removeById(String id) {
        boolean removed = anchors.removeIf(a -> a.id().equals(id));
        if (removed) save();
        return removed;
    }

    public WorldAnchor updateSize(String id, float width, float height) {
        float w = Math.max(0.8f, Math.min(12.0f, width));
        float h = Math.max(0.6f, Math.min(8.0f, height));
        for (int i = 0; i < anchors.size(); i++) {
            WorldAnchor a = anchors.get(i);
            if (a.id().equals(id)) {
                WorldAnchor updated = new WorldAnchor(
                        a.id(), a.kind(), a.terminalAddress(), a.worldKey(),
                        a.x(), a.y(), a.z(), a.yawDeg(), w, h
                );
                anchors.set(i, updated);
                save();
                return updated;
            }
        }
        return null;
    }

    public WorldAnchor findNearest(String worldKey, double x, double y, double z, double maxDist) {
        double bestDistSq = maxDist * maxDist;
        WorldAnchor best = null;
        for (WorldAnchor a : anchors) {
            if (!a.worldKey().equals(worldKey)) continue;
            double d = a.distSq(x, y, z);
            if (d <= bestDistSq) {
                bestDistSq = d;
                best = a;
            }
        }
        return best;
    }

    public WorldAnchor removeNearest(String worldKey, double x, double y, double z, double maxDist) {
        double bestDistSq = maxDist * maxDist;
        WorldAnchor best = null;
        for (WorldAnchor a : anchors) {
            if (!a.worldKey().equals(worldKey)) continue;
            double d = a.distSq(x, y, z);
            if (d <= bestDistSq) {
                bestDistSq = d;
                best = a;
            }
        }
        if (best != null) {
            anchors.remove(best);
            save();
        }
        return best;
    }

    public int clearWorld(String worldKey) {
        int before = anchors.size();
        anchors.removeIf(a -> a.worldKey().equals(worldKey));
        int removed = before - anchors.size();
        if (removed > 0) save();
        return removed;
    }

    public List<WorldAnchor> listForWorld(String worldKey) {
        if (worldKey == null || worldKey.isEmpty()) return List.of();
        List<WorldAnchor> out = new ArrayList<>();
        for (WorldAnchor a : anchors) {
            if (worldKey.equals(a.worldKey())) out.add(a);
        }
        return out;
    }

    public Set<String> monitorTerminalsForWorld(String worldKey) {
        Set<String> out = new HashSet<>();
        for (WorldAnchor a : anchors) {
            if (worldKey.equals(a.worldKey()) && a.kind() == WorldAnchor.Kind.MONITOR) {
                out.add(a.terminalAddress());
            }
        }
        return out;
    }
}
