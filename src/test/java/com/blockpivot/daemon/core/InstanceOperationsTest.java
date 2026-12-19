package com.blockpivot.daemon.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class InstanceOperationsTest {
    @TempDir Path root;

    @Test void stateReturnsToStoppedWhenLaunchFails() {
        var registry = new InstanceRegistry(root);
        try {
            var instance = registry.create("test", root, List.of("missing-command-that-should-not-exist"));
            assertThrows(java.io.IOException.class, () -> InstanceOperations.start(instance));
            assertEquals(InstanceState.STOPPED, instance.lifecycle().state());
        } finally { registry.close(); }
    }

    @Test void exitedChildIsReflectedByRefresh() throws Exception {
        var registry = new InstanceRegistry(root);
        try {
            String java = Path.of(System.getProperty("java.home"), "bin", isWindows() ? "java.exe" : "java").toString();
            var instance = registry.create("test", root, List.of(java, "-version"));
            InstanceOperations.start(instance);
            for (int i = 0; i < 50 && instance.process().isRunning(); i++) Thread.sleep(20);
            InstanceOperations.refresh(instance);
            assertEquals(InstanceState.STOPPED, instance.lifecycle().state());
        } finally { registry.close(); }
    }

    private static boolean isWindows() { return System.getProperty("os.name").toLowerCase().contains("win"); }
}
