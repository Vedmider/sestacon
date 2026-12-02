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
    static final String NO_DRIFT = "drift_reconciliation_not_enabled";
    private static final int DEFAULT_BUDGET = 2000;
    private static final int MAX_BUDGET = 20000;
    private static final int INTENT_TOP_K = 10;

    private final DocumentStore store;
    private final DocumentVersionStore versions;
    private final RetrieveUseCase retrieve;

    public ResolveContextService(DocumentStore store, DocumentVersionStore versions, RetrieveUseCase retrieve) {
        this.store = store;
        this.versions = versions;
        this.retrieve = retrieve;
    }

    private record Candidate(String docId, String matchedBy, String sectionPath, String text, double score) {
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
                    if (!allowed.contains(KnowledgeLinks.approval(e.getValue())) || !matches(match, e.getValue(),
                            symbols, paths)) {
                        continue;
                    }
                    for (DocumentContent.Part part : store.readableParts(e.getKey(), roles)) {
                        ranked.add(new Candidate(e.getKey(), match, part.sectionPath(), part.content(), 1.0));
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

        Set<String> seen = new HashSet<>();
        Map<String, String> docVersions = new LinkedHashMap<>();
        List<Section> sections = new ArrayList<>();
        int used = 0;
        int omitted = 0;
        for (Candidate c : ranked) {
            if (!seen.add(c.docId() + "\u0000" + c.text())) {
                continue;
            }
            int cost = TokenEstimate.count(c.text());
            if (used + cost > budget) {
                omitted++;
                continue;
            }
            used += cost;
            Map<String, Object> m = meta.getOrDefault(c.docId(), Map.of());
            String version = docVersions.computeIfAbsent(c.docId(), id -> versions.find(id)
                    .map(v -> v.docHash().substring(0, Math.min(12, v.docHash().length()))).orElse(null));
            Object type = m.get(KnowledgeLinks.DOC_TYPE);
            sections.add(new Section(c.docId(), version, KnowledgeLinks.approval(m), type == null ? null
                    : String.valueOf(type), UNVERIFIED, NO_DRIFT, c.matchedBy(), c.docId(), c.sectionPath(),
                    c.text(), c.score()));
        }
        return new Response(request.repoId(), request.revision(), sections, omitted, UNVERIFIED);
    }

    private static boolean matches(String kind, Map<String, Object> meta, List<String> symbols, List<String> paths) {
        if (kind.equals("symbol")) {
            List<String> linked = KnowledgeLinks.list(meta, KnowledgeLinks.SYMBOLS);
            return symbols.stream().anyMatch(t -> linked.stream().anyMatch(l -> KnowledgeLinks.symbolMatches(l, t)));
        }
        List<String> globs = KnowledgeLinks.list(meta, KnowledgeLinks.PATHS);
        return paths.stream().anyMatch(p -> globs.stream().anyMatch(g -> KnowledgeLinks.pathMatches(g, p)));
    }

    private static List<String> clean(List<String> in) {
        return in == null ? List.of() : in.stream().filter(s -> s != null && !s.isBlank()).map(String::strip).toList();
    }
}
