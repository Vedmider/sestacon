package io.github.vedmider.sestacon.domain.model;

import java.util.List;

/** The full, ordered content of one document as the caller is allowed to read it. */
public record DocumentContent(String documentId, List<Part> parts) {

    public DocumentContent {
        parts = parts == null ? List.of() : List.copyOf(parts);
    }

    public record Part(String sectionPath, String content) {
    }
}
