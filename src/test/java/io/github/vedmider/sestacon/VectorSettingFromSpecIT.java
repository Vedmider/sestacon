package io.github.vedmider.sestacon;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.sestacon.adapter.out.store.HybridPgDocumentStore;
import io.github.vedmider.sestacon.config.LegacyVectorStoreCheck;
import io.github.vedmider.sestacon.domain.port.out.DocumentStore;
import io.github.vedmider.sestacon.support.DeterministicEmbeddingModel;
import io.github.vedmider.sestacon.support.FakeChatProvider;
import io.github.vedmider.sestacon.domain.port.out.ChatProvider;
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

/** Authored from dylext specs/S5.12-vector-mode-as-hybrid-setting.md (UC-G12.2 store, UC-G12.7). */
@Testcontainers
@SpringBootTest(properties = {
        "app.retrieval.mode=vector",
        "app.ingest.contextual=false",
        "spring.autoconfigure.exclude=org.springframework.ai.model.transformers.autoconfigure.TransformersEmbeddingModelAutoConfiguration"
})
class VectorSettingFromSpecIT {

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
    private LegacyVectorStoreCheck legacy;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void vectorModeIsTheHybridStoreWithTheFullTextArmOff() {
        assertThat(store).isInstanceOf(HybridPgDocumentStore.class);
        assertThat(((HybridPgDocumentStore) store).lexical()).isFalse();
    }

    @Test
    void leftoverVectorStoreRowsAreReported() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS vector_store (id uuid PRIMARY KEY, content text)");
        jdbc.execute("INSERT INTO vector_store VALUES (gen_random_uuid(), 'old chunk'), (gen_random_uuid(), 'old 2')");

        assertThat(legacy.leftover()).isEqualTo(2);
        jdbc.execute("DROP TABLE vector_store");
        assertThat(legacy.leftover()).isZero();
    }
}
