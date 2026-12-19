package com.blockpivot.platform.files;

import com.blockpivot.platform.security.SafePathResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** File access constrained by SafePathResolver; callers pass file ids, never paths. */
public final class InstanceFileService {
    public static final int MAX_TEXT_BYTES = 256 * 1024;
    private static final Set<String> PROTECTED_NAMES = Set.of(
        "ops.json", "whitelist.json", "server.properties");

    private final SafePathResolver resolver;

    public InstanceFileService(SafePathResolver resolver) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
    }

    public List<Entry> list() throws IOException {
        try (var stream = Files.list(resolver.root())) {
            return stream.filter(Files::isRegularFile)
                .map(path -> new Entry(resolver.root().relativize(path).toString(), size(path)))
                .sorted(java.util.Comparator.comparing(Entry::id))
                .toList();
        }
    }

    public String readText(String fileId) throws IOException {
        Path path = resolver.resolve(fileId);
        if (!Files.isRegularFile(path)) throw new java.nio.file.NoSuchFileException(fileId);
        long size = Files.size(path);
        if (size > MAX_TEXT_BYTES) throw new IllegalArgumentException("file exceeds text view limit");
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    public void writeText(String fileId, String content) throws IOException {
        Objects.requireNonNull(content, "content");
        if (PROTECTED_NAMES.contains(fileId)) throw new IllegalArgumentException("protected configuration file");
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_TEXT_BYTES) throw new IllegalArgumentException("content exceeds text edit limit");
        Path path = resolver.resolve(fileId);
        Files.write(path, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    public void delete(String fileId) throws IOException {
        if (PROTECTED_NAMES.contains(fileId)) throw new IllegalArgumentException("protected configuration file");
        Files.deleteIfExists(resolver.resolve(fileId));
    }

    private static long size(Path path) {
        try { return Files.size(path); } catch (IOException ignored) { return -1; }
    }

    public record Entry(String id, long sizeBytes) {}
}
