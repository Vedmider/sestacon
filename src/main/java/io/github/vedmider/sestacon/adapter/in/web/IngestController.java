package io.github.vedmider.sestacon.adapter.in.web;

import io.github.vedmider.sestacon.config.IngestProperties;
import io.github.vedmider.sestacon.domain.port.in.DocumentIngestionUseCase;
import io.github.vedmider.sestacon.logging.SecurityAudit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Inbound HTTP adapter for document ingestion. Validates input, delegates to the use case. */
@RestController
@RequestMapping("/api/ingest")
@Tag(name = "Ingest", description = "Upload documents to be parsed, chunked, embedded and stored")
public class IngestController {

    private static final Logger log = LoggerFactory.getLogger(IngestController.class);

    private final DocumentIngestionUseCase ingestion;
    private final IngestProperties properties;

    public IngestController(DocumentIngestionUseCase ingestion, IngestProperties properties) {
        this.ingestion = ingestion;
        this.properties = properties;
    }

    @PostMapping
    @Operation(summary = "Upload documents",
            description = "Accepts one or more files (multipart field 'files'). Each is parsed "
                    + "with Tika, chunked, embedded locally and stored. The optional 'aclTags' "
                    + "field restricts retrieval to callers whose X-Roles intersect it (default: "
                    + "public). 400/413/415 on invalid input.")
    public ResponseEntity<Map<String, Object>> ingest(
            @RequestParam("files") MultipartFile[] files,
            @RequestParam(value = "aclTags", required = false) List<String> aclTags,
            @RequestParam(value = "sourceSystem", required = false) String sourceSystem,
            @RequestParam(value = "symbols", required = false) List<String> symbols,
            @RequestParam(value = "paths", required = false) List<String> paths,
            @RequestParam(value = "approvalStatus", required = false) String approvalStatus,
            @RequestParam(value = "docType", required = false) String docType) {
        if (files.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No files provided");
        }
        Map<String, Object> knowledge = knowledge(symbols, paths, approvalStatus, docType);

        List<Map<String, Object>> results = new ArrayList<>();
        int totalChunks = 0;

        for (MultipartFile file : files) {
            validate(file);
            try {
                List<String> acl = aclTags == null ? List.of() : aclTags;
                String source = sourceSystem == null || sourceSystem.isBlank() ? "unknown" : sourceSystem;
                var result = knowledge.isEmpty()
                        ? ingestion.ingestWithVersion(filename(file), file.getBytes(), acl, source)
                        : ingestion.ingestWithVersion(filename(file), file.getBytes(), acl, source, knowledge);
                totalChunks += result.chunks();
                Map<String, Object> entry = new java.util.LinkedHashMap<>();
                entry.put("file", filename(file));
                entry.put("chunks", result.chunks());
                entry.put("change", Map.of(
                        "status", result.diff().status().name(),
                        "changedSections", result.diff().changedSections()));
                results.add(entry);
                log.info("event=ingest_ok file=\"{}\" size={} chunks={} change={}",
                        filename(file), file.getSize(), result.chunks(), result.diff().status());
            }
            catch (IOException e) {
                SecurityAudit.ingestRejected(filename(file), "unreadable");
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Failed to read file " + filename(file), e);
            }
        }

        return ResponseEntity.ok(Map.of("results", results, "totalChunks", totalChunks));
    }

    private static Map<String, Object> knowledge(List<String> symbols, List<String> paths, String approvalStatus,
                                                 String docType) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        List<String> s = io.github.vedmider.sestacon.domain.model.KnowledgeLinks.split(symbols);
        List<String> p = io.github.vedmider.sestacon.domain.model.KnowledgeLinks.split(paths);
        if (!s.isEmpty()) {
            m.put(io.github.vedmider.sestacon.domain.model.KnowledgeLinks.SYMBOLS, s);
        }
        if (!p.isEmpty()) {
            m.put(io.github.vedmider.sestacon.domain.model.KnowledgeLinks.PATHS, p);
        }
        if (approvalStatus != null && !approvalStatus.isBlank()) {
            String a = approvalStatus.strip().toLowerCase(java.util.Locale.ROOT);
            if (!io.github.vedmider.sestacon.domain.model.KnowledgeLinks.STATUSES.contains(a)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "approvalStatus must be one of " + io.github.vedmider.sestacon.domain.model.KnowledgeLinks.STATUSES);
            }
            m.put(io.github.vedmider.sestacon.domain.model.KnowledgeLinks.APPROVAL, a);
        }
        if (docType != null && !docType.isBlank()) {
            m.put(io.github.vedmider.sestacon.domain.model.KnowledgeLinks.DOC_TYPE, docType.strip());
        }
        return m;
    }

    private void validate(MultipartFile file) {
        if (file.isEmpty()) {
            SecurityAudit.ingestRejected(filename(file), "empty");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Empty file: " + filename(file));
        }
        if (file.getSize() > properties.getMaxFileSizeBytes()) {
            SecurityAudit.ingestRejected(filename(file), "too_large");
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "File exceeds max size of " + properties.getMaxFileSizeBytes() + " bytes: "
                            + filename(file));
        }
        String contentType = file.getContentType();
        if (contentType == null || !properties.getAllowedContentTypes().contains(contentType)) {
            SecurityAudit.ingestRejected(filename(file), "unsupported_type:" + contentType);
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "Unsupported or missing content type '" + contentType + "'. Allowed: "
                            + properties.getAllowedContentTypes());
        }
    }

    private static String filename(MultipartFile file) {
        String name = file.getOriginalFilename();
        return StringUtils.hasText(name) ? name : "upload";
    }
}
