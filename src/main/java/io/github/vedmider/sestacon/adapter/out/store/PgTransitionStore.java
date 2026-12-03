package io.github.vedmider.sestacon.adapter.out.store;

import io.github.vedmider.sestacon.domain.port.out.TransitionStore;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

public class PgTransitionStore implements TransitionStore {

    private final JdbcTemplate jdbc;

    public PgTransitionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(String documentId, String from, String to, String by) {
        jdbc.update("INSERT INTO document_transitions (document_id, from_status, to_status, by_roles) VALUES (?,?,?,?)",
                documentId, from, to, by == null ? "" : by);
    }

    @Override
    public List<Row> list(String documentId) {
        return jdbc.query("SELECT from_status, to_status, by_roles, at FROM document_transitions "
                        + "WHERE document_id = ? ORDER BY id",
                (rs, i) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getTimestamp(4).toInstant()), documentId);
    }
}
