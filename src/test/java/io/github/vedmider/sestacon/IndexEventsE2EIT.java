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

/** Authored from dylext specs/S4.8-index-events-outbox.md: the Sestacon event consumer. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.retrieval.mode=hybrid",
        "app.ingest.contextual=false",
        "spring.ai.vectorstore.pgvector.dimensions=384",
        "spring.autoconfigure.exclude=org.springframework.ai.model.transformers.autoconfigure.TransformersEmbeddingModelAutoConfiguration"
})
class IndexEventsE2EIT {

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
    private static final String SIZE = "r:src/p/T.java:p.T#size()";
    private static final String COUNT = "r:src/p/T.java:p.T#count()";

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE TABLE rag_chunks, inbox_events, sync_watermarks");
        jdbc.execute("TRUNCATE TABLE rag_documents CASCADE");
    }

    private ResponseEntity<String> post(String path, String body, String roles) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (roles != null) {
            h.add("X-Roles", roles);
        }
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, h), String.class);
    }

    private void doc(String id, String symbol) {
        assertThat(post("/api/documents", "[{\"documentId\":\"" + id + "\",\"content\":\"about " + id
                + "\",\"metadata\":{\"symbols\":[\"" + symbol + "\"]}}]", null).getStatusCode().value()).isEqualTo(200);
    }

    private static String event(long seq, String id, String snap, String prev, String extra) {
        return "{\"seq\":" + seq + ",\"eventId\":\"" + id + "\",\"type\":\"repo.index.updated\",\"repoId\":\"r\","
                + "\"snapshotId\":\"" + snap + "\",\"previousSnapshotId\":" + (prev == null ? "null" : "\"" + prev + "\"")
                + ",\"revision\":\"rev-" + snap + "\"" + extra + "}";
    }

    private JsonNode send(String body) throws Exception {
        ResponseEntity<String> r = post("/api/events", body, "indexer");
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        return JSON.readTree(r.getBody());
    }

    private JsonNode resolve(String symbol) throws Exception {
        return JSON.readTree(post("/api/context/resolve", "{\"repoId\":\"r\",\"targetSymbols\":[\"" + symbol + "\"]}",
                null).getBody());
    }

    @Test
    void aRenameRebindsTheLinkMarksTheDocAndARepeatIsANoOp() throws Exception {
        doc("full.md", SIZE);
        doc("bare.md", "size");
        doc("other.md", "r:src/p/U.java:p.U#run()");
        send(event(1, "e1", "s1", null, ""));
        JsonNode fresh = resolve("run");
        assertThat(fresh.path("sections").get(0).path("stalenessStatus").asText()).as(fresh.toString())
                .isEqualTo("fresh");

        String rename = event(2, "e2", "s2", "s1", ",\"renamed\":[{\"from\":\"" + SIZE + "\",\"to\":\"" + COUNT + "\"}]");
        JsonNode first = send(rename);
        assertThat(first.path("status").asText()).isEqualTo("processed");
        assertThat(first.path("documentsMarked").asInt()).isEqualTo(2);
        assertThat(send(rename).path("status").asText()).isEqualTo("duplicate");

        JsonNode byNew = resolve(COUNT);
        assertThat(byNew.path("sections")).extracting(s -> s.path("docId").asText())
                .containsExactlyInAnyOrder("full.md", "bare.md");
        JsonNode s = byNew.path("sections").get(0);
        assertThat(s.path("stalenessStatus").asText()).isEqualTo("potentially_stale");
        assertThat(s.path("staleReason").asText()).contains("symbol renamed").contains(SIZE);
        assertThat(byNew.path("stalenessStatus").asText()).isEqualTo("potentially_stale");
        assertThat(resolve(SIZE).path("sections").size()).isZero();
        assertThat(resolve("run").path("sections").get(0).path("stalenessStatus").asText()).isEqualTo("fresh");
    }

    @Test
    void aRenameInAnotherRepoDoesNotMarkTheDocStale() throws Exception {
        doc("fx.md", "fx:src/fx/PgStore.java:fx.PgStore");
        String other = "{\"seq\":1,\"eventId\":\"b1\",\"type\":\"repo.index.updated\",\"repoId\":\"billing\","
                + "\"snapshotId\":\"b1\",\"previousSnapshotId\":null,\"revision\":\"rev-b1\",\"renamed\":[{\"from\":"
                + "\"billing:src/com/billing/PgStore.java:com.billing.PgStore\",\"to\":"
                + "\"billing:src/com/billing/Store.java:com.billing.Store\"}]}";

        assertThat(send(other).path("documentsMarked").asInt()).isZero();
        assertThat(send(event(2, "f1", "s1", null, ",\"renamed\":[{\"from\":\"fx:src/fx/PgStore.java:fx.PgStore\","
                + "\"to\":\"fx:src/fx/Store.java:fx.Store\"}]").replace("\"repoId\":\"r\"", "\"repoId\":\"fx\""))
                .path("documentsMarked").asInt()).as("same repo marks it").isEqualTo(1);
    }

    @Test
    void aSkippedEventIsAGapUntilAContinuousEventArrivesAndAuthIsRequired() throws Exception {
        doc("d.md", "r:src/p/U.java:p.U#run()");
        send(event(1, "g1", "s1", null, ""));
        JsonNode gap = send(event(3, "g3", "s3", "s2", ""));
        assertThat(gap.path("gap").asBoolean()).isTrue();
        assertThat(resolve("run").path("sections").get(0).path("staleReason").asText()).isEqualTo("snapshot_gap");

        send(event(4, "g4", "s4", "s3", ",\"changed\":[\"r:src/p/U.java:p.U#run()\"]"));
        JsonNode after = resolve("run").path("sections").get(0);
        assertThat(after.path("stalenessStatus").asText()).isEqualTo("potentially_stale");
        assertThat(after.path("staleReason").asText()).isEqualTo("symbol changed: r:src/p/U.java:p.U#run()");

        assertThat(JSON.readTree(rest.getForObject("/api/events/watermark", String.class)).path("lastSeq").asLong())
                .isEqualTo(4);
        assertThat(post("/api/events", event(5, "g5", "s5", "s4", ""), null).getStatusCode().value()).isEqualTo(403);
        assertThat(post("/api/events", "{\"eventId\":\"x\"}", "indexer").getStatusCode().value()).isEqualTo(400);
    }

    /** Authored from dylext specs/S5.25-knowledge-lifecycle-drift.md (UC-G25.1 with S4.8 rebinding). */
    @Test
    void aRenameRebindsAndMarksOnlyTheSectionThatLinksTheSymbol() throws Exception {
        String a = "r:src/p/A.java:p.A#alpha()";
        String b = "r:src/p/B.java:p.B#beta()";
        String b2 = "r:src/p/B.java:p.B#gamma()";
        assertThat(post("/api/documents", "[{\"documentId\":\"sec.md\",\"sectionPath\":\"Alpha\",\"content\":"
                + "\"alpha\",\"metadata\":{\"symbols\":[\"" + a + "\"]}},{\"documentId\":\"sec.md\",\"sectionPath\":"
                + "\"Beta\",\"content\":\"beta\",\"metadata\":{\"symbols\":[\"" + b + "\"]}}]", null)
                .getStatusCode().value()).isEqualTo(200);
        send(event(1, "x1", "s1", null, ""));

        send(event(2, "x2", "s2", "s1", ",\"renamed\":[{\"from\":\"" + b + "\",\"to\":\"" + b2 + "\"}]"));

        JsonNode byNew = resolve(b2);
        assertThat(byNew.path("sections")).extracting(x -> x.path("sectionPath").asText()).containsExactly("Beta");
        assertThat(byNew.path("sections").get(0).path("stalenessStatus").asText()).isEqualTo("potentially_stale");
        JsonNode alpha = resolve(a);
        assertThat(alpha.path("sections")).extracting(x -> x.path("sectionPath").asText())
                .as("the other section keeps its own link").containsExactly("Alpha");
        assertThat(alpha.path("sections").get(0).path("stalenessStatus").asText()).isEqualTo("fresh");
    }

    /** Authored from dylext specs/S5.25-knowledge-lifecycle-drift.md (UC-G25.3). */
    @Test
    void aGapStaysUnverifiedUntilAReconciliationMarksTheMissedChanges() throws Exception {
        String kept = "r:src/p/K.java:p.K#keep()";
        String lost = "r:src/p/L.java:p.L#lost()";
        doc("k.md", kept);
        doc("l.md", lost);
        send(event(1, "r1", "s1", null, ""));
        send(event(3, "r3", "s3", "s2", ""));
        send(event(4, "r4", "s4", "s3", ""));

        assertThat(resolve(kept).path("sections").get(0).path("staleReason").asText())
                .as("a continuous event after a gap does not make missed renames visible").isEqualTo("snapshot_gap");

        JsonNode links = JSON.readTree(rest.exchange("/api/events/links?repoId=r", HttpMethod.GET,
                new HttpEntity<>(rolesOnly("indexer")), String.class).getBody());
        assertThat(links.path("symbols")).extracting(JsonNode::asText).contains(kept, lost);

        JsonNode done = JSON.readTree(post("/api/events/reconcile", "{\"repoId\":\"r\",\"revision\":\"rev-x\","
                + "\"missing\":[\"" + lost + "\"]}", "indexer").getBody());
        assertThat(done.path("documentsMarked").asInt()).isEqualTo(1);

        JsonNode l = resolve(lost).path("sections").get(0);
        assertThat(l.path("stalenessStatus").asText()).isEqualTo("potentially_stale");
        assertThat(l.path("staleReason").asText()).contains("missing after snapshot gap");
        assertThat(resolve(kept).path("sections").get(0).path("stalenessStatus").asText()).isEqualTo("fresh");
        assertThat(JSON.readTree(rest.getForObject("/api/events/watermark", String.class)).path("repos").path("r")
                .path("gap").asBoolean()).isFalse();
        assertThat(post("/api/events/reconcile", "{\"repoId\":\"r\",\"missing\":[]}", null).getStatusCode().value())
                .isEqualTo(403);
    }

    private static HttpHeaders rolesOnly(String roles) {
        HttpHeaders h = new HttpHeaders();
        h.add("X-Roles", roles);
        return h;
    }
}
