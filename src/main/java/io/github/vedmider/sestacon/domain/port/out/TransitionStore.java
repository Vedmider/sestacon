package io.github.vedmider.sestacon.domain.port.out;

import java.time.Instant;
import java.util.List;

/** Approval transitions of documents (dylext S5.25). */
public interface TransitionStore {

    record Row(String from, String to, String by, Instant at) {
    }

    void record(String documentId, String from, String to, String by);

    List<Row> list(String documentId);
}
