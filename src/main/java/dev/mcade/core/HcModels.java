package dev.mcade.core;

import java.util.List;

public final class HcModels {
    private HcModels() {}

    public enum AgentState {
        WORKING,
        BLOCKED,
        DONE,
        IDLE,
        UNKNOWN;

        public static AgentState parse(String raw) {
            if (raw == null || raw.isBlank()) return UNKNOWN;
            return switch (raw.toLowerCase()) {
                case "working" -> WORKING;
                case "blocked" -> BLOCKED;
                case "done" -> DONE;
                case "idle" -> IDLE;
                default -> UNKNOWN;
            };
        }

        public String label() {
            return switch (this) {
                case WORKING -> "WORK";
                case BLOCKED -> "BLKD";
                case DONE -> "DONE";
                case IDLE -> "IDLE";
                case UNKNOWN -> "LIVE";
            };
        }
    }

    public record TerminalInfo(
            String address,
            String name,
            String title,
            String cwd,
            String foregroundCwd,
            String state,
            AgentState agentState,
            String agentApp,
            String agentMsg,
            int cols,
            int rows,
            String spaceId,
            String tabId,
            String where,
            Integer exitCode,
            long statusMs,
            long createdMs
    ) {
        public boolean isLive() {
            return "live".equalsIgnoreCase(state);
        }

        public String topic() {
            if (title != null && !title.isBlank()) {
                String cleaned = title.replaceFirst("^[\\p{So}\\p{Sk}⠋⠙⠹⠸⠼⠴⠦⠧⠇⠏●◐·•\\s]+", "").trim();
                if (!cleaned.isEmpty()) return cleaned;
            }
            return "";
        }

        public String displayName() {
            if (name != null && !name.isBlank()) return name;
            String tp = topic();
            if (!tp.isEmpty()) return tp;
            if (where != null && !where.isBlank()) return where;
            if (agentApp != null && !agentApp.isBlank()) return agentApp + " (" + address + ")";
            return address;
        }

        public String shortLabel() {
            if (name != null && !name.isBlank()) return name;
            String tp = topic();
            if (!tp.isEmpty()) return tp;
            String folder = shortFolder();
            return folder.isEmpty() ? address : folder;
        }

        public String shortFolder() {
            String path = (foregroundCwd != null && !foregroundCwd.isBlank()) ? foregroundCwd : cwd;
            if (path == null || path.isBlank()) return "";
            String cleaned = path.endsWith("/") && path.length() > 1 ? path.substring(0, path.length() - 1) : path;
            int idx = cleaned.lastIndexOf('/');
            return idx >= 0 ? cleaned.substring(idx + 1) : cleaned;
        }

        public String effectiveCwd() {
            return (foregroundCwd != null && !foregroundCwd.isBlank()) ? foregroundCwd : (cwd != null ? cwd : "");
        }
    }

    public record SpaceInfo(
            String id,
            String name,
            String folder,
            List<String> tabIds
    ) {
        public String displayName() {
            if (name != null && !name.isBlank()) return name;
            if (folder != null && !folder.isBlank()) {
                String cleaned = folder.endsWith("/") && folder.length() > 1 ? folder.substring(0, folder.length() - 1) : folder;
                int idx = cleaned.lastIndexOf('/');
                return idx >= 0 ? cleaned.substring(idx + 1) : cleaned;
            }
            return id;
        }
    }

    public record TabInfo(
            String id,
            String name,
            String spaceId
    ) {}

    public record StatusNotification(
            TerminalInfo terminal,
            AgentState previous,
            AgentState current
    ) {}
}
