package io.github.vedmider.sestacon.adapter.in.web;

import io.github.vedmider.sestacon.domain.model.DocumentChunk;
import io.github.vedmider.sestacon.domain.model.DocumentVersion;
import io.github.vedmider.sestacon.domain.port.in.DeleteDocumentUseCase;
import io.github.vedmider.sestacon.domain.port.in.DocumentVersionUseCase;
import io.github.vedmider.sestacon.domain.port.in.IngestChunksUseCase;
import io.github.vedmider.sestacon.logging.SecurityAudit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * Source-agnostic ingestion: accepts chunks that already conform to the standard JSON
 * contract, so any external producer (Jira exporter, log shipper, ERP extract, a separate
 * parser service) can push data without going through Tika file parsing.
 *
 * <p>Ingesting a {@code documentId} that already exists <b>replaces</b> all its chunks
 * (supersession), so re-posting a document never appends duplicates. {@code DELETE} removes
 * a document entirely, subject to all-or-nothing RBAC.
 */
@RestController
@RequestMapping("/api/documents")
@Tag(name = "Documents", description = "Ingest pre-parsed chunks in the standard JSON contract")
public class DocumentController {

    private final IngestChunksUseCase ingestion;
    private final DeleteDocumentUseCase deletion;
    private final DocumentVersionUseCase versions;
    private final io.github.vedmider.sestacon.domain.port.in.GetDocumentUseCase documents;
    private final io.github.vedmider.sestacon.config.IngestProperties properties;

    public DocumentController(IngestChunksUseCase ingestion, DeleteDocumentUseCase deletion,
                              DocumentVersionUseCase versions,
                              io.github.vedmider.sestacon.domain.port.in.GetDocumentUseCase documents,
                              io.github.vedmider.sestacon.config.IngestProperties properties) {
        this.ingestion = ingestion;
        this.deletion = deletion;
        this.versions = versions;
        this.documents = documents;
        this.properties = properties;
    }

    @PostMapping
    @Operation(summary = "Ingest chunks",
            description = "Accepts a JSON array of chunks {documentId, sectionPath, content, "
                    + "metadata, aclTags}. Chunks are embedded and stored. aclTags default to "
                    + "[\"public\"] when omitted. Returns 400 if any chunk has blank "
                    + "documentId or content.")
    public ResponseEntity<Map<String, Object>> ingest(@RequestBody List<ChunkRequest> chunks,
            @org.springframework.web.bind.annotation.RequestParam(value = "sourceSystem",
                    required = false) String sourceSystem) {
        if (chunks == null || chunks.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No chunks provided");
        }
        if (chunks.size() > properties.getMaxChunksPerRequest()) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "too many chunks: " + chunks.size() + " (max "
                            + properties.getMaxChunksPerRequest() + ")");
        }
        for (ChunkRequest c : chunks) {
            long size = c.content() == null ? 0
                    : c.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (size > properties.getMaxChunkContentBytes()) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                        "chunk content exceeds max size of " + properties.getMaxChunkContentBytes()
                                + " bytes");
            }
        }
        List<DocumentChunk> domain = chunks.stream().map(ChunkRequest::toDomain).toList();
        io.github.vedmider.sestacon.domain.port.in.IngestChunksUseCase.IngestChunksResult result;
        try {
            result = ingestion.ingestWithVersions(domain,
                    sourceSystem == null || sourceSystem.isBlank() ? "unknown" : sourceSystem);
        } catch (IllegalArgumentException bad) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, bad.getMessage());
        }
        log(domain);
        List<Map<String, Object>> changes = result.changes().stream()
                .map(d -> Map.<String, Object>of(
                        "documentId", d.documentId(),
                        "status", d.status().name(),
                        "changedSections", d.changedSections()))
                .toList();
        return ResponseEntity.ok(Map.of("stored", result.stored(), "changes", changes));
    }

    @DeleteMapping("/{documentId}")
    @Operation(summary = "Delete a document",
            description = "Removes all chunks of the given documentId (e.g. a superseded law). "
                    + "All-or-nothing RBAC: the delete proceeds only if the caller's X-Roles cover "
                    + "every chunk. A caller who cannot see the whole document gets the same "
                    + "200 deleted=0 as an unknown id (idempotent; a restricted document's "
                    + "existence is never revealed).")
    public ResponseEntity<Map<String, Object>> delete(
            @PathVariable String documentId,
            @RequestHeader(value = "X-Roles", required = false) List<String> roles) {
        int deleted = deletion.delete(documentId, roles == null ? List.of() : roles);
        return ResponseEntity.ok(Map.of("documentId", documentId, "deleted", deleted));
    }

    @GetMapping("/{documentId}")
    @Operation(summary = "Read a document",
            description = "Returns every chunk of the document in ingestion order as {documentId, chunks[{sectionPath, "
                    + "content}]}. ACL-gated all-or-nothing: 404 if the document is unknown OR the caller's X-Roles do "
                    + "not cover all of it (a restricted document's existence is never revealed).")
    public ResponseEntity<Map<String, Object>> get(
            @PathVariable String documentId,
            @RequestHeader(value = "X-Roles", required = false) String rolesHeader) {
        var doc = documents.get(documentId, RoleHeader.parse(rolesHeader)).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "no document: " + documentId));
        return ResponseEntity.ok(Map.of("documentId", doc.documentId(), "chunks", doc.parts().stream()
                .map(p -> Map.of("sectionPath", p.sectionPath(), "content", p.content())).toList()));
    }

    @GetMapping("/{documentId}/version")
    @Operation(summary = "Document version",
            description = "Returns the stored version identity of a document — docHash, sizeBytes, "
                    + "chunkCount and per-section content hashes — so a caller can detect changes "
                    + "(and which sections changed) without re-uploading. ACL-gated: 404 if the "
                    + "document is unknown OR the caller's X-Roles do not cover all of it.")
    public ResponseEntity<Map<String, Object>> version(
            @PathVariable String documentId,
            @RequestHeader(value = "X-Roles", required = false) String rolesHeader) {
        DocumentVersion v = versions.version(documentId, RoleHeader.parse(rolesHeader)).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "no version for: " + documentId));
        return ResponseEntity.ok(Map.of(
                "documentId", v.documentId(),
                "docHash", v.docHash(),
                "sizeBytes", v.sizeBytes(),
                "chunkCount", v.chunkCount(),
                "sectionHashes", v.sectionHashes()));
    }

    private static void log(List<DocumentChunk> chunks) {
        chunks.stream().map(DocumentChunk::documentId).distinct()
                .forEach(id -> SecurityAudit.chunksIngested(id));
    }

    public record ChunkRequest(String documentId, String sectionPath, String content,
                               Map<String, Object> metadata, List<String> aclTags) {

        DocumentChunk toDomain() {
            if (!StringUtils.hasText(documentId) || !StringUtils.hasText(content)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "documentId and content must not be blank");
            }
            return new DocumentChunk(documentId,
                    sectionPath == null ? "" : sectionPath,
                    content, metadata, aclTags);
        }
    }
}
