import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Stream;

/**
 * Repository secret scanner for phase 8. Walks text files and reports credential-shaped strings.
 * Findings are reported with file and line only; matched values are masked so this tool never
 * echoes a secret into logs or terminals.
 */
public final class SecretScan {
    record Rule(String name, Pattern pattern) { }
    record Finding(String rule, Path file, int line, String masked) { }

    static final List<Rule> RULES = List.of(
        new Rule("github-token", Pattern.compile("\\b(gh[pousr]_[A-Za-z0-9]{20,255})\\b")),
        new Rule("github-pat-v1", Pattern.compile("\\b(github_pat_[A-Za-z0-9_]{20,255})\\b")),
        new Rule("aws-access-key", Pattern.compile("\\b((?:AKIA|ASIA)[0-9A-Z]{16})\\b")),
        new Rule("slack-token", Pattern.compile("\\b(xox[abposr]-[A-Za-z0-9-]{10,})")),
        new Rule("google-api-key", Pattern.compile("\\b(AIza[0-9A-Za-z_-]{35})\\b")),
        new Rule("stripe-key", Pattern.compile("\\b((?:sk|rk)_(?:live|test)_[0-9A-Za-z]{16,})")),
        new Rule("private-key-block", Pattern.compile("-----BEGIN (?:RSA |EC |OPENSSH |DSA |PGP )?PRIVATE KEY-----")),
        new Rule("jwt", Pattern.compile("\\b(eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,})")),
        new Rule("db-url-with-password", Pattern.compile("\\b([a-z][a-z0-9+.-]*://[^:/\\s]+:[^@\\s/]{3,}@[^\\s]+)", Pattern.CASE_INSENSITIVE)),
        new Rule("assigned-secret", Pattern.compile("(?i)\\b(?:password|passwd|pwd|secret|token|apikey|api_key|access_key|private_key)\\s*[=:]\\s*[\"']([^\"'\\s]{8,})[\"']")),
        // Line-anchored environment/config assignment. The quoted rule above misses the single most
        // common real form, `SOME_SECRET=value` with no quotes, and also misses names whose secret
        // suffix follows an underscore separator (BP_SESSION_SECRET_HEX). Anchoring at line start keeps
        // ordinary code such as resolve("BP_SESSION_SECRET_HEX") from matching.
        new Rule("env-secret-assignment", Pattern.compile("(?i)^[ \\t]*(?:export[ \\t]+)?[A-Za-z0-9_]*_(?:secret|token|password|passwd|pwd|proof|credential|apikey|api_key|access_key|private_key|key)[A-Za-z0-9_]*[ \\t]*[=:]\\s*[\"']?([^\\s\"']{8,})")),
        new Rule("basic-auth-header", Pattern.compile("(?i)\\bAuthorization[ \\t]*:[ \\t]*Basic[ \\t]+[A-Za-z0-9+/]{12,}={0,2}"))
    );

    /** Identifier-like names that carry a key *reference*, not key material. */
    static final Pattern DENY_NAME = Pattern.compile(
        "(?i)^[ \\t]*(?:export[ \\t]+)?[A-Za-z0-9_]*(?:_key_id|_id|_alg|_version|_revision)[a-z0-9_]*[ \\t]*[=:]");

    /** Obvious placeholders: flagging them would train reviewers to ignore the tool. */
    static final Pattern PLACEHOLDER = Pattern.compile(
        "(?i)[=:]\\s*[\"']?(?:\\$\\{|\\$[A-Z_]+|<[^<>]*>|\\{[^{}]*\\}|REPLACE[_-]?ME|CHANGE[_-]?ME|YOUR[_-][A-Z0-9_]*|PLACEHOLDER|EXAMPLE[_-]?VALUE|DUMMY|FAKE|XXXX+|\\*{3,}|<[^<>]*>[^\\s]*)");

    static final Set<String> SKIP_DIRS = Set.of(".git", "node_modules", "build", "out", ".gradle", ".idea", "target");
    static final Set<String> TEXT_EXT = Set.of("java", "md", "html", "js", "ts", "json", "gradle", "example", "pem", "key", "crt", "cer", "p12", "pfx", "jks", "env", "ini", "cfg",
        "txt", "yml", "yaml", "properties", "sql", "xml", "css", "sh", "ps1", "toml", "conf", "caddyfile", "php");
    static final int MAX_BYTES = 4 * 1024 * 1024;

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length > 0 ? args[0] : ".");
        List<Finding> findings = new ArrayList<>();
        int scanned = 0, skipped = 0;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                if (!Files.isRegularFile(p)) continue;
                if (hasSkippedDir(root, p)) { skipped++; continue; }
                String name = p.getFileName().toString();
                int dot = name.lastIndexOf('.');
                String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
                if (!TEXT_EXT.contains(ext)) { skipped++; continue; }
                if (Files.size(p) > MAX_BYTES) { skipped++; continue; }
                List<String> lines;
                try { lines = Files.readAllLines(p, StandardCharsets.UTF_8); }
                catch (IOException unreadable) { skipped++; continue; }
                scanned++;
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    for (Rule rule : RULES) {
                        Matcher m = rule.pattern().matcher(line);
                        if (m.find()) {
                            String hit = m.group();
                            if (DENY_NAME.matcher(hit).find() || PLACEHOLDER.matcher(hit).find()) continue;
                            findings.add(new Finding(rule.name(), root.relativize(p), i + 1, mask(hit)));
                        }
                    }
                }
            }
        }
        findings.sort(Comparator.comparing((Finding f) -> f.file().toString()).thenComparingInt(Finding::line));
        System.out.println("SCANNED_FILES=" + scanned);
        System.out.println("SKIPPED_FILES=" + skipped);
        System.out.println("FINDINGS=" + findings.size());
        for (Finding f : findings) {
            System.out.println("FINDING " + f.rule() + " " + f.file() + ":" + f.line() + " value=" + f.masked());
        }
        System.out.println("RESULT=" + (findings.isEmpty() ? "CLEAN" : "REVIEW_REQUIRED"));
        if (!findings.isEmpty()) System.exit(1);
    }

    static boolean hasSkippedDir(Path root, Path file) {
        Path rel = root.relativize(file);
        for (Path part : rel) if (SKIP_DIRS.contains(part.toString())) return true;
        return false;
    }

    /** Keeps only enough characters to identify the rule hit, never the whole secret. */
    static String mask(String value) {
        String trimmed = value.trim();
        if (trimmed.length() <= 6) return "***";
        return trimmed.substring(0, 3) + "***" + "(" + trimmed.length() + ")";
    }
}
