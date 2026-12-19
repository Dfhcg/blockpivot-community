package com.blockpivot.daemon.core;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResourceSamplerTest {
    @Test void samplesAndRejectsInvalidTps() throws Exception {
        try (var sampler = new ResourceSampler(2, 1)) {
            sampler.reportTps(19.9);
            assertThrows(IllegalArgumentException.class, () -> sampler.reportTps(Double.NaN));
            Thread.sleep(1_150);
            var samples = sampler.snapshot();
            assertFalse(samples.isEmpty());
            assertTrue(samples.size() <= 2);
        }
    }
}
