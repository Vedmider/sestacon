package io.github.vedmider.sestacon;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;

/** Authored from dylext specs/S5.13-per-source-event-cursor.md (UC-G13.4). */
@Testcontainers
class InboxMigrationV6IT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    private static Flyway flyway(DriverManagerDataSource ds, String target) {
        return Flyway.configure().dataSource(ds).locations("classpath:db/migration").target(target)
                .placeholders(java.util.Map.of("embeddingDimensions", "384", "textSearchConfig", "english")).load();
    }

    @Test
    void existingRowsGetTheDefaultSource() {
        DriverManagerDataSource ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(),
                postgres.getPassword());
        flyway(ds, "5").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.update("INSERT INTO inbox_events (event_id, seq, repo) VALUES ('e1', 1, 'r'), ('e7', 7, 'r')");

        flyway(ds, "6").migrate();

        assertThat(jdbc.queryForList("SELECT DISTINCT source FROM inbox_events", String.class))
                .containsExactly("dylext");
        assertThat(jdbc.queryForObject("SELECT max(seq) FROM inbox_events WHERE source = 'dylext'", Long.class))
                .as("the default source's cursor is preserved").isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inbox_events", Long.class)).isEqualTo(2);
    }
}
