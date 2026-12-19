package com.blockpivot.platform.chunks;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/** Deterministic three-layer scan over chunk records; IO adapters supply the raw probes. */
public final class ChunkScanner {
    public enum Health { OK, SUSPECT, CORRUPT }
    public record ChunkRef(int x, int z, int layer) {
        public ChunkRef { if (layer < 0 || layer > 2) throw new IllegalArgumentException("layer out of range"); }
        public long key() { return ((long) x << 32) ^ (z & 0xffffffffL); }
    }
    public record ScanResult(List<ChunkRef> healthy, List<ChunkRef> corrupt) {
        public ScanResult {
            healthy = List.copyOf(healthy); corrupt = List.copyOf(corrupt);
        }
    }
    public record Probes(Predicate<ChunkRef> indexValid, Predicate<ChunkRef> dataValid, Predicate<ChunkRef> semanticValid) {
        public Probes {
            Objects.requireNonNull(indexValid); Objects.requireNonNull(dataValid); Objects.requireNonNull(semanticValid);
        }
    }

    public ScanResult scan(List<ChunkRef> chunks, Probes probes) {
        Objects.requireNonNull(chunks, "chunks"); Objects.requireNonNull(probes, "probes");
        List<ChunkRef> healthy = new ArrayList<>(); List<ChunkRef> corrupt = new ArrayList<>();
        for (ChunkRef chunk : chunks) {
            boolean ok = probes.indexValid().test(chunk)
                && probes.dataValid().test(chunk)
                && probes.semanticValid().test(chunk);
            (ok ? healthy : corrupt).add(chunk);
        }
        return new ScanResult(healthy, corrupt);
    }
}
