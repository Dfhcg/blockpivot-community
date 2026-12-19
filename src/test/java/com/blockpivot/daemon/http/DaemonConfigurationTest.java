package com.blockpivot.daemon.http;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DaemonConfigurationTest {
    @Test void nonLoopbackRequiresTlsAndPortsAreBounded() throws Exception {
        DaemonMain.validateBind("127.0.0.1", 8787, false);
        assertThrows(IllegalStateException.class, () -> DaemonMain.validateBind("0.0.0.0", 8787, false));
        assertDoesNotThrow(() -> DaemonMain.validateBind("0.0.0.0", 8787, true));
        assertThrows(IllegalArgumentException.class, () -> DaemonMain.validateBind("0.0.0.0", 65536, true));
        assertThrows(IllegalArgumentException.class, () -> DaemonMain.validateBind("127.0.0.1", 0, false));
    }
}
