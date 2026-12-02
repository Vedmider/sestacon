package io.github.vedmider.sestacon.domain.port.out;

import java.util.Map;
import java.util.Optional;

/** Inbox dedup and per-repo reconciliation watermarks (S4.8). */
public interface DriftStore {

    record Watermark(String repo, long lastSeq, String lastSnapshotId, String lastRevision, boolean gap) {
    }

    /** True when the event id was not seen before (and is now recorded). */
    boolean recordEvent(String eventId, long seq, String repo);

    Optional<Watermark> watermark(String repo);

    void saveWatermark(Watermark w);

    /** Highest processed seq over all repos (0 when none): the relay's cursor. */
    long lastSeq();

    Map<String, Watermark> watermarks();
}
