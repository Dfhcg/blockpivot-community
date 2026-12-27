package com.blockpivot.daemon.license;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/**
 * 激活状态的本地持久化：单行 JSON。无数据库、无外部依赖。原子写入。
 *
 * 同时保存原始激活码（供离线重验证）与最近一次在线校验结果（供状态机使用）。
 */
public final class LicenseStore {

    private final Path file;

    public LicenseStore(Path file) {
        this.file = Objects.requireNonNull(file, "file");
    }

    public Path file() {
        return file;
    }

    /** 读取当前激活记录（档位/席位/过期），未激活或损坏返回 null。 */
    public Activated load() {
        VerifyRecord v = loadVerify();
        return v == null ? null : v.activated();
    }

    /** 读取完整记录（含原始码与在线结果），未激活或损坏返回 null。 */
    public VerifyRecord loadVerify() {
        if (!Files.isRegularFile(file)) return null;
        try {
            return VerifyRecord.fromJson(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException bad) {
            return null;
        }
    }

    /** 写入激活记录，权限尽量收紧到仅属主可读。 */
    public void save(Activated activated) throws IOException {
        save(new VerifyRecord(activated, null, null, "DISABLED", Instant.now()));
    }

    /** 写入完整激活记录（激活时带上 raw code）。 */
    public void save(VerifyRecord record) throws IOException {
        Objects.requireNonNull(record, "record");
        Path parent = file.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, record.toJson(), StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(tmp, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException ignored) {
            // Windows 上无 POSIX 权限
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** 仅更新在线校验结果（后台心跳用），保留其余字段。 */
    public void updateOnline(OnlineResult online) throws IOException {
        VerifyRecord current = loadVerify();
        if (current == null) return;
        save(new VerifyRecord(current.activated(), current.raw(),
            online.expiresAt() == null ? null : online.expiresAt().toString(),
            online.result(), Instant.now()));
    }

    public record Activated(String code, String plan, int seats, Instant expiresAt, Instant activatedAt) {
        public boolean expired(Instant now) {
            return !expiresAt.isAfter(now);
        }
    }

    /** 完整持久化记录。 */
    public record VerifyRecord(Activated activated, String raw, String onlineExpiresAt, String onlineResult, Instant savedAt) {
        String toJson() {
            Activated a = activated;
            return "{"
                + "\"code\":\"" + esc(a.code()) + "\","
                + "\"plan\":\"" + esc(a.plan()) + "\","
                + "\"seats\":" + a.seats() + ","
                + "\"expiresAt\":\"" + a.expiresAt() + "\","
                + "\"activatedAt\":\"" + a.activatedAt() + "\","
                + "\"raw\":\"" + esc(raw == null ? "" : raw) + "\","
                + "\"onlineExpiresAt\":\"" + esc(onlineExpiresAt == null ? "" : onlineExpiresAt) + "\","
                + "\"onlineResult\":\"" + esc(onlineResult == null ? "DISABLED" : onlineResult) + "\","
                + "\"savedAt\":\"" + savedAt + "\""
                + "}";
        }

        static VerifyRecord fromJson(String json) {
            Activated a = new Activated(
                str(json, "code"),
                str(json, "plan"),
                (int) num(json, "seats"),
                Instant.parse(str(json, "expiresAt")),
                Instant.parse(str(json, "activatedAt")));
            String raw = optStr(json, "raw");
            String onlineExp = optStr(json, "onlineExpiresAt");
            String onlineRes = optStr(json, "onlineResult");
            Instant saved = Instant.parse(str(json, "savedAt"));
            return new VerifyRecord(a, raw, onlineExp.isEmpty() ? null : onlineExp,
                onlineRes.isEmpty() ? "DISABLED" : onlineRes, saved);
        }

        private static String esc(String v) {
            return v.replace("\\", "\\\\").replace("\"", "\\\"");
        }

        private static String str(String json, String key) {
            String v = optStr(json, key);
            if (v.isEmpty() && !json.contains("\"" + key + "\":\"\"")) throw new IllegalStateException("missing " + key);
            return v;
        }

        private static String optStr(String json, String key) {
            String needle = "\"" + key + "\":\"";
            int at = json.indexOf(needle);
            if (at < 0) return "";
            int start = at + needle.length();
            int end = json.indexOf('"', start);
            return json.substring(start, end);
        }

        private static long num(String json, String key) {
            String needle = "\"" + key + "\":";
            int at = json.indexOf(needle);
            if (at < 0) throw new IllegalStateException("missing " + key);
            int start = at + needle.length();
            int end = start;
            while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) end++;
            return Long.parseLong(json.substring(start, end));
        }
    }

    /** 在线校验结果载体。 */
    public record OnlineResult(String result, Instant expiresAt) {}
}
