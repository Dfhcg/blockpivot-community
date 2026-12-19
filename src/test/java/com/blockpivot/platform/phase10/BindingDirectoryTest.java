package com.blockpivot.platform.phase10;

import com.blockpivot.platform.bind.BindingDirectory;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class BindingDirectoryTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test void bindRejectsForeignOwnerAndCap() {
        var directory = new BindingDirectory(2);
        directory.bind("qq1", "uuid-a", "Alice", "group1", NOW);
        assertThrows(IllegalStateException.class, () -> directory.bind("qq2", "uuid-a", "Alice", "group1", NOW));
        directory.bind("qq1", "uuid-b", "Bob", "group1", NOW);
        assertThrows(IllegalStateException.class, () -> directory.bind("qq1", "uuid-c", "Cara", "group1", NOW));
        assertEquals(2, directory.bindingsOf("qq1").size());
    }

    @Test void rebindRequiresConfirmationAndLeavingGroupUnbinds() {
        var directory = new BindingDirectory(Integer.MAX_VALUE);
        directory.bind("qq1", "uuid-a", "Alice", "group1", NOW);
        assertThrows(IllegalStateException.class, () -> directory.bind("qq1", "uuid-a", "Alice", "group2", NOW));
        directory.confirmRebind("qq1", "uuid-a", "Alice", "group2", NOW);
        assertEquals("group2", directory.bindingOf("uuid-a").orElseThrow().groupId());
        var removed = directory.onLeftGroup("qq1");
        assertEquals(1, removed.size());
        assertTrue(directory.bindingOf("uuid-a").isEmpty());
        assertTrue(directory.onLeftGroup("qq1").isEmpty());
    }

    @Test void unlimitedFreeCapAllowsManyPlayers() {
        var directory = new BindingDirectory(Integer.MAX_VALUE);
        for (int i = 0; i < 50; i++) directory.bind("qq1", "uuid-" + i, "P" + i, "group1", NOW);
        assertEquals(50, directory.bindingsOf("qq1").size());
    }
}
