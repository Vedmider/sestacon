package io.github.vedmider.sestacon.application;

import io.github.vedmider.sestacon.domain.model.KnowledgeLinks;
import io.github.vedmider.sestacon.domain.port.in.DocumentIngestionUseCase;
import io.github.vedmider.sestacon.domain.port.in.DocumentLifecycleUseCase;
import io.github.vedmider.sestacon.domain.port.out.AnswerCache;
import io.github.vedmider.sestacon.domain.port.out.DocumentStore;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** save/update working drafts and promote documents between approved, working and historical (S4.7). */
@Service
public class DocumentLifecycleService implements DocumentLifecycleUseCase {

    private static final Set<String> ALLOWED = Set.of("working>approved", "working>historical", "approved>historical");

    private final DocumentStore store;
    private final DocumentIngestionUseCase ingestion;
    private final AnswerCache answerCache;

    public DocumentLifecycleService(DocumentStore store, DocumentIngestionUseCase ingestion, AnswerCache answerCache) {
        this.store = store;
        this.ingestion = ingestion;
        this.answerCache = answerCache;
    }

    @Override
    @Transactional
    public Map<String, Object> saveWorking(String documentId, Draft draft, boolean create, List<String> roles) {
        if (draft == null || draft.content() == null || draft.content().isBlank()) {
            throw new IllegalArgumentException("content must not be blank");
        }
        store.lockDocuments(List.of(documentId));
        Map<String, Object> existing = store.documentMetadata(List.of(documentId)).get(documentId);
        if (create && existing != null) {
            throw new Conflict("document id already exists: " + documentId);
        }
        if (!create) {
            if (existing == null || !store.isReadable(documentId, roles)) {
                throw new NotFound(documentId);
            }
            if (!KnowledgeLinks.WORKING.equals(KnowledgeLinks.approval(existing))) {
                throw new Conflict("document is " + KnowledgeLinks.approval(existing)
                        + ", not a working draft; save a new draft with supersedes=" + documentId);
            }
        }
        Map<String, Object> knowledge = new LinkedHashMap<>();
        knowledge.put(KnowledgeLinks.APPROVAL, KnowledgeLinks.WORKING);
        put(knowledge, KnowledgeLinks.SYMBOLS, KnowledgeLinks.split(draft.symbols()));
        put(knowledge, KnowledgeLinks.PATHS, KnowledgeLinks.split(draft.paths()));
        if (draft.docType() != null && !draft.docType().isBlank()) {
            knowledge.put(KnowledgeLinks.DOC_TYPE, draft.docType().strip());
        }
        if (draft.supersedes() != null && !draft.supersedes().isBlank()) {
            knowledge.put(KnowledgeLinks.SUPERSEDES, draft.supersedes().strip());
        }
        List<String> acl = draft.aclTags() != null && !draft.aclTags().isEmpty() ? draft.aclTags()
                : create ? List.of() : store.aclOf(documentId);   // an update keeps the draft's ACL unless given
        var result = ingestion.ingestWithVersion(documentId, draft.content().getBytes(StandardCharsets.UTF_8),
                acl, "working", knowledge);
        answerCache.invalidateAll();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("documentId", documentId);
        out.put("approvalStatus", KnowledgeLinks.WORKING);
        out.put("chunks", result.chunks());
        out.put("change", result.diff().status().name());
        return out;
    }

