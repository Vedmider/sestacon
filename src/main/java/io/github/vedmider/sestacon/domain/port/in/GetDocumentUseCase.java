package io.github.vedmider.sestacon.domain.port.in;

import io.github.vedmider.sestacon.domain.model.DocumentContent;
import java.util.List;
import java.util.Optional;

/** Reads one whole document, all-or-nothing under RBAC: unknown and restricted look the same (empty). */
public interface GetDocumentUseCase {

    Optional<DocumentContent> get(String documentId, List<String> roles);
}
