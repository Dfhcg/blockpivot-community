package com.blockpivot.platform.phase10;

import com.blockpivot.platform.backup.BackupPolicy;
import com.blockpivot.platform.upload.ChunkUploadRegistry;
import com.blockpivot.platform.upload.DailyUploadQuota;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import static org.junit.jupiter.api.Assertions.*;

class UploadAndBackupTest {
    @TempDir Path temp;

    @Test void chunkedUploadMergesInOrderAndVerifiesHash() throws Exception {
        var registry = new ChunkUploadRegistry(temp, 1024);
        String id = registry.create("user", 2, 6);
        registry.putChunk(id, "user", 1, "def".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalStateException.class, () -> registry.complete(id, "user", "x"));
        registry.putChunk(id, "user", 0, "abc".getBytes(StandardCharsets.UTF_8));
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("abcdef".getBytes(StandardCharsets.UTF_8)));
        Path merged = registry.complete(id, "user", hash);
        assertEquals("abcdef", Files.readString(merged));
        assertThrows(IllegalArgumentException.class, () -> registry.putChunk(id, "other", 0, new byte[1]));
    }

    @Test void dailyUploadQuotaIsPerUserAndResetsDaily() {
        var quota = new DailyUploadQuota();
        Instant day = Instant.parse("2026-01-01T00:00:00Z");
        assertTrue(quota.consume("u1", 600, 1000, day));
        assertFalse(quota.consume("u1", 600, 1000, day));
        assertTrue(quota.consume("u2", 600, 1000, day));
        assertEquals(400, quota.remaining("u1", 1000, day));
        assertTrue(quota.consume("u1", 600, 1000, day.plus(Duration.ofDays(1))));
    }

    @Test void backupPolicyCapsIntervalRetentionAndOffsiteByTier() {
        var free = BackupPolicy.forTier(BackupPolicy.Tier.FREE, Duration.ofSeconds(1), 99);
        assertEquals(Duration.ofMinutes(5), free.interval());
        assertEquals(10, free.retentionCount());
        assertFalse(free.offsite());
        var pro = BackupPolicy.forTier(BackupPolicy.Tier.PROFESSIONAL, Duration.ofSeconds(1), 99);
        assertEquals(Duration.ofHours(1), pro.interval());
        assertEquals(30, pro.retentionCount());
        assertTrue(pro.offsite());
        var business = BackupPolicy.forTier(BackupPolicy.Tier.COMMERCIAL, Duration.ofSeconds(30), Integer.MAX_VALUE);
        assertEquals(Duration.ofSeconds(30), business.interval());
        assertTrue(business.offsite());
    }
}
