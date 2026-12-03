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
        assertThat(first.path("truncated").asBoolean()).as("fits: not truncated").isFalse();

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

    private static final String BIG = "# Big rule\nRule line 1 says the cache must be keyed by epoch and never by wall clock.\nRule line 2 says the cache must be keyed by epoch and never by wall clock.\nRule line 3 says the cache must be keyed by epoch and never by wall clock.\nRule line 4 says the cache must be keyed by epoch and never by wall clock.\nRule line 5 says the cache must be keyed by epoch and never by wall clock.\nRule line 6 says the cache must be keyed by epoch and never by wall clock.\nRule line 7 says the cache must be keyed by epoch and never by wall clock.\nRule line 8 says the cache must be keyed by epoch and never by wall clock.\nRule line 9 says the cache must be keyed by epoch and never by wall clock.\nRule line 10 says the cache must be keyed by epoch and never by wall clock.\nRule line 11 says the cache must be keyed by epoch and never by wall clock.\nRule line 12 says the cache must be keyed by epoch and never by wall clock.\nRule line 13 says the cache must be keyed by epoch and never by wall clock.\nRule line 14 says the cache must be keyed by epoch and never by wall clock.\nRule line 15 says the cache must be keyed by epoch and never by wall clock.\nRule line 16 says the cache must be keyed by epoch and never by wall clock.\nRule line 17 says the cache must be keyed by epoch and never by wall clock.\nRule line 18 says the cache must be keyed by epoch and never by wall clock.\nRule line 19 says the cache must be keyed by epoch and never by wall clock.\nRule line 20 says the cache must be keyed by epoch and never by wall clock.\nRule line 21 says the cache must be keyed by epoch and never by wall clock.\nRule line 22 says the cache must be keyed by epoch and never by wall clock.\nRule line 23 says the cache must be keyed by epoch and never by wall clock.\nRule line 24 says the cache must be keyed by epoch and never by wall clock.\nRule line 25 says the cache must be keyed by epoch and never by wall clock.\nRule line 26 says the cache must be keyed by epoch and never by wall clock.\nRule line 27 says the cache must be keyed by epoch and never by wall clock.\nRule line 28 says the cache must be keyed by epoch and never by wall clock.\nRule line 29 says the cache must be keyed by epoch and never by wall clock.\nRule line 30 says the cache must be keyed by epoch and never by wall clock.\nRule line 31 says the cache must be keyed by epoch and never by wall clock.\nRule line 32 says the cache must be keyed by epoch and never by wall clock.\nRule line 33 says the cache must be keyed by epoch and never by wall clock.\nRule line 34 says the cache must be keyed by epoch and never by wall clock.\nRule line 35 says the cache must be keyed by epoch and never by wall clock.\nRule line 36 says the cache must be keyed by epoch and never by wall clock.\nRule line 37 says the cache must be keyed by epoch and never by wall clock.\nRule line 38 says the cache must be keyed by epoch and never by wall clock.\nRule line 39 says the cache must be keyed by epoch and never by wall clock.\nRule line 40 says the cache must be keyed by epoch and never by wall clock.\n";

    @Test
    void anOversizedSectionIsTruncatedAtABoundaryWithinBudget() throws Exception {
        ingest("big.md", BIG, null, "symbols", "fx:src/A.java:fx.A");

        JsonNode r = resolve("{\"repoId\":\"fx\",\"targetSymbols\":[\"fx:src/A.java:fx.A\"],\"tokenBudget\":60}", null);

        assertThat(r.path("sections")).hasSize(1);
        JsonNode s = r.path("sections").get(0);
        assertThat(s.path("truncated").asBoolean()).isTrue();
        assertThat(s.path("text").asText()).endsWith("clock.").startsWith("# Big rule");
        assertThat(io.github.vedmider.sestacon.application.TokenEstimate.count(s.path("text").asText()))
                .isLessThanOrEqualTo(60);
        assertThat(r.path("omittedCount").asInt()).isZero();
    }

    @Test
    void belowTheMinimumTheSectionIsOmitted() throws Exception {
        ingest("big.md", BIG, null, "symbols", "fx:src/A.java:fx.A");

        JsonNode r = resolve("{\"repoId\":\"fx\",\"targetSymbols\":[\"fx:src/A.java:fx.A\"],\"tokenBudget\":8}", null);

        assertThat(r.path("sections")).isEmpty();
        assertThat(r.path("omittedCount").asInt()).isEqualTo(1);
    }

    @Test
    void onlyOneSectionIsTruncatedAndLaterSmallOnesStillFit() throws Exception {
        ingest("big.md", BIG, null, "symbols", "fx:src/A.java:fx.A");
        ingest("big2.md", BIG.replace("Big rule", "Other big rule"), null, "symbols", "fx:src/A.java:fx.A");
        ingest("small.md", "# Small\nShort note.", null, "symbols", "fx:src/A.java:fx.A");

        JsonNode r = resolve("{\"repoId\":\"fx\",\"targetSymbols\":[\"fx:src/A.java:fx.A\"],\"tokenBudget\":120}", null);

        long truncated = 0;
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (JsonNode s : r.path("sections")) {
            truncated += s.path("truncated").asBoolean() ? 1 : 0;
            ids.add(s.path("docId").asText());
        }
        assertThat(truncated).isEqualTo(1);
        assertThat(ids).contains("small.md");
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

    private void chunks(String json) {
        ResponseEntity<String> r = rest.exchange("/api/documents", HttpMethod.POST,
                new HttpEntity<>(json, headers(MediaType.APPLICATION_JSON)), String.class);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(r.getBody()).isTrue();
    }

    private static List<String> sectionsOf(JsonNode r) {
        List<String> out = new ArrayList<>();
        r.path("sections").forEach(s -> out.add(s.path("docId").asText() + "#" + s.path("sectionPath").asText()));
        return out;
    }

    /** Authored from dylext specs/S5.25-knowledge-lifecycle-drift.md (UC-G25.1). */
    @Test
    void perSectionLinksReturnOnlyLinkedSections() throws Exception {
        chunks("[{\"documentId\":\"ps.md\",\"sectionPath\":\"Alpha\",\"content\":\"alpha text\","
                + "\"metadata\":{\"symbols\":[\"r:A.java:A#alpha()\"]}},"
                + "{\"documentId\":\"ps.md\",\"sectionPath\":\"Beta\",\"content\":\"beta text\","
                + "\"metadata\":{\"symbols\":[\"r:B.java:B#beta()\"]}},"
                + "{\"documentId\":\"ps.md\",\"sectionPath\":\"Intro\",\"content\":\"no links here\"}]");

        assertThat(sectionsOf(resolve("{\"repoId\":\"r\",\"targetSymbols\":[\"r:A.java:A#alpha()\"]}", null)))
                .containsExactly("ps.md#Alpha");
        assertThat(sectionsOf(resolve("{\"repoId\":\"r\",\"targetSymbols\":[\"r:B.java:B#beta()\"]}", null)))
                .as("a link on a later section is found too").containsExactly("ps.md#Beta");
    }

    @Test
    void aDocumentLevelLinkStillReturnsEverySection() throws Exception {
        chunks("[{\"documentId\":\"dl.md\",\"sectionPath\":\"One\",\"content\":\"one\","
                + "\"metadata\":{\"symbols\":[\"r:C.java:C\"]}},"
                + "{\"documentId\":\"dl.md\",\"sectionPath\":\"Two\",\"content\":\"two\","
                + "\"metadata\":{\"symbols\":[\"r:C.java:C\"]}}]");

        assertThat(sectionsOf(resolve("{\"repoId\":\"r\",\"targetSymbols\":[\"r:C.java:C\"]}", null)))
                .containsExactly("dl.md#One", "dl.md#Two");
    }
}
