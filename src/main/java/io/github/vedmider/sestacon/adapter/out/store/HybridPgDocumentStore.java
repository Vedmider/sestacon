package io.github.vedmider.sestacon.adapter.out.store;

import io.github.vedmider.sestacon.domain.model.DocumentChunk;
import io.github.vedmider.sestacon.domain.model.RetrievedChunk;
import io.github.vedmider.sestacon.domain.port.out.DocumentStore;
import io.github.vedmider.sestacon.domain.port.out.EmbeddingProvider;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Hybrid {@link DocumentStore} that fuses, in a single SQL round-trip:
 * <ul>
 *   <li>dense-vector similarity (pgvector {@code <=>} cosine distance),</li>
 *   <li>exact lexical full-text search (PostgreSQL {@code tsvector}/{@code tsquery}),</li>
 *   <li>RBAC filtering ({@code allowed_roles && caller_roles}) applied before ranking, and</li>
 *   <li>Reciprocal Rank Fusion of the two ranked lists.</li>
 * </ul>
 * It reads/writes the {@code rag_chunks} table (created by Flyway migration {@code V2})
 * and embeds content/queries via {@link EmbeddingProvider}.
 */
public class HybridPgDocumentStore implements DocumentStore {

    private static final Pattern SAFE_IDENT = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]*");

    private final JdbcTemplate jdbc;
    private final EmbeddingProvider embeddings;
    private final ObjectMapper objectMapper;
    private final int rrfK;
    private final String tsConfig;
    private final boolean lexical;

    public HybridPgDocumentStore(JdbcTemplate jdbc, EmbeddingProvider embeddings,
                                 ObjectMapper objectMapper, int rrfK, String textSearchConfig) {
        this(jdbc, embeddings, objectMapper, rrfK, textSearchConfig, true);
    }

    /** {@code lexical=false} is retrieval mode {@code vector}: the full-text arm is off (S5.12). */
    public HybridPgDocumentStore(JdbcTemplate jdbc, EmbeddingProvider embeddings,
                                 ObjectMapper objectMapper, int rrfK, String textSearchConfig, boolean lexical) {
        this.lexical = lexical;
        this.jdbc = jdbc;
        this.embeddings = embeddings;
        this.objectMapper = objectMapper;
        this.rrfK = rrfK;
        this.tsConfig = SAFE_IDENT.matcher(textSearchConfig).matches() ? textSearchConfig : "english";
    }

    public boolean lexical() {
        return lexical;
    }

    static final String INSERT_CHUNK = """
            INSERT INTO rag_chunks (document_id, section_path, content, metadata,
                                    allowed_roles, embedding)
            VALUES (?, ?, ?, ?::jsonb, ?::text[], ?::vector)""";
    static final int EMBED_BATCH = 32;

    // dylext S5.31 UC-G31.5: one embedding call and one insert batch per EMBED_BATCH chunks
    @Override
    public void add(List<DocumentChunk> chunks) {
        for (int from = 0; from < chunks.size(); from += EMBED_BATCH) {
            List<DocumentChunk> part = chunks.subList(from, Math.min(chunks.size(), from + EMBED_BATCH));
            List<float[]> vectors = embeddings.embedAll(part.stream().map(DocumentChunk::content).toList());
            List<Object[]> rows = new ArrayList<>();
            for (int i = 0; i < part.size(); i++) {
                DocumentChunk c = part.get(i);
                rows.add(new Object[] {c.documentId(), c.sectionPath(), c.content(), toJson(withTokenCount(c)),
                        toPgArray(c.aclTags()), toVector(vectors.get(i))});
            }
            jdbc.batchUpdate(INSERT_CHUNK, rows);
        }
    }

    @Override
    public java.util.Map<String, java.util.Map<String, Object>> documentMetadata(
            java.util.Collection<String> documentIds) {
        java.util.Map<String, java.util.Map<String, Object>> out = new java.util.LinkedHashMap<>();
        if (documentIds.isEmpty()) {
            return out;
        }
        jdbc.query("""
                SELECT DISTINCT ON (document_id) document_id, metadata::text AS metadata FROM rag_chunks
                WHERE document_id = ANY(?::text[]) ORDER BY document_id, id""",
                (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                        out.put(rs.getString("document_id"), fromJson(rs.getString("metadata"))),
                toPgArray(new ArrayList<>(documentIds)));
        return out;
    }

    @Override
    public java.util.Map<String, java.util.Map<String, Object>> linkedDocuments(List<String> roles) {
        java.util.Map<String, java.util.Map<String, Object>> out = new java.util.LinkedHashMap<>();
        jdbc.query("""
                SELECT document_id, metadata::text AS metadata FROM rag_chunks
                WHERE (metadata ?? 'symbols' OR metadata ?? 'paths') AND allowed_roles && ?::text[]
                ORDER BY document_id, id""",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> mergeLinks(out,
                        rs.getString("document_id"), fromJson(rs.getString("metadata"))),
                toPgArray(withPublic(roles)));
        return out;
    }

    // Document metadata = its first linked chunk's, with the symbols/paths of every chunk (S5.25: per-section links).
    private static void mergeLinks(java.util.Map<String, java.util.Map<String, Object>> out, String doc,
                                   java.util.Map<String, Object> chunk) {
        java.util.Map<String, Object> m = out.computeIfAbsent(doc, d -> new java.util.LinkedHashMap<>(chunk));
        for (String key : List.of(io.github.vedmider.sestacon.domain.model.KnowledgeLinks.SYMBOLS, "paths")) {
            java.util.LinkedHashSet<String> all = new java.util.LinkedHashSet<>(
                    io.github.vedmider.sestacon.domain.model.KnowledgeLinks.list(m, key));
            all.addAll(io.github.vedmider.sestacon.domain.model.KnowledgeLinks.list(chunk, key));
            if (!all.isEmpty()) {
                m.put(key, new ArrayList<>(all));
            }
        }
    }

    @Override
    public List<LinkedPart> readableLinkedParts(String documentId, List<String> roles) {
        return jdbc.query("""
                SELECT section_path, content, metadata::text AS metadata FROM rag_chunks
                WHERE document_id = ? AND allowed_roles && ?::text[] ORDER BY id""",
                (rs, i) -> new LinkedPart(rs.getString("section_path"), rs.getString("content"),
                        fromJson(rs.getString("metadata"))),
                documentId, toPgArray(withPublic(roles)));
    }

    @Override
    public List<io.github.vedmider.sestacon.domain.model.DocumentContent.Part> readableParts(String documentId,
                                                                                         List<String> roles) {
        return jdbc.query("""
                SELECT section_path, content FROM rag_chunks
                WHERE document_id = ? AND allowed_roles && ?::text[] ORDER BY id""",
                (rs, i) -> new io.github.vedmider.sestacon.domain.model.DocumentContent.Part(
                        rs.getString("section_path"), rs.getString("content")),
                documentId, toPgArray(withPublic(roles)));
    }

    @Override
    public java.util.Map<String, java.util.Map<String, Object>> symbolLinkedDocumentsForReconciliation() {
        java.util.Map<String, java.util.Map<String, Object>> out = new java.util.LinkedHashMap<>();
        jdbc.query("""
                SELECT DISTINCT ON (document_id) document_id, metadata::text AS metadata FROM rag_chunks
                WHERE metadata ?? 'symbols' ORDER BY document_id, id""",
                (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                        out.put(rs.getString("document_id"), fromJson(rs.getString("metadata"))));
        return out;
    }

    @Override
    public List<io.github.vedmider.sestacon.domain.model.DocumentChunk> storedChunks(String documentId) {
        return jdbc.query("SELECT section_path, content, metadata::text AS metadata, allowed_roles FROM rag_chunks "
                        + "WHERE document_id = ? ORDER BY id",
                (rs, i) -> new io.github.vedmider.sestacon.domain.model.DocumentChunk(documentId,
                        rs.getString("section_path"), rs.getString("content"), fromJson(rs.getString("metadata")),
                        java.util.Arrays.asList((String[]) rs.getArray("allowed_roles").getArray())), documentId);
    }

    @Override
    public List<LinkedChunk> symbolLinkedChunksForReconciliation() {
        return jdbc.query("SELECT id, document_id, metadata::text AS metadata FROM rag_chunks "
                        + "WHERE metadata ?? 'symbols' ORDER BY document_id, id",
                (rs, i) -> new LinkedChunk(rs.getLong("id"), rs.getString("document_id"),
                        fromJson(rs.getString("metadata"))));
    }

    @Override
    public int mergeChunkMetadata(long chunkId, String documentId, java.util.Map<String, Object> values) {
        return chunkId < 0 ? mergeMetadata(documentId, values)
                : jdbc.update("UPDATE rag_chunks SET metadata = metadata || ?::jsonb WHERE id = ?", toJson(values), chunkId);
    }

    @Override
    public int mergeMetadata(String documentId, java.util.Map<String, Object> values) {
        return jdbc.update("UPDATE rag_chunks SET metadata = metadata || ?::jsonb WHERE document_id = ?",
                toJson(values), documentId);
    }

    @Override
    public List<String> aclOf(String documentId) {
        return jdbc.queryForList("""
                SELECT DISTINCT unnest(allowed_roles) FROM rag_chunks WHERE document_id = ? ORDER BY 1""",
                String.class, documentId);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public int updateApproval(String documentId, String status, List<String> roles) {
        String callerRoles = toPgArray(withPublic(roles));
        Integer hidden = jdbc.queryForObject("""
                SELECT count(*) FROM rag_chunks
                WHERE document_id = ? AND NOT (allowed_roles && ?::text[])""",
                Integer.class, documentId, callerRoles);
        if (hidden != null && hidden > 0) {
            throw new DeleteNotPermittedException(documentId);
        }
        return jdbc.update("""
                UPDATE rag_chunks SET metadata = jsonb_set(metadata, '{approvalStatus}', to_jsonb(?::text))
                WHERE document_id = ?""", status, documentId);
    }

    @Override
    public java.util.Map<String, java.util.Map<String, Object>> listDocuments(List<String> statuses,
                                                                           List<String> roles) {
        java.util.Map<String, java.util.Map<String, Object>> out = new java.util.LinkedHashMap<>();
        jdbc.query("""
                SELECT DISTINCT ON (document_id) document_id, metadata::text AS metadata FROM rag_chunks
                WHERE allowed_roles && ?::text[]
                  AND COALESCE(metadata->>'approvalStatus', 'approved') = ANY(?::text[])
                  AND COALESCE(metadata->>'corpus', 'knowledge') = 'knowledge'
                ORDER BY document_id, id""",
                (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                        out.put(rs.getString("document_id"), fromJson(rs.getString("metadata"))),
                toPgArray(withPublic(roles)), toPgArray(statuses));
        out.keySet().removeIf(id -> !isReadable(id, roles));
        return out;
    }

    @SuppressWarnings("unchecked")
    private java.util.Map<String, Object> fromJson(String json) {
        try {
            return json == null ? java.util.Map.of() : objectMapper.readValue(json, java.util.Map.class);
        } catch (JsonProcessingException e) {
            return java.util.Map.of();
        }
    }

    @Override
    public void lockDocuments(java.util.Collection<String> documentIds) {
        for (String id : new java.util.TreeSet<>(documentIds)) {   // sorted: no lock-order deadlock between batches
            jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", id);
        }
    }

    @Override
    public int deleteByDocumentId(String documentId, List<String> roles) {
        String callerRoles = toPgArray(withPublic(roles));
        Integer hidden = jdbc.queryForObject("""
                SELECT count(*) FROM rag_chunks
                WHERE document_id = ? AND NOT (allowed_roles && ?::text[])""",
                Integer.class, documentId, callerRoles);
        if (hidden != null && hidden > 0) {
            throw new DeleteNotPermittedException(documentId);
        }
        return jdbc.update("DELETE FROM rag_chunks WHERE document_id = ?", documentId);
    }

    @Override
    public java.util.Optional<io.github.vedmider.sestacon.domain.model.DocumentContent> documentContent(
            String documentId, List<String> roles) {
        if (!isReadable(documentId, roles)) {
            return java.util.Optional.empty();
        }
        List<io.github.vedmider.sestacon.domain.model.DocumentContent.Part> parts = jdbc.query(
                "SELECT section_path, content FROM rag_chunks WHERE document_id = ? ORDER BY id",
                (rs, i) -> new io.github.vedmider.sestacon.domain.model.DocumentContent.Part(
                        rs.getString("section_path"), rs.getString("content")), documentId);
        return java.util.Optional.of(new io.github.vedmider.sestacon.domain.model.DocumentContent(documentId, parts));
    }

    @Override
    public boolean isReadable(String documentId, List<String> roles) {
        String callerRoles = toPgArray(withPublic(roles));
        Integer total = jdbc.queryForObject(
                "SELECT count(*) FROM rag_chunks WHERE document_id = ?", Integer.class, documentId);
        if (total == null || total == 0) {
            return false;   // unknown document — treated the same as a restricted one
        }
        Integer hidden = jdbc.queryForObject("""
                SELECT count(*) FROM rag_chunks
                WHERE document_id = ? AND NOT (allowed_roles && ?::text[])""",
                Integer.class, documentId, callerRoles);
        return hidden == null || hidden == 0;
    }

    @Override
    @org.springframework.transaction.annotation.Transactional
    public void replace(List<DocumentChunk> chunks, List<String> roles) {
        chunks.stream().map(DocumentChunk::documentId).distinct()
                .forEach(id -> deleteByDocumentId(id, roles));
        add(chunks);
    }

    @Override
    public List<RetrievedChunk> search(String query, int topK) {
        return search(query, topK, List.of());
    }

    @Override
    public List<RetrievedChunk> search(String query, int topK, List<String> roles) {
        return search(query, topK, roles, java.util.Map.of());
    }

    @Override
    public List<RetrievedChunk> search(String query, int topK, List<String> roles,
                                       java.util.Map<String, String> metadataFilter) {
        String queryVector = toVector(embeddings.embed(query));
        String callerRoles = toPgArray(withPublic(roles));
        int candidates = Math.max(topK * 5, 20);
        java.util.Map<String, String> rest = new java.util.LinkedHashMap<>(
                metadataFilter == null ? java.util.Map.of() : metadataFilter);
        String statuses = toPgArray(io.github.vedmider.sestacon.domain.model.KnowledgeLinks.split(List.of(
                rest.getOrDefault(io.github.vedmider.sestacon.domain.model.KnowledgeLinks.APPROVAL,
                        io.github.vedmider.sestacon.domain.model.KnowledgeLinks.APPROVED))));
        rest.remove(io.github.vedmider.sestacon.domain.model.KnowledgeLinks.APPROVAL);
        String corpus = rest.getOrDefault(io.github.vedmider.sestacon.domain.model.KnowledgeLinks.CORPUS,
                io.github.vedmider.sestacon.domain.model.KnowledgeLinks.KNOWLEDGE);
        rest.remove(io.github.vedmider.sestacon.domain.model.KnowledgeLinks.CORPUS);
        boolean filtered = !rest.isEmpty();
        String metaClause = " AND COALESCE(metadata->>'approvalStatus', 'approved') = ANY(?::text[])"
                + " AND COALESCE(metadata->>'corpus', 'knowledge') = ?"
                + (filtered ? " AND metadata @> ?::jsonb" : "");
        String metaJson = filtered ? metaToJson(rest) : null;

        String sql = """
                WITH vec AS (
                    SELECT id, document_id, content, embedding,
                           ROW_NUMBER() OVER (ORDER BY embedding <=> ?::vector) AS rnk
                    FROM rag_chunks
                    WHERE allowed_roles && ?::text[]
                          AND (metadata->>'extracted') IS DISTINCT FROM 'false'%1$s
                    ORDER BY embedding <=> ?::vector
                    LIMIT ?
                ),
                txt AS (
                    SELECT id, document_id, content, embedding,
                           ROW_NUMBER() OVER (ORDER BY ts_rank(content_tsv, q.query) DESC) AS rnk
                    FROM rag_chunks, websearch_to_tsquery('%2$s', ?) AS q(query)
                    WHERE %3$s AND allowed_roles && ?::text[] AND content_tsv @@ q.query
                          AND (metadata->>'extracted') IS DISTINCT FROM 'false'%1$s
                    ORDER BY ts_rank(content_tsv, q.query) DESC
                    LIMIT ?
                )
                SELECT COALESCE(v.document_id, t.document_id) AS document_id,
                       COALESCE(v.content, t.content) AS content,
                       1 - (COALESCE(v.embedding, t.embedding) <=> ?::vector) AS score
                FROM vec v FULL OUTER JOIN txt t ON v.id = t.id
                ORDER BY COALESCE(1.0 / (? + v.rnk), 0) + COALESCE(1.0 / (? + t.rnk), 0) DESC
                LIMIT ?
                """.formatted(metaClause, tsConfig, lexical ? "TRUE" : "FALSE");

        List<Object> args = new ArrayList<>();
        args.add(queryVector);
        args.add(callerRoles);
        args.add(statuses);
        args.add(corpus);
        if (filtered) {
            args.add(metaJson);
        }
        args.add(queryVector);
        args.add(candidates);
        args.add(query);
        args.add(callerRoles);
        args.add(statuses);
        args.add(corpus);
        if (filtered) {
            args.add(metaJson);
        }
        args.add(candidates);
        args.add(queryVector);   // final-SELECT cosine similarity
        args.add(rrfK);
        args.add(rrfK);
        args.add(topK);

        return jdbc.query(sql,
                (rs, i) -> new RetrievedChunk(rs.getString("content"),
                        rs.getString("document_id"), rs.getDouble("score")),
                args.toArray());
    }

    // Stored at ingest so a retrieval does not re-read and re-tokenize every chunk of a large hit document.
    private static java.util.Map<String, Object> withTokenCount(DocumentChunk c) {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>(c.metadata() == null ? java.util.Map.of() : c.metadata());
        m.put("tokens", io.github.vedmider.sestacon.application.TokenEstimate.count(c.content()));
        return m;
    }

    @Override
    public int sourceTokens(String documentId) {
        java.util.Map<String, Object> agg = jdbc.queryForMap("""
                SELECT COALESCE(sum((metadata->>'tokens')::int), 0) AS total,
                       count(*) FILTER (WHERE metadata->>'tokens' IS NULL) AS legacy
                FROM rag_chunks WHERE document_id = ?""", documentId);
        if (((Number) agg.get("legacy")).longValue() == 0) {
            return ((Number) agg.get("total")).intValue();
        }
        List<String> contents = jdbc.queryForList(
                "SELECT content FROM rag_chunks WHERE document_id = ?", String.class, documentId);
        int total = 0;
        for (String content : contents) {
            total += io.github.vedmider.sestacon.application.TokenEstimate.count(content);
        }
        return total;
    }

    private String metaToJson(java.util.Map<String, String> filter) {
        try {
            return objectMapper.writeValueAsString(filter);
        } catch (JsonProcessingException e) {
            return "{}";
        }
    }

    private static List<String> withPublic(List<String> roles) {
        Set<String> all = new LinkedHashSet<>();
        all.add(DocumentChunk.PUBLIC);
        if (roles != null) {
            all.addAll(roles);
        }
        return new ArrayList<>(all);
    }

    private String toJson(java.util.Map<String, Object> metadata) {
        try {
            return objectMapper.writeValueAsString(metadata);
        }
        catch (JsonProcessingException e) {
            return "{}";
        }
    }

    private static String toPgArray(List<String> values) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            String escaped = values.get(i).replace("\\", "\\\\").replace("\"", "\\\"");
            sb.append('"').append(escaped).append('"');
        }
        return sb.append('}').toString();
    }

    private static String toVector(float[] embedding) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < embedding.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(embedding[i]);
        }
        return sb.append(']').toString();
    }
}
