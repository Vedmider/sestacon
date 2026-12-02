package io.github.vedmider.sestacon.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Reports chunks left in the retired Spring AI {@code vector_store} table: they are not served (S5.12). */
@Component
public class LegacyVectorStoreCheck {

    private static final Logger log = LoggerFactory.getLogger(LegacyVectorStoreCheck.class);
    private final org.springframework.beans.factory.ObjectProvider<JdbcTemplate> jdbcProvider;

    public LegacyVectorStoreCheck(org.springframework.beans.factory.ObjectProvider<JdbcTemplate> jdbc) {
        this.jdbcProvider = jdbc;
    }

    public int leftover() {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null) {
            return 0;
        }
        Boolean exists = jdbc.queryForObject("SELECT to_regclass('vector_store') IS NOT NULL", Boolean.class);
        if (!Boolean.TRUE.equals(exists)) {
            return 0;
        }
        Integer n = jdbc.queryForObject("SELECT count(*) FROM vector_store", Integer.class);
        return n == null ? 0 : n;
    }

    @EventListener(ApplicationReadyEvent.class)
    void warnOnLeftovers() {
        try {
            int n = leftover();
            if (n > 0) {
                log.warn("{} chunk(s) remain in the retired vector_store table and are not served; re-ingest them "
                        + "(retrieval now uses rag_chunks in both modes)", n);
            }
        } catch (RuntimeException e) {
            log.debug("legacy vector_store check skipped: {}", e.toString());
        }
    }
}
