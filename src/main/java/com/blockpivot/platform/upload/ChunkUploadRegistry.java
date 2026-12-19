package com.blockpivot.platform.upload;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ChunkUploadRegistry {
    private final Path stagingRoot;
    private final Map<String, Upload> uploads = new ConcurrentHashMap<>();
    private final long maxFileBytes;

    public ChunkUploadRegistry(Path stagingRoot, long maxFileBytes) throws IOException {
        this.stagingRoot = Objects.requireNonNull(stagingRoot, "stagingRoot").toAbsolutePath().normalize();
        if (maxFileBytes < 1) throw new IllegalArgumentException("maxFileBytes must be positive");
        this.maxFileBytes = maxFileBytes;
        Files.createDirectories(this.stagingRoot);
    }

    public String create(String ownerId, int expectedChunks, long expectedBytes) {
        Objects.requireNonNull(ownerId, "ownerId");
        if (expectedChunks < 1 || expectedBytes < 0 || expectedBytes > maxFileBytes) throw new IllegalArgumentException("invalid upload size");
        String id = UUID.randomUUID().toString();
        uploads.put(id, new Upload(ownerId, expectedChunks, expectedBytes));
        return id;
    }

    public void putChunk(String uploadId, String ownerId, int index, byte[] bytes) throws IOException {
        Objects.requireNonNull(bytes, "bytes");
        Upload upload = owned(uploadId, ownerId);
        if (index < 0 || index >= upload.expectedChunks) throw new IllegalArgumentException("invalid chunk index");
        if (bytes.length > 5 * 1024 * 1024) throw new IllegalArgumentException("chunk exceeds 5 MiB");
        synchronized (upload) {
            Path dir = stagingRoot.resolve(uploadId).normalize();
            if (!dir.startsWith(stagingRoot)) throw new IllegalArgumentException("invalid upload id");
            Files.createDirectories(dir);
            Path part = dir.resolve(index + ".part");
            Files.write(part, bytes);
            upload.chunks.put(index, (long) bytes.length);
        }
    }

    public Path complete(String uploadId, String ownerId, String expectedSha256) throws IOException {
        Upload upload = owned(uploadId, ownerId);
        synchronized (upload) {
            if (upload.chunks.size() != upload.expectedChunks) throw new IllegalStateException("upload is incomplete");
            long total = upload.chunks.values().stream().mapToLong(Long::longValue).sum();
            if (total != upload.expectedBytes) throw new IllegalStateException("upload size mismatch");
            Path output = stagingRoot.resolve(uploadId + ".merged");
            MessageDigest digest = sha256();
            try (OutputStream stream = Files.newOutputStream(output)) {
                for (int i = 0; i < upload.expectedChunks; i++) {
                    byte[] part = Files.readAllBytes(stagingRoot.resolve(uploadId).resolve(i + ".part"));
                    digest.update(part);
                    stream.write(part);
                }
            }
            String actual = HexFormat.of().formatHex(digest.digest());
            if (!MessageDigest.isEqual(actual.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                Objects.requireNonNull(expectedSha256, "expectedSha256").toLowerCase().getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
                Files.deleteIfExists(output);
                throw new IllegalArgumentException("upload hash mismatch");
            }
            return output;
        }
    }

    private Upload owned(String id, String ownerId) {
        Upload upload = uploads.get(Objects.requireNonNull(id, "uploadId"));
        if (upload == null || !upload.ownerId.equals(Objects.requireNonNull(ownerId, "ownerId"))) throw new IllegalArgumentException("unknown upload");
        return upload;
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static final class Upload {
        private final String ownerId;
        private final int expectedChunks;
        private final long expectedBytes;
        private final TreeMap<Integer, Long> chunks = new TreeMap<>();
        private Upload(String ownerId, int expectedChunks, long expectedBytes) {
            this.ownerId = ownerId; this.expectedChunks = expectedChunks; this.expectedBytes = expectedBytes;
        }
    }
}
