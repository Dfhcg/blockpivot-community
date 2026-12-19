package com.blockpivot.bridge.protocol;

/** Diagnostic loader identifier; wire payload semantics do not depend on the loader. */
public enum LoaderKind {
    PAPER("paper"), SPIGOT("spigot"), FABRIC("fabric"), FORGE("forge"), NEOFORGE("neoforge");
    private final String wireName;
    LoaderKind(String wireName) { this.wireName = wireName; }
    public String wireName() { return wireName; }
    public static LoaderKind parse(String value) {
        if (value == null) throw new IllegalArgumentException("Loader is required");
        for (LoaderKind kind : values()) if (kind.wireName.equals(value)) return kind;
        throw new IllegalArgumentException("Unsupported loader");
    }
}
