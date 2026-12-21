package dev.mcade.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HcModelsTest {

    @Test
    void parsesErrorStateAndLabel() {
        assertEquals(HcModels.AgentState.ERROR, HcModels.AgentState.parse("error"));
        assertEquals("ERR", HcModels.AgentState.ERROR.label());
    }

    @Test
    void extractsWhereSpaceNameAndElapsedAndSubAgent() {
        long now = 10_000_000L;
        HcModels.TerminalInfo working = new HcModels.TerminalInfo(
                "t1", "", "Fix auth", "/proj", "/proj",
                "live", HcModels.AgentState.WORKING, "claude-code", "running tests",
                120, 40, "sp1", "tb1", "otter-backend / Claude Code", "t0",
                5, 3, null, now - 125_000L, now - 184_000L, now - 500_000L
        );
        assertTrue(working.isSubAgent());
        assertEquals("otter-backend", working.whereSpaceName());
        assertEquals("3m04s", working.elapsedLabel(now));

        HcModels.TerminalInfo idle = new HcModels.TerminalInfo(
                "t2", "", "Idle task", "/proj", "/proj",
                "live", HcModels.AgentState.IDLE, "claude-code", "",
                120, 40, "sp1", "tb1", "projects / 1", "",
                10, 10, null, now - 5_000L, 0L, now - 10_000L
        );
        assertFalse(idle.isSubAgent());
        assertEquals("projects", idle.whereSpaceName());
        assertEquals("", idle.elapsedLabel(now));
    }

    @Test
    void recentWorkspaceFallbackName() {
        assertEquals("My App", new HcModels.RecentWorkspace("My App", "/home/dev/myapp").displayName());
        assertEquals("myapp", new HcModels.RecentWorkspace("", "/home/dev/myapp/").displayName());
    }
}
