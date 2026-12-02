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

    long lastSeq(String source);

    Map<String, Long> sourceCursors();

    Map<String, DriftStore.Watermark> watermarks();
}
