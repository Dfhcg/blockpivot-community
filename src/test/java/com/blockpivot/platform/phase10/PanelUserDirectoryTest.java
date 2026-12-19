package com.blockpivot.platform.phase10;

import com.blockpivot.platform.users.PanelUserDirectory;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PanelUserDirectoryTest {
    @Test void freeSeatsTwoAndSecondaryIsCoarse() {
        var directory = new PanelUserDirectory(PanelUserDirectory.Tier.FREE);
        directory.createPrimary("main");
        directory.createSecondary("sub", java.util.Set.of("inst-1"), java.util.Set.of());
        assertThrows(IllegalStateException.class, () -> directory.createSecondary("third", java.util.Set.of(), java.util.Set.of()), "seat limit is a state violation");
        assertThrows(IllegalArgumentException.class, () -> directory.createSecondary("sub2", java.util.Set.of("inst-1"), java.util.Set.of("console.read")));
        assertTrue(directory.canSee("sub", "inst-1"));
        assertFalse(directory.canSee("sub", "inst-2"));
    }

    @Test void secondaryCannotEscalateOrSeeOthers() {
        var directory = new PanelUserDirectory(PanelUserDirectory.Tier.COMMERCIAL);
        directory.createPrimary("main");
        directory.createSecondary("sub", java.util.Set.of("inst-1"), java.util.Set.of("instances.start"));
        assertThrows(IllegalArgumentException.class, () -> directory.createSecondary("bad", java.util.Set.of("inst-1"), java.util.Set.of("audit.export")));
        assertThrows(SecurityException.class, () -> directory.resetPassword("sub", "main", null));
        directory.resetPassword("main", "sub", null);
        assertEquals(1, directory.list("sub").size());
        assertEquals(2, directory.list("main").size());
        assertThrows(IllegalArgumentException.class, () -> directory.delete("main"));
        directory.delete("sub");
        assertEquals(1, directory.list("main").size());
    }
}