    @Override
    @Transactional
    public Transition promote(String documentId, String to, List<String> roles) {
        String target = to == null || to.isBlank() ? KnowledgeLinks.APPROVED : to.strip().toLowerCase();
        if (!KnowledgeLinks.STATUSES.contains(target)) {
            throw new IllegalArgumentException("to must be one of " + KnowledgeLinks.STATUSES);
        }
        store.lockDocuments(List.of(documentId));
        Map<String, Object> meta = store.documentMetadata(List.of(documentId)).get(documentId);
        if (meta == null || !store.isReadable(documentId, roles)) {
            throw new NotFound(documentId);
        }
        String from = KnowledgeLinks.approval(meta);
        if (!ALLOWED.contains(from + ">" + target)) {
            throw new Conflict("cannot move a document from " + from + " to " + target);
        }
        String superseded = null;
        Object sup = meta.get(KnowledgeLinks.SUPERSEDES);
        if (KnowledgeLinks.APPROVED.equals(target) && sup != null) {
            String other = String.valueOf(sup);
            Map<String, Object> otherMeta = store.documentMetadata(List.of(other)).get(other);
            if (otherMeta != null && KnowledgeLinks.APPROVED.equals(KnowledgeLinks.approval(otherMeta))) {
                if (!store.isReadable(other, roles)) {
                    throw new NotFound(documentId);   // opaque: do not reveal the restricted superseded doc
                }
                store.updateApproval(other, KnowledgeLinks.HISTORICAL, roles);
                superseded = other;
            }
        }
        try {
            store.updateApproval(documentId, target, roles);
        } catch (DocumentStore.DeleteNotPermittedException e) {
            throw new NotFound(documentId);
        }
        String by = String.join(",", roles == null ? List.of() : roles);
        recorded(documentId, from, target, by);
        if (superseded != null) {
            recorded(superseded, KnowledgeLinks.APPROVED, KnowledgeLinks.HISTORICAL, by);
        }
        answerCache.invalidateAll();
        return new Transition(documentId, from, target, superseded);
    }

    private io.github.vedmider.sestacon.domain.port.out.DocumentVersionStore versions;
    private io.github.vedmider.sestacon.domain.port.out.TransitionStore transitions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setStores(io.github.vedmider.sestacon.domain.port.out.DocumentVersionStore versions,
                   io.github.vedmider.sestacon.domain.port.out.TransitionStore transitions) {
        this.versions = versions;
        this.transitions = transitions;
    }

    // S5.25: the version store must describe the promoted state, or an identical re-ingest looks like a change.
    private void recorded(String documentId, String from, String to, String by) {
        if (versions != null) {
            java.util.LinkedHashMap<String, String> sections = new java.util.LinkedHashMap<>();
            long size = 0;
            int i = 0;
            // chunk ingest keys sections "<ordinal>:<path>", file ingest by path: keep the document's own scheme
            boolean ordinal = versions.find(documentId).map(v -> !v.sectionHashes().isEmpty()
                    && v.sectionHashes().keySet().stream().allMatch(k -> k.matches("\\d+:.*"))).orElse(true);
            for (io.github.vedmider.sestacon.domain.model.DocumentChunk c : store.storedChunks(documentId)) {
                sections.put(ordinal ? i++ + ":" + c.sectionPath() : c.sectionPath(), io.github.vedmider.sestacon.domain.model.ContentHash
                        .ofSection(c.content(), c.aclTags(), c.metadata()));
                size += c.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            }
            if (!sections.isEmpty()) {
                versions.record(documentId, io.github.vedmider.sestacon.domain.model.ContentHash.ofChunks(
                        new java.util.ArrayList<>(sections.values())), size, sections);
            }
        }
        if (transitions != null) {
            transitions.record(documentId, from, to, by);
        }
    }

    @Override
    public List<Map<String, Object>> transitions(String documentId, List<String> roles) {
        if (store.documentMetadata(List.of(documentId)).get(documentId) == null || !store.isReadable(documentId, roles)) {
            throw new NotFound(documentId);
        }
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        if (transitions != null) {
            for (var r : transitions.list(documentId)) {
                Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put("from", r.from());
                m.put("to", r.to());
                m.put("by", r.by());
                m.put("at", r.at().toString());
                out.add(m);
            }
        }
        return out;
    }

    @Override
    public List<Map<String, Object>> list(List<String> statuses, List<String> roles) {
        List<String> wanted = statuses == null || statuses.isEmpty() ? List.of(KnowledgeLinks.WORKING) : statuses;
        List<Map<String, Object>> out = new ArrayList<>();
        store.listDocuments(wanted, roles).forEach((id, m) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("documentId", id);
            row.put("approvalStatus", KnowledgeLinks.approval(m));
            row.put("docType", m.get(KnowledgeLinks.DOC_TYPE));
            row.put("supersedes", m.get(KnowledgeLinks.SUPERSEDES));
            out.add(row);
        });
        return out;
    }

    private static void put(Map<String, Object> m, String key, List<String> values) {
        if (!values.isEmpty()) {
            m.put(key, values);
        }
    }
}
