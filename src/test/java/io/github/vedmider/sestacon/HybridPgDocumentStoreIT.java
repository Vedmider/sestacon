package io.github.vedmider.sestacon;

import io.github.vedmider.sestacon.adapter.out.store.HybridPgDocumentStore;
import io.github.vedmider.sestacon.domain.model.DocumentChunk;
import io.github.vedmider.sestacon.domain.model.RetrievedChunk;
import io.github.vedmider.sestacon.domain.port.out.ChatProvider;
import io.github.vedmider.sestacon.domain.port.out.DocumentStore;
import io.github.vedmider.sestacon.support.DeterministicEmbeddingModel;
import io.github.vedmider.sestacon.support.FakeChatProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves the hybrid store fuses vector + full-text retrieval, enforces RBAC before
 * ranking, and merges with RRF — in one SQL round-trip against a real pgvector database.
 */
@Testcontainers
@SpringBootTest(properties = {
        "app.retrieval.mode=hybrid",
        "spring.ai.vectorstore.pgvector.dimensions=384",
        "spring.autoconfigure.exclude=org.springframework.ai.model.transformers.autoconfigure.TransformersEmbeddingModelAutoConfiguration"
})
class HybridPgDocumentStoreIT {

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

    @Autowired
    private DocumentStore store;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void seed() {
        jdbc.execute("TRUNCATE TABLE rag_chunks");
        store.add(List.of(
                new DocumentChunk("public-doc", "s1",
                        "The quarterly revenue report mentions zorblax metrics.",
                        java.util.Map.of(), List.of(DocumentChunk.PUBLIC)),
                new DocumentChunk("eng-doc", "s2",
                        "Internal zorblax calibration failed with error ERR-503-GATEWAY.",
                        java.util.Map.of(), List.of("engineering"))));
    }

    @Test
    void storeIsTheHybridImplementation() {
        assertThat(store).isInstanceOf(HybridPgDocumentStore.class);
    }

    @Test
    void rbacHidesRestrictedChunksFromCallersWithoutTheRole() {
        List<String> sources = store.search("zorblax", 10, List.of()).stream()
                .map(RetrievedChunk::source).toList();

        assertThat(sources).contains("public-doc");
        assertThat(sources).doesNotContain("eng-doc");
    }

    @Test
    void rbacRevealsRestrictedChunksToCallersWithTheRole() {
        List<String> sources = store.search("zorblax", 10, List.of("engineering")).stream()
                .map(RetrievedChunk::source).toList();

        assertThat(sources).contains("public-doc", "eng-doc");
    }

    @Test
    void fullTextCatchesExactErrorCodeThatVectorsScramble() {
        List<String> sources = store.search("ERR-503-GATEWAY", 10, List.of("engineering")).stream()
                .map(RetrievedChunk::source).toList();

        assertThat(sources).contains("eng-doc");
    }

    @Test
    void replaceOverwritesAllChunksOfADocumentInsteadOfAppending() {
        store.replace(List.of(
                new DocumentChunk("public-doc", "v2", "revised revenue figures for zorblax",
                        java.util.Map.of(), List.of(DocumentChunk.PUBLIC))), List.of());

        Integer rows = jdbc.queryForObject(
                "SELECT count(*) FROM rag_chunks WHERE document_id = 'public-doc'", Integer.class);
        assertThat(rows).isEqualTo(1);
        assertThat(store.search("zorblax", 10, List.of()).stream().map(RetrievedChunk::source))
                .contains("public-doc");
    }

    @Test
    void deleteByDocumentIdRemovesOnlyThatDocument() {
        int removed = store.deleteByDocumentId("public-doc", List.of());

        assertThat(removed).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM rag_chunks", Integer.class)).isEqualTo(1);
        assertThat(store.search("zorblax", 10, List.of("engineering")).stream()
                .map(RetrievedChunk::source)).containsExactly("eng-doc");
    }

    @Test
    void deleteOfUnknownDocumentIsANoOp() {
        assertThat(store.deleteByDocumentId("does-not-exist", List.of())).isZero();
    }

