package io.github.vedmider.sestacon.domain.port.in;

import java.util.List;
import java.util.Map;

/** Working drafts and approval transitions (S4.7). */
public interface DocumentLifecycleUseCase {

    record Draft(String content, String docType, List<String> symbols, List<String> paths, String supersedes,
                 List<String> aclTags) {
    }

    record Transition(String documentId, String from, String to, String superseded) {
    }

    /** {@code create}: save_working_document (id must be free); else update_working_document (must be working). */
    Map<String, Object> saveWorking(String documentId, Draft draft, boolean create, List<String> roles);

    Transition promote(String documentId, String to, List<String> roles);

    /** Approval transitions of a readable document, oldest first: {from, to, by, at} (dylext S5.25). */
    default List<java.util.Map<String, Object>> transitions(String documentId, List<String> roles) {
        return List.of();
    }

    List<Map<String, Object>> list(List<String> statuses, List<String> roles);

    class NotFound extends RuntimeException {
        public NotFound(String id) {
            super("no document: " + id);
        }
    }

    class Conflict extends RuntimeException {
        public Conflict(String message) {
            super(message);
        }
    }
}
