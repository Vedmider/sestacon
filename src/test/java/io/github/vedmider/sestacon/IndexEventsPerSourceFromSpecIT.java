package io.github.vedmider.sestacon;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.sestacon.domain.port.out.ChatProvider;
import io.github.vedmider.sestacon.support.DeterministicEmbeddingModel;
import io.github.vedmider.sestacon.support.FakeChatProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;

/** Authored from dylext specs/S5.13-per-source-event-cursor.md. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.retrieval.mode=hybrid",
        "app.ingest.contextual=false",
        "spring.ai.vectorstore.pgvector.dimensions=384",
        "spring.autoconfigure.exclude=org.springframework.ai.model.transformers.autoconfigure.TransformersEmbeddingModelAutoConfiguration"
})
class IndexEventsPerSourceFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @TestConfiguration
    static class TestBeans {
        @Bean
        EmbeddingModel embeddingModel() {
            return new DeterministicEmbeddingModel(384);
        }

        @Bean
        ChatProvider chatProvider() {
            return new FakeChatProvider("ok");
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE TABLE rag_chunks, inbox_events, sync_watermarks");
        jdbc.execute("TRUNCATE TABLE rag_documents CASCADE");
    }

    private JsonNode send(String source, long seq, String id, String repo) throws Exception {
        String src = source == null ? "" : ",\"source\":\"" + source + "\"";
        String body = "{\"seq\":" + seq + ",\"eventId\":\"" + id + "\",\"type\":\"repo.index.updated\",\"repoId\":\""
                + repo + "\",\"snapshotId\":\"s-" + id + "\",\"revision\":\"rev-" + id + "\"" + src + "}";
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.add("X-Roles", "indexer");
        ResponseEntity<String> r = rest.exchange("/api/events", HttpMethod.POST, new HttpEntity<>(body, h), String.class);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        return JSON.readTree(r.getBody());
    }

    private JsonNode watermark(String source) throws Exception {
        String q = source == null ? "" : "?source=" + source;
        return JSON.readTree(rest.getForObject("/api/events/watermark" + q, String.class));
    }

    @Test
    void twoSourcesWithOverlappingSeqAreBothApplied() throws Exception {
        assertThat(send("dylext-a", 1, "a1", "ra").path("status").asText()).isEqualTo("processed");
        assertThat(send("dylext-a", 2, "a2", "ra").path("status").asText()).isEqualTo("processed");
        assertThat(send("dylext-b", 1, "b1", "rb").path("status").asText()).isEqualTo("processed");

        assertThat(watermark("dylext-a").path("lastSeq").asLong()).isEqualTo(2);
        assertThat(watermark("dylext-b").path("lastSeq").asLong()).as("b's cursor is its own, not a's max").isEqualTo(1);
        assertThat(watermark("dylext-c").path("lastSeq").asLong()).isZero();
        assertThat(watermark(null).path("sources").path("dylext-b").asLong()).isEqualTo(1);
        assertThat(watermark(null).path("repos").has("rb")).isTrue();
    }

    @Test
    void aDuplicatePerSourceIsIgnored() throws Exception {
        send("dylext-a", 1, "a1", "ra");
        assertThat(send("dylext-a", 1, "a1-other-id", "ra").path("status").asText())
                .as("same (source, seq) under a new id").isEqualTo("duplicate");
        assertThat(send("dylext-a", 1, "a1", "ra").path("status").asText()).isEqualTo("duplicate");
        assertThat(send("dylext-b", 1, "a1", "rb").path("status").asText())
                .as("same id and seq from another source is a different event").isEqualTo("processed");
    }

    @Test
    void anEventWithoutASourceBelongsToTheDefaultSource() throws Exception {
        send(null, 3, "d3", "r");
        assertThat(watermark(null).path("lastSeq").asLong()).isEqualTo(3);
        assertThat(watermark(null).path("source").asText()).isEqualTo("dylext");
        assertThat(watermark("dylext").path("lastSeq").asLong()).isEqualTo(3);
    }
}
