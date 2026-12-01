package io.github.vedmider.sestacon.application;

import io.github.vedmider.sestacon.domain.model.DocumentContent;
import io.github.vedmider.sestacon.domain.port.in.GetDocumentUseCase;
import io.github.vedmider.sestacon.domain.port.out.DocumentStore;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public class GetDocumentService implements GetDocumentUseCase {

    private final DocumentStore store;

    public GetDocumentService(DocumentStore store) {
        this.store = store;
    }

    @Override
    public Optional<DocumentContent> get(String documentId, List<String> roles) {
        return store.documentContent(documentId, roles == null ? List.of() : roles);
    }
}
