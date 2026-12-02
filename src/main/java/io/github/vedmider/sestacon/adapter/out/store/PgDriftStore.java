package io.github.vedmider.sestacon.adapter.out.store;

import io.github.vedmider.sestacon.domain.port.out.DriftStore;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
public class PgDriftStore implements DriftStore {

    private static final RowMapper<Watermark> MAPPER = (rs, i) -> new Watermark(rs.getString("repo"),
            rs.getLong("last_seq"), rs.getString("last_snapshot_id"), rs.getString("last_revision"),
            rs.getBoolean("gap"));

    private final JdbcTemplate jdbc;

    public PgDriftStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean recordEvent(String source, String eventId, long seq, String repo) {
        return jdbc.update("INSERT INTO inbox_events (source, event_id, seq, repo) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT DO NOTHING", source, eventId, seq, repo) == 1;
    }

    @Override
    public Optional<Watermark> watermark(String repo) {
        return jdbc.query("SELECT * FROM sync_watermarks WHERE repo = ?", MAPPER, repo).stream().findFirst();
    }

    @Override
    public void saveWatermark(Watermark w) {
        jdbc.update("""
                INSERT INTO sync_watermarks (repo, last_seq, last_snapshot_id, last_revision, gap)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (repo) DO UPDATE SET last_seq = EXCLUDED.last_seq,
                    last_snapshot_id = EXCLUDED.last_snapshot_id, last_revision = EXCLUDED.last_revision,
                    gap = EXCLUDED.gap, updated_at = now()""",
                w.repo(), w.lastSeq(), w.lastSnapshotId(), w.lastRevision(), w.gap());
    }

    @Override
    public long lastSeq(String source) {
        Long v = jdbc.queryForObject("SELECT COALESCE(max(seq), 0) FROM inbox_events WHERE source = ?", Long.class,
                source);
        return v == null ? 0 : v;
    }

    @Override
    public Map<String, Long> sourceCursors() {
        Map<String, Long> out = new LinkedHashMap<>();
        jdbc.query("SELECT source, max(seq) AS s FROM inbox_events GROUP BY source ORDER BY source",
                rs -> {
                    out.put(rs.getString("source"), rs.getLong("s"));
                });
        return out;
    }

    @Override
    public Map<String, Watermark> watermarks() {
        Map<String, Watermark> out = new LinkedHashMap<>();
        jdbc.query("SELECT * FROM sync_watermarks ORDER BY repo", MAPPER).forEach(w -> out.put(w.repo(), w));
        return out;
    }
}
