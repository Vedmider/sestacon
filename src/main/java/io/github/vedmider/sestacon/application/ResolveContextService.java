package io.github.vedmider.sestacon.application;

import io.github.vedmider.sestacon.domain.model.DocumentContent;
import io.github.vedmider.sestacon.domain.model.KnowledgeLinks;
import io.github.vedmider.sestacon.domain.model.RetrievedChunk;
import io.github.vedmider.sestacon.domain.port.in.ResolveContextUseCase;
import io.github.vedmider.sestacon.domain.port.in.RetrieveUseCase;
import io.github.vedmider.sestacon.domain.port.out.DocumentStore;
import io.github.vedmider.sestacon.domain.port.out.DocumentVersionStore;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/** Resolves documents bound to code targets plus intent hits, approval- and RBAC-filtered, within a budget (S4.6). */
@Service
public class ResolveContextService implements ResolveContextUseCase {

    static final String UNVERIFIED = "staleness_unverified";
    static final String FRESH = "fresh";
    private static final int DEFAULT_BUDGET = 2000;
    private static final int MAX_BUDGET = 20000;
    private static final int INTENT_TOP_K = 10;

    private final DocumentStore store;
    private final DocumentVersionStore versions;
    private final RetrieveUseCase retrieve;
    private final io.github.vedmider.sestacon.domain.port.out.DriftStore drift;

    public ResolveContextService(DocumentStore store, DocumentVersionStore versions, RetrieveUseCase retrieve,
                                 io.github.vedmider.sestacon.domain.port.out.DriftStore drift) {
        this.store = store;
        this.versions = versions;
        this.retrieve = retrieve;
        this.drift = drift;
    }

    /** Per-section staleness (S4.8): marked stale, else fresh for a linked doc of a reconciled repo. */
    private String[] staleness(Map<String, Object> m, String repoState) {
        if (KnowledgeLinks.POTENTIALLY_STALE.equals(m.get(KnowledgeLinks.STALENESS))) {
            Object reason = m.get(KnowledgeLinks.STALE_REASON);
            return new String[] {KnowledgeLinks.POTENTIALLY_STALE, reason == null ? null : String.valueOf(reason)};
        }
        boolean linked = !KnowledgeLinks.list(m, KnowledgeLinks.SYMBOLS).isEmpty()
                || !KnowledgeLinks.list(m, KnowledgeLinks.PATHS).isEmpty();
        if (!linked) {
            return new String[] {UNVERIFIED, "no_code_links"};
        }
        return repoState == null ? new String[] {FRESH, null} : new String[] {UNVERIFIED, repoState};
    }

    private String repoState(String repoId) {
        if (repoId == null || repoId.isBlank()) {
            return "repo_not_reconciled";
        }
        var w = drift.watermark(repoId);
        if (w.isEmpty()) {
            return "repo_not_reconciled";
        }
        return w.get().gap() ? "snapshot_gap" : null;   // null = reconciled, no gap
    }

    private record Candidate(String docId, String matchedBy, String sectionPath, String text, double score,
                             Map<String, Object> sectionMeta) {
        Candidate(String docId, String matchedBy, String sectionPath, String text, double score) {
            this(docId, matchedBy, sectionPath, text, score, null);
        }
    }

