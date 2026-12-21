package dev.mcade.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AnchorStoreAndRaycastTest {

    @Test
    void storePersistsPerWorld(@TempDir Path dir) {
        Path file = dir.resolve("mcade-anchors.json");
        AnchorStore store = new AnchorStore(file);
        WorldAnchor m = store.add(WorldAnchor.Kind.MONITOR, "t48", "mp:carlvee|minecraft:overworld", 10, 65, 20, 0f, 3.2f, 2.0f);
        WorldAnchor n = store.add(WorldAnchor.Kind.NPC, "t43", "sp:Base|minecraft:overworld", 2, 64, 3, 180f, 0.8f, 2.1f);

        AnchorStore reloaded = new AnchorStore(file);
        reloaded.load();
        assertEquals(1, reloaded.listForWorld("mp:carlvee|minecraft:overworld").size());
        assertEquals("t48", reloaded.listForWorld("mp:carlvee|minecraft:overworld").get(0).terminalAddress());
        assertEquals(1, reloaded.listForWorld("sp:Base|minecraft:overworld").size());
        assertTrue(reloaded.monitorTerminalsForWorld("mp:carlvee|minecraft:overworld").contains("t48"));
        assertTrue(reloaded.monitorTerminalsForWorld("sp:Base|minecraft:overworld").isEmpty());

        WorldAnchor resized = reloaded.updateSize(m.id(), 5.5f, 3.5f);
        assertNotNull(resized);
        assertEquals(5.5f, resized.width(), 0.01f);
        assertEquals(3.5f, resized.height(), 0.01f);

        assertTrue(reloaded.removeById(m.id()));
        assertEquals(0, reloaded.listForWorld("mp:carlvee|minecraft:overworld").size());
        assertEquals(n.id(), reloaded.removeNearest("sp:Base|minecraft:overworld", 2, 65, 3, 5.0).id());
    }

    @Test
    void raycastHitsMonitorFacingSouth() {
        WorldAnchor monitor = new WorldAnchor("a1", WorldAnchor.Kind.MONITOR, "t48", "w", 0, 64, 0, 0f, 3.2f, 2.0f);
        AnchorRaycast.Hit hit = AnchorRaycast.pick(List.of(monitor), 0, 64, 4, 0, 0, -1, 10);
        assertNotNull(hit);
        assertEquals("a1", hit.anchor().id());
        assertEquals(4.0, hit.distance(), 0.01);

        // Missing to the far side
        assertNull(AnchorRaycast.pick(List.of(monitor), 5, 64, 4, 0, 0, -1, 10));
    }

    @Test
    void raycastHitsNpcBox() {
        WorldAnchor npc = new WorldAnchor("a2", WorldAnchor.Kind.NPC, "t43", "w", 0, 64, 0, 90f, 0.8f, 2.1f);
        AnchorRaycast.Hit hit = AnchorRaycast.pick(List.of(npc), 3, 65, 0, -1, 0, 0, 10);
        assertNotNull(hit);
        assertEquals("a2", hit.anchor().id());
        assertNull(AnchorRaycast.pick(List.of(npc), 3, 68, 0, -1, 0, 0, 10));
    }
}
