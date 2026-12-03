package io.github.vedmider.sestacon.domain.port.out;

import io.github.vedmider.sestacon.domain.model.DocumentChunk;
import io.github.vedmider.sestacon.domain.model.RetrievedChunk;

import java.util.List;

/** Outbound port for persisting and similarity-searching document chunks. */
public interface DocumentStore {

    void add(List<DocumentChunk> chunks);

    List<RetrievedChunk> search(String query, int topK);

    /**
     * Retrieves with role-based access control: only chunks whose {@code aclTags} are
     * {@code "public"} or intersect {@code roles} may be returned. Stores that cannot
     * enforce RBAC ignore {@code roles} and fall back to the plain search.
     */
    default List<RetrievedChunk> search(String query, int topK, List<String> roles) {
        return search(query, topK);
    }

    /**
     * Retrieves with RBAC and an optional exact-match metadata filter (every key/value in
     * {@code metadataFilter} must be present on a chunk's metadata). Stores that cannot filter on
     * metadata ignore it and fall back to the RBAC search.
     */
    default List<RetrievedChunk> search(String query, int topK, List<String> roles,
                                        java.util.Map<String, String> metadataFilter) {
        return search(query, topK, roles);
    }

    /**
     * Deletes every chunk of {@code documentId}, enforcing <b>all-or-nothing</b> RBAC: the delete
     * proceeds only if {@code roles} (plus {@code "public"}) cover <i>all</i> chunks of the document.
     * If any chunk is not visible to the caller, nothing is deleted and
     * {@link DeleteNotPermittedException} is thrown. Deleting a non-existent id is a no-op (0).
     *
     * @return number of chunks removed (0 if the id did not exist)
     */
    /**
     * Estimated token size of the full source document {@code documentId} (the sum over all its
     * stored chunks). Lets a caller credit the whole-document read avoided by using a grounded
     * chunk. Stores that cannot compute it return 0.
     */
    default int sourceTokens(String documentId) {
        return 0;
    }

    int deleteByDocumentId(String documentId, List<String> roles);

    /**
     * The whole document in ingestion order, all-or-nothing under RBAC: empty when the id is unknown OR any
     * of its chunks is hidden from {@code roles} (so existence of a restricted document is never revealed).
     * Stores that cannot read a document back return empty.
     */
    default java.util.Optional<io.github.vedmider.sestacon.domain.model.DocumentContent> documentContent(
            String documentId, List<String> roles) {
        return java.util.Optional.empty();
    }

    /**
     * Whether {@code roles} (plus {@code "public"}) may read document {@code documentId} as a whole:
     * true iff the document exists and <i>every</i> chunk is visible to the caller (same all-or-nothing
     * bar as delete). Used to ACL-gate whole-document metadata (e.g. version identity) so a restricted
     * document is indistinguishable from an unknown one. Stores that cannot enforce RBAC return true.
     */
    default boolean isReadable(String documentId, List<String> roles) {
        return true;
    }

    /**
     * Atomically replaces each document in {@code chunks}: for every distinct {@code documentId}
     * present, its existing chunks are deleted (all-or-nothing RBAC) and the new chunks inserted,
     * in a single transaction. This is the supersession primitive — re-ingesting a document id
     * overwrites it rather than appending duplicates.
     */
    void replace(List<DocumentChunk> chunks, List<String> roles);

    /** Thrown when a caller's roles do not cover every chunk of a document they tried to delete. */
    class DeleteNotPermittedException extends RuntimeException {
        public DeleteNotPermittedException(String documentId) {
            super("insufficient roles to delete all chunks of document: " + documentId);
        }
    }

    /** Serialize writers of these documents until the caller's transaction ends (diff, replace and record stay atomic). */
    default void lockDocuments(java.util.Collection<String> documentIds) {
    }

    /** Metadata of the first chunk of each document (S4.6); documents without chunks are absent. */
    default java.util.Map<String, java.util.Map<String, Object>> documentMetadata(
            java.util.Collection<String> documentIds) {
        return java.util.Map.of();
    }

    /** First-chunk metadata of every document that declares symbol or path links and has a chunk readable by roles. */
    default java.util.Map<String, java.util.Map<String, Object>> linkedDocuments(List<String> roles) {
        return java.util.Map.of();
    }

    /** First-chunk metadata of every document with symbol links, ignoring RBAC: system reconciliation only (S4.8). */
    default java.util.Map<String, java.util.Map<String, Object>> symbolLinkedDocumentsForReconciliation() {
        return java.util.Map.of();
    }

    /** Every chunk of a document as stored, in order, ignoring RBAC: version bookkeeping only (dylext S5.25). */
    default List<io.github.vedmider.sestacon.domain.model.DocumentChunk> storedChunks(String documentId) {
        return List.of();
    }

    /** One chunk with symbol links, for per-section reconciliation (dylext S5.25). */
    record LinkedChunk(long id, String documentId, java.util.Map<String, Object> metadata) {
    }

    /** Every chunk with symbol links, ignoring RBAC: system reconciliation only. */
    default List<LinkedChunk> symbolLinkedChunksForReconciliation() {
        return symbolLinkedDocumentsForReconciliation().entrySet().stream()
                .map(e -> new LinkedChunk(-1, e.getKey(), e.getValue())).toList();
    }

    /** Merges {@code values} into one chunk's metadata ({@code id < 0}: every chunk of the document). */
    default int mergeChunkMetadata(long chunkId, String documentId, java.util.Map<String, Object> values) {
        return mergeMetadata(documentId, values);
    }

    /** Merges {@code values} into the metadata of every chunk of a document (S4.8). */
    default int mergeMetadata(String documentId, java.util.Map<String, Object> values) {
        return 0;
    }

    /** Distinct ACL tags over a document's chunks (S4.7). */
    default List<String> aclOf(String documentId) {
        return List.of();
    }

    /** Sets approvalStatus on every chunk; DeleteNotPermittedException when roles do not cover all of them (S4.7). */
    default int updateApproval(String documentId, String status, List<String> roles) {
        throw new UnsupportedOperationException("approval lifecycle needs the hybrid store");
    }

    /** First-chunk metadata of fully readable documents whose status is in {@code statuses} (S4.7). */
    default java.util.Map<String, java.util.Map<String, Object>> listDocuments(List<String> statuses,
                                                                            List<String> roles) {
        return java.util.Map.of();
    }

    /** A readable chunk with its own metadata, so links can be matched per section (dylext S5.25). */
    record LinkedPart(String sectionPath, String content, java.util.Map<String, Object> metadata) {
    }

    default List<LinkedPart> readableLinkedParts(String documentId, List<String> roles) {
        return readableParts(documentId, roles).stream().map(p -> new LinkedPart(p.sectionPath(), p.content(), null))
                .toList();
    }

    /** The chunks of a document readable by roles, in document order (S4.6). */
    default List<io.github.vedmider.sestacon.domain.model.DocumentContent.Part> readableParts(String documentId,
                                                                                        List<String> roles) {
        return List.of();
    }
}