    @Override
    public Response resolve(Request request, List<String> roles) {
        List<String> symbols = clean(request.targetSymbols());
        List<String> paths = clean(request.targetPaths());
        String intent = request.taskIntent() == null || request.taskIntent().isBlank() ? null
                : request.taskIntent().strip();
        if (symbols.isEmpty() && paths.isEmpty() && intent == null) {
            throw new IllegalArgumentException("give at least one of targetSymbols, targetPaths or taskIntent");
        }
        int budget = request.tokenBudget() == null || request.tokenBudget() <= 0 ? DEFAULT_BUDGET
                : Math.min(request.tokenBudget(), MAX_BUDGET);
        Set<String> allowed = new HashSet<>(List.of(KnowledgeLinks.APPROVED));
        if (Boolean.TRUE.equals(request.includeWorkingDrafts())) {
            allowed.add(KnowledgeLinks.WORKING);
        }

        Map<String, Map<String, Object>> meta = new LinkedHashMap<>();
        List<Candidate> ranked = new ArrayList<>();
        if (!symbols.isEmpty() || !paths.isEmpty()) {
            Map<String, Map<String, Object>> linked = store.linkedDocuments(roles);
            meta.putAll(linked);
            for (String match : List.of("symbol", "path")) {
                for (Map.Entry<String, Map<String, Object>> e : linked.entrySet()) {
                    if (!allowed.contains(KnowledgeLinks.approval(e.getValue())) || !matches(match, e.getValue(), request.repoId(),
                            symbols, paths)) {
                        continue;
                    }
                    for (DocumentStore.LinkedPart part : store.readableLinkedParts(e.getKey(), roles)) {
                        if (part.metadata() == null || matches(match, part.metadata(), request.repoId(), symbols, paths)) {
                            ranked.add(new Candidate(e.getKey(), match, part.sectionPath(), part.content(), 1.0,
                                    part.metadata()));
                        }
                    }
                }
            }
        }
        if (intent != null) {
            List<RetrievedChunk> hits = retrieve.retrieve(intent, INTENT_TOP_K, roles,
                    Map.of(KnowledgeLinks.APPROVAL, String.join(",", allowed)));
            List<String> missing = hits.stream().map(RetrievedChunk::source).filter(d -> !meta.containsKey(d))
                    .distinct().toList();
            meta.putAll(store.documentMetadata(missing));
            for (RetrievedChunk h : hits) {
                if (allowed.contains(KnowledgeLinks.approval(meta.get(h.source())))) {
                    ranked.add(new Candidate(h.source(), "intent", null, h.text(), h.score()));
                }
            }
        }

        String repoState = repoState(request.repoId());
        Set<String> seen = new HashSet<>();
        List<Section> sections = new ArrayList<>();
        String worst = FRESH;
        Map<String, String> docVersions = new LinkedHashMap<>();
        int used = 0;
        List<Candidate> fitting = new ArrayList<>();
        List<Candidate> skipped = new ArrayList<>();
        for (Candidate c : ranked) {
            if (!seen.add(c.docId() + "\u0000" + c.text())) {
                continue;
            }
            int cost = TokenEstimate.count(c.text());
            if (used + cost > budget) {
                skipped.add(c);
                continue;
            }
            used += cost;
            fitting.add(c);
        }
        Candidate cut = null;
        String cutText = null;
        if (!skipped.isEmpty() && budget - used >= MIN_SECTION_TOKENS) {
            cut = skipped.get(0);
            cutText = truncate(cut.text(), budget - used);
        }
        int omitted = skipped.size() - (cut == null ? 0 : 1);
        for (Candidate c : ranked) {
            boolean isCut = c == cut;
            if (!isCut && !fitting.contains(c)) {
                continue;
            }
            Map<String, Object> m = meta.getOrDefault(c.docId(), Map.of());
            String version = docVersions.computeIfAbsent(c.docId(), id -> versions.find(id)
                    .map(v -> v.docHash().substring(0, Math.min(12, v.docHash().length()))).orElse(null));
            Object type = m.get(KnowledgeLinks.DOC_TYPE);
            String[] st = staleness(c.sectionMeta() != null ? c.sectionMeta() : m, repoState);   // per section
            worst = worse(worst, st[0]);
            sections.add(new Section(c.docId(), version, KnowledgeLinks.approval(m), type == null ? null
                    : String.valueOf(type), st[0], st[1], c.matchedBy(), c.docId(), c.sectionPath(),
                    isCut ? cutText : c.text(), c.score(), isCut));
        }
        return new Response(request.repoId(), request.revision(), sections, omitted,
                sections.isEmpty() ? UNVERIFIED : worst);
    }

    static final int MIN_SECTION_TOKENS = 32;

    /** Longest prefix within {@code max} tokens ending at a line or sentence boundary, else at a whole word. */
    static String truncate(String text, int max) {
        String best = null;
        String word = null;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            boolean boundary = ch == '\n' || (ch == '.' || ch == '!' || ch == '?')
                    && (i + 1 == text.length() || Character.isWhitespace(text.charAt(i + 1)));
            boolean space = Character.isWhitespace(ch);
            if (!boundary && !space) {
                continue;
            }
            String prefix = (boundary && ch != '\n' ? text.substring(0, i + 1) : text.substring(0, i)).stripTrailing();
            if (TokenEstimate.count(prefix) > max) {
                break;
            }
            if (boundary) {
                best = prefix;
            }
            word = prefix;
        }
        return best != null ? best : word != null ? word : "";
    }

    private static final List<String> ORDER = List.of(FRESH, UNVERIFIED, KnowledgeLinks.POTENTIALLY_STALE);

    private static String worse(String a, String b) {
        return ORDER.indexOf(b) > ORDER.indexOf(a) ? b : a;
    }

    private static boolean matches(String kind, Map<String, Object> meta, String repoId, List<String> symbols,
                                   List<String> paths) {
        if (kind.equals("symbol")) {
            List<String> linked = KnowledgeLinks.list(meta, KnowledgeLinks.SYMBOLS);
            return symbols.stream().anyMatch(t -> linked.stream().anyMatch(l -> KnowledgeLinks.symbolMatches(l, t, repoId)));
        }
        List<String> globs = KnowledgeLinks.list(meta, KnowledgeLinks.PATHS);
        return paths.stream().anyMatch(p -> globs.stream().anyMatch(g -> KnowledgeLinks.pathMatches(g, p)));
    }

    private static List<String> clean(List<String> in) {
        return in == null ? List.of() : in.stream().filter(s -> s != null && !s.isBlank()).map(String::strip).toList();
    }
}
