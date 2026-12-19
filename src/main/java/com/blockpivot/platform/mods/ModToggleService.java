package com.blockpivot.platform.mods;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

/** Disabling a mod renames its jar; deleting requires the jar to be disabled first. */
public final class ModToggleService {
    private static final String DISABLED_SUFFIX = ".disabled";

    public void disable(Path pluginsDir, String fileName) throws IOException {
        Path jar = jar(pluginsDir, fileName);
        if (fileName.endsWith(DISABLED_SUFFIX)) throw new IllegalArgumentException("already disabled");
        if (!Files.isRegularFile(jar)) throw new IllegalArgumentException("mod file does not exist");
        Files.move(jar, jar.resolveSibling(fileName + DISABLED_SUFFIX), StandardCopyOption.REPLACE_EXISTING);
    }

    public void enable(Path pluginsDir, String fileName) throws IOException {
        Objects.requireNonNull(fileName, "fileName");
        if (!fileName.endsWith(DISABLED_SUFFIX)) throw new IllegalArgumentException("not disabled");
        Path disabled = jar(pluginsDir, fileName);
        if (!Files.isRegularFile(disabled)) throw new IllegalArgumentException("mod file does not exist");
        String original = fileName.substring(0, fileName.length() - DISABLED_SUFFIX.length());
        Files.move(disabled, disabled.resolveSibling(original), StandardCopyOption.REPLACE_EXISTING);
    }

    public void delete(Path pluginsDir, String fileName) throws IOException {
        Objects.requireNonNull(fileName, "fileName");
        if (!fileName.endsWith(DISABLED_SUFFIX)) throw new IllegalStateException("disable the mod before deleting it");
        Path disabled = jar(pluginsDir, fileName);
        if (!Files.isRegularFile(disabled)) throw new IllegalArgumentException("mod file does not exist");
        Files.deleteIfExists(disabled);
    }

    private static Path jar(Path pluginsDir, String fileName) {
        Objects.requireNonNull(pluginsDir, "pluginsDir");
        Objects.requireNonNull(fileName, "fileName");
        if (fileName.contains("/") || fileName.contains("\\") || fileName.contains("..") || fileName.isBlank()) {
            throw new IllegalArgumentException("invalid mod file name");
        }
        Path base = pluginsDir.toAbsolutePath().normalize();
        Path resolved = base.resolve(fileName).normalize();
        if (!resolved.startsWith(base)) throw new IllegalArgumentException("path escapes plugins dir");
        return resolved;
    }
}
