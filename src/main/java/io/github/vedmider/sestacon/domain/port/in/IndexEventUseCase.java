package io.github.vedmider.sestacon.domain.port.in;

import io.github.vedmider.sestacon.domain.port.out.DriftStore;
import java.util.List;
import java.util.Map;

/** Consumes Dylext `repo.index.updated` events idempotently (S4.8). */
public interface IndexEventUseCase {

    record Rename(String from, String to) {
    }

    record Event(long seq, String eventId, String type, String repoId, String snapshotId, String previousSnapshotId,
                 String revision, String previousRevision, List<Rename> renamed, List<String> removed,
                 List<String> changed, boolean truncated, String source) {

        /** The emitting Dylext instance; missing or blank = the default source. */
        public String sourceOrDefault() {
            return source == null || source.isBlank() ? DriftStore.DEFAULT_SOURCE : source;
        }
    }

    record Result(String eventId, String status, int documentsMarked, int linksRebound, boolean gap) {
    }

    Result consume(Event event);

    record Reconciled(String repoId, int documentsMarked) {
    }

    /** Full symbol ids linked by any document for the repo (dylext S5.25 gap reconciliation). */
    List<String> linkedSymbols(String repoId);

    /** Marks sections linking {@code missing} ids stale and clears the repo's gap. */
    Reconciled reconcile(String repoId, String revision, List<String> missing);

    long lastSeq(String source);

    Map<String, Long> sourceCursors();

    Map<String, DriftStore.Watermark> watermarks();
}
