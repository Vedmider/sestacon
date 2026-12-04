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
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Authored from dylext specs/S4.7-knowledge-lifecycle.md: drafts, promotion and default visibility over HTTP. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.retrieval.mode=hybrid",
        "app.ingest.contextual=false",
        "spring.ai.vectorstore.pgvector.dimensions=384",
        "spring.autoconfigure.exclude=org.springframework.ai.model.transformers.autoconfigure.TransformersEmbeddingModelAutoConfiguration"
})
class LifecycleE2EIT {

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
        jdbc.execute("TRUNCATE TABLE rag_chunks");
        jdbc.execute("TRUNCATE TABLE rag_documents CASCADE");
    }

    private static HttpHeaders headers(MediaType type, String roles) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(type);
        if (roles != null) {
            h.add("X-Roles", roles);
        }
        return h;
    }

    private ResponseEntity<String> call(HttpMethod m, String path, String body, String roles) {
        return rest.exchange(path, m, new HttpEntity<>(body, headers(MediaType.APPLICATION_JSON, roles)), String.class);
    }

    private int status(HttpMethod m, String path, String body, String roles) {
        return call(m, path, body, roles).getStatusCode().value();
    }

    private List<String> retrieved(String query, String approval) throws Exception {
        String meta = approval == null ? "" : ",\"metadata\":{\"approvalStatus\":\"" + approval + "\"}";
        ResponseEntity<String> r = call(HttpMethod.POST, "/api/retrieve", "{\"query\":\"" + query + "\"" + meta + "}",
                null);
        List<String> out = new ArrayList<>();
        JSON.readTree(r.getBody()).forEach(n -> out.add(n.path("source").asText()));
        return out;
    }

    private void approved(String id, String text) {
        assertThat(status(HttpMethod.POST, "/api/documents", "[{\"documentId\":\"" + id + "\",\"content\":\""
                + text + "\"}]", null)).isEqualTo(200);
    }

    @Test
    void aDraftIsHiddenByDefaultUpdatableAndPromotionSupersedesTheOldDecision() throws Exception {
        approved("adr-1.md", "zorblax caching uses redis");
        assertThat(status(HttpMethod.POST, "/api/documents/adr-2.md/working",
                "{\"content\":\"# ADR 2\\nzorblax caching uses caffeine\",\"supersedes\":\"adr-1.md\","
                        + "\"symbols\":[\"ResponseCache\"]}", null)).isEqualTo(200);

        assertThat(retrieved("zorblax caching", null)).containsExactly("adr-1.md");
        assertThat(retrieved("zorblax caching", "approved,working")).contains("adr-1.md", "adr-2.md");
        JsonNode ctx = JSON.readTree(call(HttpMethod.POST, "/api/context/resolve",
                "{\"targetSymbols\":[\"ResponseCache\"]}", null).getBody());
        assertThat(ctx.path("sections").size()).isZero();

        assertThat(status(HttpMethod.PUT, "/api/documents/adr-2.md/working",
                "{\"content\":\"# ADR 2\\nzorblax caching uses caffeine with ttl\",\"supersedes\":\"adr-1.md\"}",
                null)).isEqualTo(200);
        assertThat(status(HttpMethod.POST, "/api/documents/adr-2.md/working", "{\"content\":\"x\"}", null))
                .isEqualTo(409);
        assertThat(status(HttpMethod.PUT, "/api/documents/adr-1.md/working", "{\"content\":\"x\"}", null))
                .isEqualTo(409);

        JsonNode t = JSON.readTree(call(HttpMethod.POST, "/api/documents/adr-2.md/promote", "{}", null).getBody());
        assertThat(t.path("from").asText()).isEqualTo("working");
        assertThat(t.path("to").asText()).isEqualTo("approved");
        assertThat(t.path("superseded").asText()).isEqualTo("adr-1.md");
        assertThat(retrieved("zorblax caching", null)).containsExactly("adr-2.md");
        assertThat(retrieved("zorblax caching", "historical")).containsExactly("adr-1.md");
        assertThat(JSON.readTree(call(HttpMethod.GET, "/api/documents?approvalStatus=historical", null, null)
                .getBody()).get(0).path("documentId").asText()).isEqualTo("adr-1.md");
    }

    @Test
    void transitionsAreConstrainedAndRestrictedDocsAreOpaque() throws Exception {
        approved("std.md", "zorblax standard text");
        assertThat(status(HttpMethod.POST, "/api/documents/std.md/promote", "{\"to\":\"historical\"}", null))
                .isEqualTo(200);
        assertThat(retrieved("zorblax standard", null)).isEmpty();
        assertThat(status(HttpMethod.POST, "/api/documents/std.md/promote", "{\"to\":\"approved\"}", null))
                .isEqualTo(409);
        assertThat(status(HttpMethod.POST, "/api/documents/none.md/promote", "{}", null)).isEqualTo(404);

        assertThat(status(HttpMethod.POST, "/api/documents/secret.md/working",
                "{\"content\":\"# S\\nzorblax secret\",\"aclTags\":[\"BOARD\"]}", "BOARD")).isEqualTo(200);
        assertThat(status(HttpMethod.POST, "/api/documents/secret.md/promote", "{}", null)).isEqualTo(404);
        assertThat(status(HttpMethod.PUT, "/api/documents/secret.md/working", "{\"content\":\"# S\\nzorblax v2\"}",
                "BOARD")).isEqualTo(200);
        assertThat(JSON.readTree(call(HttpMethod.GET, "/api/documents", null, null).getBody()).size()).isZero();
        assertThat(JSON.readTree(call(HttpMethod.GET, "/api/documents", null, "BOARD").getBody()).get(0)
                .path("documentId").asText()).isEqualTo("secret.md");
        assertThat(status(HttpMethod.POST, "/api/documents/secret.md/promote", "{}", "BOARD")).isEqualTo(200);
        assertThat(retrieved("zorblax secret v2", null)).isEmpty();
    }

    @Test
    void anUnreadableDocumentAnswersExactlyLikeAnUnknownOneAndATakenIdLikeAReadableOne() throws Exception {
        assertThat(status(HttpMethod.POST, "/api/documents/hidden.md/working",
                "{\"content\":\"# H\\nzorblax hidden\",\"aclTags\":[\"BOARD\"]}", "BOARD")).isEqualTo(200);
        assertThat(status(HttpMethod.POST, "/api/documents/open.md/working", "{\"content\":\"# O\\nzorblax open\"}",
                null)).isEqualTo(200);
        for (String[] call : new String[][]{{"PUT", "/working", "{\"content\":\"# x\\nzorblax\"}"},
                {"POST", "/promote", "{}"}, {"GET", "/transitions", null}}) {
            HttpMethod m = HttpMethod.valueOf(call[0]);
            ResponseEntity<String> hidden = call(m, "/api/documents/hidden.md" + call[1], call[2], null);
            ResponseEntity<String> unknown = call(m, "/api/documents/nosuch.md" + call[1], call[2], null);
            assertThat(hidden.getStatusCode()).as(call[0] + call[1]).isEqualTo(unknown.getStatusCode());
            assertThat(opaque(hidden.getBody(), "hidden.md")).as(call[0] + call[1])
                    .isEqualTo(opaque(unknown.getBody(), "nosuch.md"));
        }
        ResponseEntity<String> takenHidden = call(HttpMethod.POST, "/api/documents/hidden.md/working",
                "{\"content\":\"# x\\nzorblax\"}", null);
        ResponseEntity<String> takenOpen = call(HttpMethod.POST, "/api/documents/open.md/working",
                "{\"content\":\"# x\\nzorblax\"}", null);
        assertThat(takenHidden.getStatusCode().value()).isEqualTo(409);
        assertThat(opaque(takenHidden.getBody(), "hidden.md")).isEqualTo(opaque(takenOpen.getBody(), "open.md"));
    }

    private static String opaque(String body, String id) throws Exception {
        ObjectNode n = (ObjectNode) JSON.readTree(body);
        n.remove("timestamp");
        return n.toString().replace(id, "<id>");
    }

    @Test
    void codeCorpusIngestIsRejectedWithAPointerToSemanticSymbolSearch() throws Exception {
        approved("guide.md", "zorblax rotation guide for operators");
        ResponseEntity<String> r = call(HttpMethod.POST, "/api/documents", "[{\"documentId\":\"code:r:A.java:A#rotate()\","
                + "\"content\":\"method A#rotate() | words: zorblax rotation\",\"metadata\":{\"corpus\":\"code\","
                + "\"repoId\":\"r\",\"symbolId\":\"r:A.java:A#rotate()\"}}]", null);

        assertThat(r.getStatusCode().value()).as("S5.11f: code vectors live in Dylext").isEqualTo(400);
        assertThat(r.getBody()).contains("search_symbols");
        assertThat(retrieved("zorblax rotation", null)).containsExactly("guide.md");
    }

    /** Authored from dylext specs/S5.25-knowledge-lifecycle-drift.md (UC-G25.2). */
    @Test
    void promotionRefreshesHashesAndRecordsTransition() throws Exception {
        String draft = "[{\"documentId\":\"pr.md\",\"sectionPath\":\"S\",\"content\":\"zorblax draft text\","
                + "\"metadata\":{\"approvalStatus\":\"%s\"}}]";
        assertThat(status(HttpMethod.POST, "/api/documents", draft.formatted("working"), null)).isEqualTo(200);
        assertThat(status(HttpMethod.POST, "/api/documents/pr.md/promote", "{\"to\":\"approved\"}", "eng")).isEqualTo(200);

        JsonNode again = JSON.readTree(call(HttpMethod.POST, "/api/documents", draft.formatted("approved"), null).getBody());
        assertThat(again.path("changes").get(0).path("status").asText())
                .as("identical to the promoted state").isEqualTo("UNCHANGED");

        JsonNode transitions = JSON.readTree(call(HttpMethod.GET, "/api/documents/pr.md/transitions", null, null).getBody());
        assertThat(transitions).hasSize(1);
        assertThat(transitions.get(0).path("from").asText()).isEqualTo("working");
        assertThat(transitions.get(0).path("to").asText()).isEqualTo("approved");
        assertThat(transitions.get(0).path("by").asText()).isEqualTo("eng");
        assertThat(transitions.get(0).path("at").asText()).isNotBlank();
        assertThat(status(HttpMethod.GET, "/api/documents/none.md/transitions", null, null)).isEqualTo(404);
    }
}
