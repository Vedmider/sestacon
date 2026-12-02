package io.github.vedmider.sestacon.domain.port.out;

import java.util.Map;
import java.util.Optional;

/** Inbox dedup per event source and per-repo reconciliation watermarks (S4.8, S5.13). */
public interface DriftStore {

    String DEFAULT_SOURCE = "dylext";

    record Watermark(String repo, long lastSeq, String lastSnapshotId, String lastRevision, boolean gap) {
    }

    /** True when neither (source, seq) nor (source, eventId) was seen before (and the event is now recorded). */
    boolean recordEvent(String source, String eventId, long seq, String repo);

    Optional<Watermark> watermark(String repo);

    void saveWatermark(Watermark w);

    /** Highest processed seq of one source (0 when none): that source's relay cursor. */
    long lastSeq(String source);

    Map<String, Long> sourceCursors();

    Map<String, Watermark> watermarks();
}
