package io.github.vedmider.sestacon.application;

import io.github.vedmider.sestacon.domain.model.KnowledgeLinks;
import io.github.vedmider.sestacon.domain.port.in.IndexEventUseCase;
import io.github.vedmider.sestacon.domain.port.out.AnswerCache;
import io.github.vedmider.sestacon.domain.port.out.DocumentStore;
import io.github.vedmider.sestacon.domain.port.out.DriftStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Re-binds renamed symbol links, marks affected documents potentially stale, tracks watermarks (S4.8). */
@Service
public class IndexEventService implements IndexEventUseCase {

    static final String TYPE = "repo.index.updated";

    private final DocumentStore store;
    private final DriftStore drift;
    private final AnswerCache answerCache;

    public IndexEventService(DocumentStore store, DriftStore drift, AnswerCache answerCache) {
        this.store = store;
        this.drift = drift;
        this.answerCache = answerCache;
    }

    @Override
    @Transactional
    public Result consume(Event e) {
        if (e == null || blank(e.eventId()) || blank(e.repoId()) || blank(e.snapshotId()) || blank(e.revision())
                || !TYPE.equals(e.type())) {
            throw new IllegalArgumentException("event needs type " + TYPE + ", eventId, repoId, snapshotId, revision");
        }
        if (!drift.recordEvent(e.sourceOrDefault(), e.eventId(), e.seq(), e.repoId())) {
            return new Result(e.eventId(), "duplicate", 0, 0, false);
        }
        boolean gap = drift.watermark(e.repoId())
                .map(w -> !Objects.equals(w.lastSnapshotId(), e.previousSnapshotId()))
                .orElse(e.previousSnapshotId() != null);
        int marked = 0;
        int rebound = 0;
        for (Map.Entry<String, Map<String, Object>> doc : store.symbolLinkedDocumentsForReconciliation().entrySet()) {
            List<String> links = KnowledgeLinks.list(doc.getValue(), KnowledgeLinks.SYMBOLS);
            List<String> updated = new ArrayList<>(links);
            List<String> reasons = new ArrayList<>();
            for (Rename r : e.renamed() == null ? List.<Rename>of() : e.renamed()) {
                for (int i = 0; i < updated.size(); i++) {
                    String link = updated.get(i);
                    if (r.from() != null && r.to() != null && KnowledgeLinks.symbolMatches(link, r.from(), e.repoId())) {
                        updated.set(i, rebind(link, r.from(), r.to()));
                        reasons.add("symbol renamed: " + r.from() + " -> " + r.to());
                    }
                }
            }
            reasons.addAll(hits(links, e.removed(), e.repoId(), "symbol removed: "));
            reasons.addAll(hits(links, e.changed(), e.repoId(), "symbol changed: "));
            if (e.truncated() && links.stream().anyMatch(l -> l.startsWith(e.repoId() + ":")
                    || l.startsWith("repo://" + e.repoId() + "/"))) {
                reasons.add("change set truncated");
            }
            if (reasons.isEmpty()) {
                continue;
            }
            Map<String, Object> set = new LinkedHashMap<>();
            set.put(KnowledgeLinks.STALENESS, KnowledgeLinks.POTENTIALLY_STALE);
            set.put(KnowledgeLinks.STALE_REASON, String.join("; ", reasons));
            if (!updated.equals(links)) {
                set.put(KnowledgeLinks.SYMBOLS, updated);
                rebound++;
            }
            store.mergeMetadata(doc.getKey(), set);
            marked++;
        }
        drift.saveWatermark(new DriftStore.Watermark(e.repoId(), e.seq(), e.snapshotId(), e.revision(), gap));
        if (marked > 0) {
            answerCache.invalidateAll();
        }
        return new Result(e.eventId(), "processed", marked, rebound, gap);
    }

    /** A full-id link follows the new id; a bare simple-name link follows the new simple name. */
    private static String rebind(String link, String from, String to) {
        boolean bare = KnowledgeLinks.simpleName(link).equals(link);
        return link.equals(from) || !bare ? to : KnowledgeLinks.simpleName(to);
    }

    private static List<String> hits(List<String> links, List<String> ids, String repo, String prefix) {
        List<String> out = new ArrayList<>();
        for (String id : ids == null ? List.<String>of() : ids) {
            if (id != null && links.stream().anyMatch(l -> KnowledgeLinks.symbolMatches(l, id, repo))) {
                out.add(prefix + id);
            }
        }
        return out;
    }

    @Override
    public long lastSeq(String source) {
        return drift.lastSeq(source == null || source.isBlank() ? DriftStore.DEFAULT_SOURCE : source);
    }

    @Override
    public Map<String, Long> sourceCursors() {
        return drift.sourceCursors();
    }

    @Override
    public Map<String, DriftStore.Watermark> watermarks() {
        return drift.watermarks();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
