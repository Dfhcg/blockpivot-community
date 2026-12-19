package com.blockpivot.platform.security;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;
import java.util.regex.Pattern;

public final class SafePathResolver {
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._-]{1,255}");
    private final Path root;

    public SafePathResolver(Path root) throws IOException {
        Objects.requireNonNull(root, "root");
        Files.createDirectories(root);
        this.root = root.toRealPath();
    }

    public Path resolve(String fileId) throws IOException {
        Objects.requireNonNull(fileId, "fileId");
        if (!SAFE_ID.matcher(fileId).matches() || fileId.equals(".") || fileId.equals("..")
            || fileId.contains("..")) {
            throw new IllegalArgumentException("invalid file id");
        }
        Path candidate = root.resolve(fileId).normalize();
        if (!candidate.startsWith(root)) throw new IllegalArgumentException("path escapes instance root");
        Path current = root;
        for (Path component : root.relativize(candidate)) {
            current = current.resolve(component);
            if (Files.isSymbolicLink(current)) throw new IllegalArgumentException("symbolic links are not allowed");
        }
        Path parent = candidate.getParent();
        if (parent != null && Files.exists(parent, LinkOption.NOFOLLOW_LINKS)
            && !parent.toRealPath().startsWith(root)) {
            throw new IllegalArgumentException("path escapes instance root");
        }
        return candidate;
    }

    public Path root() {
        return root;
    }
}
