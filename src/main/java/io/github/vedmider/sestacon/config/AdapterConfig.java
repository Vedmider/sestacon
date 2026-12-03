package io.github.vedmider.sestacon.config;

import io.github.vedmider.sestacon.adapter.out.ai.OpenAiEmbeddingProvider;
import io.github.vedmider.sestacon.adapter.out.ai.SpringAiChatProvider;
import io.github.vedmider.sestacon.adapter.out.ai.SpringAiEmbeddingProvider;
import io.github.vedmider.sestacon.adapter.out.cache.RedisAnswerCache;
import io.github.vedmider.sestacon.adapter.out.parser.TikaDocumentParser;
import io.github.vedmider.sestacon.adapter.out.store.HybridPgDocumentStore;
import io.github.vedmider.sestacon.adapter.out.store.PgDocumentVersionStore;
import io.github.vedmider.sestacon.domain.port.out.AnswerCache;
import io.github.vedmider.sestacon.domain.port.out.ChatProvider;
import io.github.vedmider.sestacon.domain.port.out.DocumentParser;
import io.github.vedmider.sestacon.domain.port.out.DocumentStore;
import io.github.vedmider.sestacon.domain.port.out.DocumentVersionStore;
import io.github.vedmider.sestacon.domain.port.out.EmbeddingProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.client.ClientHttpRequestFactories;
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * Wires the default outbound adapters for each domain port. Every bean is
 * {@code @ConditionalOnMissingBean} on its port type, so providing your own
 * implementation of any port (a new AI provider, a different store, etc.) transparently
 * replaces the default — the business logic is untouched. Declared as an
 * auto-configuration so it is evaluated after application/test beans.
 */
@AutoConfiguration
public class AdapterConfig {

    @Bean
    @ConditionalOnMissingBean(ChatProvider.class)
    ChatProvider chatProvider(ChatClient.Builder chatClientBuilder) {
        return new SpringAiChatProvider(chatClientBuilder);
    }

    @Bean
    @ConditionalOnMissingBean(EmbeddingProvider.class)
    @ConditionalOnProperty(name = "app.embedding.provider", havingValue = "local", matchIfMissing = true)
    EmbeddingProvider localEmbeddingProvider(EmbeddingModel embeddingModel) {
        return new SpringAiEmbeddingProvider(embeddingModel);
    }

    @Bean
    @ConditionalOnMissingBean(EmbeddingProvider.class)
    @ConditionalOnProperty(name = "app.embedding.provider", havingValue = "openai")
    EmbeddingProvider openAiEmbeddingProvider(EmbeddingProperties props, HttpClientProperties http) {
        RestClient.Builder builder = RestClient.builder()
                .baseUrl(props.getOpenai().getBaseUrl())
                .requestFactory(timeoutFactory(http));
        if (StringUtils.hasText(props.getOpenai().getApiKey())) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + props.getOpenai().getApiKey());
        }
        return new OpenAiEmbeddingProvider(builder.build(), props.getOpenai().getModel(),
                props.getDimensions());
    }

    /** Applies connect/read timeouts to every autoconfigured RestClient — including the
     *  one Spring AI builds for the chat model — so a hung upstream can't pin threads. */
    @Bean
    RestClientCustomizer httpTimeoutCustomizer(HttpClientProperties http) {
        ClientHttpRequestFactory factory = timeoutFactory(http);
        return builder -> builder.requestFactory(factory);
    }

    private static ClientHttpRequestFactory timeoutFactory(HttpClientProperties http) {
        return ClientHttpRequestFactories.get(ClientHttpRequestFactorySettings.DEFAULTS
                .withConnectTimeout(http.getConnectTimeout())
                .withReadTimeout(http.getReadTimeout()));
    }

    @Bean
    @ConditionalOnMissingBean(DocumentStore.class)
    DocumentStore hybridDocumentStore(JdbcTemplate jdbcTemplate, EmbeddingProvider embeddingProvider,
                                      ObjectMapper objectMapper, RetrievalProperties retrievalProps) {
        return new HybridPgDocumentStore(jdbcTemplate, embeddingProvider, objectMapper,
                retrievalProps.getRrfK(), retrievalProps.getTextSearchConfig(), lexicalFor(retrievalProps.getMode()));
    }

    /** S5.12: hybrid (default) keeps the full-text arm; vector turns it off; anything else is a config error. */
    static boolean lexicalFor(String mode) {
        if (mode == null || mode.isBlank() || mode.equalsIgnoreCase("hybrid")) {
            return true;
        }
        if (mode.equalsIgnoreCase("vector")) {
            return false;
        }
        throw new IllegalArgumentException("app.retrieval.mode must be hybrid or vector, was: " + mode);
    }

    @Bean
    @ConditionalOnMissingBean(io.github.vedmider.sestacon.domain.port.out.DriftStore.class)
    io.github.vedmider.sestacon.domain.port.out.DriftStore driftStore(JdbcTemplate jdbcTemplate) {
        return new io.github.vedmider.sestacon.adapter.out.store.PgDriftStore(jdbcTemplate);
    }

    @Bean
    @ConditionalOnMissingBean(io.github.vedmider.sestacon.domain.port.out.TransitionStore.class)
    io.github.vedmider.sestacon.domain.port.out.TransitionStore transitionStore(JdbcTemplate jdbcTemplate) {
        return new io.github.vedmider.sestacon.adapter.out.store.PgTransitionStore(jdbcTemplate);
    }

    @Bean
    @ConditionalOnMissingBean(DocumentVersionStore.class)
    DocumentVersionStore documentVersionStore(JdbcTemplate jdbcTemplate) {
        return new PgDocumentVersionStore(jdbcTemplate);
    }

    @Bean
    @ConditionalOnMissingBean(AnswerCache.class)
    AnswerCache answerCache(StringRedisTemplate redis, ObjectMapper objectMapper,
                            CacheProperties properties, org.springframework.core.env.Environment env) {
        return new RedisAnswerCache(redis, objectMapper, properties, RedisAnswerCache.fingerprint(env));
    }

    @Bean
    @ConditionalOnMissingBean(DocumentParser.class)
    DocumentParser documentParser() {
        return new TikaDocumentParser();
    }
}
