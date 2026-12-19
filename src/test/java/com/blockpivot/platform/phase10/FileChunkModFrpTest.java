package com.blockpivot.platform.phase10;

import com.blockpivot.platform.chunks.ChunkScanner;
import com.blockpivot.platform.chunks.RepairRateLimiter;
import com.blockpivot.platform.files.InstanceFileService;
import com.blockpivot.platform.frp.FrpTunnelConfig;
import com.blockpivot.platform.mods.MemorySettings;
import com.blockpivot.platform.mods.ModToggleService;
import com.blockpivot.platform.security.SafePathResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import static org.junit.jupiter.api.Assertions.*;

class FileChunkModFrpTest {
    @TempDir Path temp;

    @Test void fileServiceEnforcesLimitsAndProtectsConfig() throws Exception {
        var resolver = new SafePathResolver(temp);
        var files = new InstanceFileService(resolver);
        files.writeText("world.dat", "hello");
        assertEquals("hello", files.readText("world.dat"));
        assertTrue(files.list().stream().anyMatch(e -> e.id().equals("world.dat")));
        assertThrows(IllegalArgumentException.class, () -> files.writeText("server.properties", "x=1"));
        assertThrows(IllegalArgumentException.class, () -> files.writeText("ops.json", "[]"));
        assertThrows(IllegalArgumentException.class, () -> files.writeText("big.txt", "x".repeat(InstanceFileService.MAX_TEXT_BYTES + 1)));
        files.delete("world.dat");
        assertFalse(Files.exists(resolver.root().resolve("world.dat")));
    }

    @Test void chunkScanFlagsAllThreeLayersAndFreeRepairIsSlow() {
        var scanner = new ChunkScanner();
        List<ChunkScanner.ChunkRef> chunks = List.of(
            new ChunkScanner.ChunkRef(1, 1, 0), new ChunkScanner.ChunkRef(2, 2, 0));
        Predicate<ChunkScanner.ChunkRef> always = c -> true;
        var ok = scanner.scan(chunks, new ChunkScanner.Probes(always, always, always));
        assertEquals(2, ok.healthy().size());
        var badIndex = scanner.scan(chunks, new ChunkScanner.Probes(c -> c.x() != 1, always, always));
        assertEquals(1, badIndex.corrupt().size());
        var badData = scanner.scan(chunks, new ChunkScanner.Probes(always, c -> c.x() != 1, always));
        assertEquals(1, badData.corrupt().size());
        var badSemantic = scanner.scan(chunks, new ChunkScanner.Probes(always, always, c -> c.x() != 1));
        assertEquals(1, badSemantic.corrupt().size());

        var limiter = new RepairRateLimiter();
        assertEquals(1, limiter.policyFor(RepairRateLimiter.Tier.FREE, 16).workers());
        assertEquals(1, limiter.policyFor(RepairRateLimiter.Tier.FREE, 16).regionLimit());
        assertEquals(15, limiter.policyFor(RepairRateLimiter.Tier.PROFESSIONAL, 16).workers());
    }

    @Test void modDisableRenamesAndDeleteRequiresDisabled() throws Exception {
        Path plugins = Files.createDirectories(temp.resolve("plugins"));
        Files.writeString(plugins.resolve("EssentialsX.jar"), "jar");
        var mods = new ModToggleService();
        assertThrows(IllegalStateException.class, () -> mods.delete(plugins, "EssentialsX.jar"));
        mods.disable(plugins, "EssentialsX.jar");
        assertTrue(Files.exists(plugins.resolve("EssentialsX.jar.disabled")));
        assertThrows(IllegalArgumentException.class, () -> mods.disable(plugins, "EssentialsX.jar"));
        mods.enable(plugins, "EssentialsX.jar.disabled");
        assertTrue(Files.exists(plugins.resolve("EssentialsX.jar")));
        mods.disable(plugins, "EssentialsX.jar");
        mods.delete(plugins, "EssentialsX.jar.disabled");
        assertFalse(Files.exists(plugins.resolve("EssentialsX.jar.disabled")));
    }

    @Test void memorySettingsAreStructuredAndCapped() {
        var settings = MemorySettings.bounded(512, 2048, 16L * 1024 * 1024 * 1024, 8L * 1024 * 1024 * 1024);
        assertEquals("-Xms512M -Xmx2048M", settings.toArgumentPair());
        assertThrows(IllegalArgumentException.class, () -> new MemorySettings(1024, 512));
        assertThrows(IllegalArgumentException.class, () -> MemorySettings.bounded(512, 4096, 16L * 1024 * 1024 * 1024, 1L * 1024 * 1024 * 1024));
    }

    @Test void frpTunnelValidatesAndRendersTokenOnlyFromPlatform() {
        var config = new FrpTunnelConfig("tcp", "127.0.0.1", 25565, "25565", true, false);
        String toml = config.toToml("platform-token");
        assertTrue(toml.contains("auth.token = \"platform-token\""));
        assertTrue(toml.contains("remotePort = 25565"));
        assertThrows(IllegalArgumentException.class, () -> new FrpTunnelConfig("ftp", "127.0.0.1", 1, "1", false, false));
        assertThrows(IllegalArgumentException.class, () -> new FrpTunnelConfig("http", "127.0.0.1", 80, "example.com", true, true).toToml(" "));
    }
}
