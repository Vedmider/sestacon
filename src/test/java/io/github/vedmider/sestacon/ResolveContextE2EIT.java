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

/** Authored from dylext specs/S4.6-resolve-context.md: the resolveContext contract over HTTP. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.retrieval.mode=hybrid",
        "app.ingest.contextual=false",
        "spring.ai.vectorstore.pgvector.dimensions=384",
        "spring.autoconfigure.exclude=org.springframework.ai.model.transformers.autoconfigure.TransformersEmbeddingModelAutoConfiguration"
})
class ResolveContextE2EIT {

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

    private void ingest(String name, String text, String acl, String... fields) {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("files", new HttpEntity<>(new ByteArrayResource(text.getBytes()) {
            @Override
            public String getFilename() {
                return name;
            }
        }, headers(MediaType.TEXT_MARKDOWN)));
        form.add("sourceSystem", "test");
        if (acl != null) {
            form.add("aclTags", acl);
        }
        for (int i = 0; i + 1 < fields.length; i += 2) {
            form.add(fields[i], fields[i + 1]);
        }
        ResponseEntity<String> r = rest.postForEntity("/api/ingest", new HttpEntity<>(form,
                headers(MediaType.MULTIPART_FORM_DATA)), String.class);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(r.getBody()).isTrue();
    }

    private static HttpHeaders headers(MediaType type) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(type);
        return h;
    }

    private ResponseEntity<String> resolveRaw(String body, String roles) {
        HttpHeaders h = headers(MediaType.APPLICATION_JSON);
        if (roles != null) {
            h.add("X-Roles", roles);
        }
        return rest.exchange("/api/context/resolve", HttpMethod.POST, new HttpEntity<>(body, h), String.class);
    }

    private JsonNode resolve(String body, String roles) throws Exception {
        ResponseEntity<String> r = resolveRaw(body, roles);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(r.getBody()).isTrue();
        return JSON.readTree(r.getBody());
    }

    private static List<String> docs(JsonNode r) {
        List<String> out = new ArrayList<>();
        r.path("sections").forEach(s -> out.add(s.path("docId").asText() + "/" + s.path("matchedBy").asText()));
        return out;
    }

    @Test
    void symbolPathAndIntentMatchesAreRankedAndCarryTheContractFields() throws Exception {
        ingest("adr-cache.md", "# Cache ADR\nThe response cache is keyed by epoch.", null,
                "symbols", "dylext:src/main/java/x/ResponseCache.java:x.ResponseCache", "docType", "adr");
        ingest("web-std.md", "# Web standard\nControllers validate input.", null, "paths", "src/**/web/**");
        ingest("notes.md", "# Notes\nzorblax tuning advice for the planner.", null);

        JsonNode bySymbol = resolve("{\"targetSymbols\":[\"ResponseCache\"],\"targetPaths\":"
                + "[\"src/main/java/x/web/C.java\"],\"taskIntent\":\"zorblax tuning\"}", null);

        assertThat(docs(bySymbol)).containsSubsequence("adr-cache.md/symbol", "web-std.md/path", "notes.md/intent");
        JsonNode first = bySymbol.path("sections").get(0);
        assertThat(first.path("docVersion").asText()).hasSize(12);
        assertThat(first.path("approvalStatus").asText()).isEqualTo("approved");
        assertThat(first.path("docType").asText()).isEqualTo("adr");
        assertThat(first.path("stalenessStatus").asText()).isEqualTo("staleness_unverified");
        assertThat(first.path("staleReason").asText()).isEqualTo("repo_not_reconciled");
        assertThat(bySymbol.path("stalenessStatus").asText()).isEqualTo("staleness_unverified");

        JsonNode byFullId = resolve("{\"targetSymbols\":[\"dylext:src/main/java/x/ResponseCache.java:x.ResponseCache\"]}",
                null);
        assertThat(docs(byFullId)).containsExactly("adr-cache.md/symbol");
    }

    @Test
    void aLinkToAnotherReposSameNamedTypeIsNotReturned() throws Exception {
        ingest("billing.md", "# Billing store\nNever call it from the request thread.", null,
                "symbols", "billing:src/com/billing/PgStore.java:com.billing.PgStore");
        ingest("fx.md", "# Fx store\nCounts keys.", null, "symbols", "fx:src/fx/PgStore.java:fx.PgStore");

        JsonNode r = resolve("{\"repoId\":\"fx\",\"targetSymbols\":[\"fx:src/fx/PgStore.java:fx.PgStore\"]}", null);
        JsonNode bare = resolve("{\"repoId\":\"fx\",\"targetSymbols\":[\"PgStore\"]}", null);

        assertThat(docs(r)).containsExactly("fx.md/symbol");
        assertThat(docs(bare)).containsExactly("fx.md/symbol");
    }

    @Test
    void draftsHistoricalAndRestrictedDocumentsAreFiltered() throws Exception {
        ingest("draft.md", "# Draft\nproposal text", null, "paths", "**/*.java", "approvalStatus", "working");
        ingest("old.md", "# Old\nold text", null, "paths", "**/*.java", "approvalStatus", "historical");
        ingest("secret.md", "# Secret\nsecret text", "engineering", "paths", "**/*.java");

        String req = "{\"targetPaths\":[\"A.java\"]";
        assertThat(docs(resolve(req + "}", null))).isEmpty();
        assertThat(docs(resolve(req + ",\"includeWorkingDrafts\":true}", null))).containsExactly("draft.md/path");
        assertThat(docs(resolve(req + "}", "engineering"))).containsExactly("secret.md/path");
    }

    @Test
    void theBudgetLimitsSectionsAndAMissingTargetIsRejected() throws Exception {
        StringBuilder big = new StringBuilder("# Big\n");
        for (int i = 0; i < 40; i++) {
            big.append("## Part ").append(i).append("\n").append("word ".repeat(60)).append("\n");
        }
        ingest("big.md", big.toString(), null, "symbols", "Big");

        JsonNode small = resolve("{\"targetSymbols\":[\"Big\"],\"tokenBudget\":1000}", null);
        assertThat(small.path("sections").size()).isGreaterThan(0);
        assertThat(small.path("omittedCount").asInt()).isGreaterThan(0);

        assertThat(resolveRaw("{\"repoId\":\"r\"}", null).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void reingestingTheSameContentWithNewLinksUpdatesThem() throws Exception {
        ingest("x.md", "# X\nsame text", null, "symbols", "Alpha");
        ingest("x.md", "# X\nsame text", null, "symbols", "Beta");

        assertThat(docs(resolve("{\"targetSymbols\":[\"Alpha\"]}", null))).isEmpty();
        assertThat(docs(resolve("{\"targetSymbols\":[\"Beta\"]}", null))).containsExactly("x.md/symbol");
    }

    @Test
    void anUnknownApprovalStatusIsRejectedAtIngest() {
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("files", new HttpEntity<>(new ByteArrayResource("# A\nx".getBytes()) {
            @Override
            public String getFilename() {
                return "a.md";
            }
        }, headers(MediaType.TEXT_MARKDOWN)));
        form.add("approvalStatus", "bogus");

        ResponseEntity<String> r = rest.postForEntity("/api/ingest", new HttpEntity<>(form,
                headers(MediaType.MULTIPART_FORM_DATA)), String.class);

        assertThat(r.getStatusCode().value()).isEqualTo(400);
    }
}
