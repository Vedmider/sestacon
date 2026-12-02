package io.github.vedmider.sestacon.domain.model;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Document-to-code bindings and approval state carried in chunk metadata (S4.6). */
public final class KnowledgeLinks {

    public static final String SYMBOLS = "symbols";
    public static final String PATHS = "paths";
    public static final String APPROVAL = "approvalStatus";
    public static final String DOC_TYPE = "knowledgeType";
    public static final String SUPERSEDES = "supersedes";
    public static final String CORPUS = "corpus";
    public static final String KNOWLEDGE = "knowledge";
    public static final String STALENESS = "stalenessStatus";
    public static final String STALE_REASON = "staleReason";
    public static final String POTENTIALLY_STALE = "potentially_stale";   // "docType" is the derived file type
    public static final String APPROVED = "approved";
    public static final String WORKING = "working";
    public static final String HISTORICAL = "historical";
    public static final List<String> STATUSES = List.of(APPROVED, WORKING, HISTORICAL);
    private static final List<String> KEYS = List.of(SYMBOLS, PATHS, APPROVAL, DOC_TYPE);

    private KnowledgeLinks() {
    }

    /** The knowledge keys of a metadata map, canonical (sorted) and empty when none are set. */
    public static Map<String, Object> of(Map<String, Object> metadata) {
        Map<String, Object> out = new TreeMap<>();
        if (metadata != null) {
            for (String k : KEYS) {
                Object v = metadata.get(k);
                if (v != null && !(v instanceof Collection<?> c && c.isEmpty())) {
                    out.put(k, v instanceof Collection<?> c ? c.stream().map(String::valueOf).sorted().toList() : v);
                }
            }
        }
        return out;
    }

    public static String approval(Map<String, Object> metadata) {
        Object v = metadata == null ? null : metadata.get(APPROVAL);
        return v == null ? APPROVED : String.valueOf(v).toLowerCase(Locale.ROOT);
    }

    public static List<String> list(Map<String, Object> metadata, String key) {
        Object v = metadata == null ? null : metadata.get(key);
        if (v instanceof Collection<?> c) {
            return c.stream().map(String::valueOf).toList();
        }
        return v == null ? List.of() : split(List.of(String.valueOf(v)));
    }

    /** Repeatable and/or comma-separated request values, trimmed, blanks dropped. */
    public static List<String> split(List<String> raw) {
        List<String> out = new ArrayList<>();
        if (raw != null) {
            for (String r : raw) {
                for (String p : r == null ? new String[0] : r.split(",")) {
                    if (!p.isBlank()) {
                        out.add(p.strip());
                    }
                }
            }
        }
        return out;
    }

    /** Last segment after ':', '#', '.' or '/', without a parameter list. */
    public static String simpleName(String symbol) {
        String s = symbol;
        int paren = s.indexOf('(');
        if (paren >= 0) {
            s = s.substring(0, paren);
        }
        int cut = Math.max(Math.max(s.lastIndexOf(':'), s.lastIndexOf('#')), Math.max(s.lastIndexOf('.'),
                s.lastIndexOf('/')));
        return s.substring(cut + 1);
    }

    public record Ref(String repo, String qualified, String simple) {
    }

    /** Splits a link or target into (repo, qualified name without params, simple name); see S5.2. */
    public static Ref parse(String link) {
        String s = link.strip();
        String repo = null;
        String path;
        if (s.startsWith("repo://")) {
            String rest = s.substring("repo://".length());
            int slash = rest.indexOf('/');
            int hash = rest.indexOf('#');
            repo = slash > 0 ? rest.substring(0, slash) : null;
            path = hash >= 0 ? rest.substring(hash + 1) : null;
        } else {
            String[] parts = s.split(":", 3);
            if (parts.length == 3) {
                repo = parts[0];
                path = parts[2];
            } else {
                path = s;
            }
        }
        String qualified = path == null ? null : stripParams(path);
        String simple = simpleName(s);
        boolean bare = repo == null && qualified != null && qualified.equals(simple);
        return new Ref(repo, bare ? null : qualified, simple);
    }

    private static String stripParams(String s) {
        int paren = s.indexOf('(');
        return paren >= 0 ? s.substring(0, paren) : s;
    }

    public static boolean symbolMatches(String linked, String target, String defaultRepo) {
        if (linked.equals(target)) {
            return true;
        }
        Ref l = parse(linked);
        Ref t = parse(target);
        String targetRepo = t.repo() != null ? t.repo() : defaultRepo;
        if (l.repo() != null && targetRepo != null && !l.repo().equals(targetRepo)) {
            return false;
        }
        if (l.qualified() == null || t.qualified() == null) {
            return l.simple().equals(t.simple());
        }
        return endsAtBoundary(l.qualified(), t.qualified()) || endsAtBoundary(t.qualified(), l.qualified());
    }

    private static boolean endsAtBoundary(String full, String suffix) {
        return full.equals(suffix) || full.endsWith(suffix) && full.charAt(full.length() - suffix.length() - 1) == '.';
    }

    public static boolean pathMatches(String glob, String path) {
        Path p = Path.of(path);
        return matches(glob, p) || glob.startsWith("**/") && matches(glob.substring(3), p);
    }

    private static boolean matches(String glob, Path p) {
        try {
            return FileSystems.getDefault().getPathMatcher("glob:" + glob).matches(p);
        } catch (RuntimeException e) {
            return false;
        }
    }
}