    @Test
    void deleteIsAllOrNothingWhenCallerCannotSeeEveryChunk() {
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM rag_chunks WHERE document_id = 'eng-doc'", Integer.class))
                .isEqualTo(1);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> store.deleteByDocumentId("eng-doc", List.of()))
                .isInstanceOf(DocumentStore.DeleteNotPermittedException.class);

        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM rag_chunks WHERE document_id = 'eng-doc'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void callerWithTheRoleMayDeleteARestrictedDocument() {
        assertThat(store.deleteByDocumentId("eng-doc", List.of("engineering"))).isEqualTo(1);
    }

    @Test
    void isReadableIsTrueOnlyWhenTheCallerCanSeeTheWholeDocument() {
        assertThat(store.isReadable("public-doc", List.of())).isTrue();
        assertThat(store.isReadable("eng-doc", List.of())).isFalse();
        assertThat(store.isReadable("eng-doc", List.of("engineering"))).isTrue();
    }

    @Test
    void isReadableIsFalseForAnUnknownDocument() {
        assertThat(store.isReadable("does-not-exist", List.of("engineering"))).isFalse();
    }

    @Test
    void aContentFreeSurrogateChunkIsNotReturnedByRetrieval() {
        // PT-01: an unreadable upload yields a filename surrogate (extracted=false); it must never be
        // returned by retrieval, even when the query matches its filename. (The store has no score floor,
        // so unrelated seeded docs may still come back — we only assert the surrogate itself is excluded.)
        store.add(List.of(new DocumentChunk("garbage.pdf", "chunk-0", "[garbage.pdf]",
                java.util.Map.of("source", "garbage.pdf", "extracted", false),
                List.of(DocumentChunk.PUBLIC))));

        assertThat(store.search("garbage.pdf", 10, List.of()))
                .noneMatch(c -> "garbage.pdf".equals(c.source()));
    }

    @Test
    void sourceTokensAreStoredAtIngestAndSummedWithoutRereadingContent() {
        String text = "The quarterly revenue report mentions zorblax metrics.";

        assertThat(jdbc.queryForObject("SELECT (metadata->>'tokens')::int FROM rag_chunks WHERE document_id='public-doc'",
                Integer.class)).isEqualTo(io.github.vedmider.sestacon.application.TokenEstimate.count(text));
        assertThat(store.sourceTokens("public-doc"))
                .isEqualTo(io.github.vedmider.sestacon.application.TokenEstimate.count(text));
    }

    @Test
    void sourceTokensStillCountLegacyChunksWithoutAStoredCount() {
        jdbc.update("UPDATE rag_chunks SET metadata = metadata - 'tokens' WHERE document_id='public-doc'");

        assertThat(store.sourceTokens("public-doc")).isEqualTo(io.github.vedmider.sestacon.application.TokenEstimate
                .count("The quarterly revenue report mentions zorblax metrics."));
    }

    @Test
    void documentContentReturnsAllChunksInIngestionOrderForAReadableDocument() {
        store.add(List.of(
                new DocumentChunk("multi-doc", "intro", "first part", java.util.Map.of(), List.of(DocumentChunk.PUBLIC)),
                new DocumentChunk("multi-doc", "details", "second part", java.util.Map.of(), List.of(DocumentChunk.PUBLIC))));

        var content = store.documentContent("multi-doc", List.of()).orElseThrow();

        assertThat(content.documentId()).isEqualTo("multi-doc");
        assertThat(content.parts()).extracting(p -> p.sectionPath() + "=" + p.content())
                .containsExactly("intro=first part", "details=second part");
    }

    @Test
    void documentContentOfARestrictedOrUnknownDocumentIsIndistinguishablyEmpty() {
        assertThat(store.documentContent("eng-doc", List.of())).isEmpty();
        assertThat(store.documentContent("never-ingested", List.of())).isEmpty();
        assertThat(store.documentContent("eng-doc", List.of("engineering"))).isPresent();
    }

    @Test
    void documentContentIsAllOrNothingWhenOnlySomeChunksAreRestricted() {
        store.add(List.of(
                new DocumentChunk("mixed-doc", "open", "visible", java.util.Map.of(), List.of(DocumentChunk.PUBLIC)),
                new DocumentChunk("mixed-doc", "closed", "secret", java.util.Map.of(), List.of("engineering"))));

        assertThat(store.documentContent("mixed-doc", List.of())).isEmpty();
        assertThat(store.documentContent("mixed-doc", List.of("engineering"))).isPresent();
    }
}
