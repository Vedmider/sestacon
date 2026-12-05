package io.github.vedmider.sestacon.adapter.out.store;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.sestacon.domain.model.DocumentChunk;
import io.github.vedmider.sestacon.domain.port.out.EmbeddingProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** dylext S5.31 UC-G31.5: ingest embeds chunks in batches and inserts them in batches, not one call per chunk. */
class HybridPgDocumentStoreBatchTest {

    @Test
    void seventyChunksAreThreeEmbeddingCallsAndThreeInsertBatches() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        EmbeddingProvider embeddings = mock(EmbeddingProvider.class);
        when(embeddings.embedAll(anyList())).thenAnswer(i -> {
            List<float[]> out = new ArrayList<>();
            for (int k = 0; k < ((List<?>) i.getArgument(0)).size(); k++) {
                out.add(new float[] {1, 0});
            }
            return out;
        });
        List<DocumentChunk> chunks = new ArrayList<>();
        for (int i = 0; i < 70; i++) {
            chunks.add(new DocumentChunk("d", "s" + i, "text " + i, Map.of(), List.of(DocumentChunk.PUBLIC)));
        }

        new HybridPgDocumentStore(jdbc, embeddings, new ObjectMapper(), 60, "english").add(chunks);

        verify(embeddings, times(3)).embedAll(anyList());
        verify(embeddings, never()).embed(anyString());
        verify(jdbc, times(3)).batchUpdate(eq(HybridPgDocumentStore.INSERT_CHUNK), anyList());
        verify(jdbc, never()).update(eq(HybridPgDocumentStore.INSERT_CHUNK), (Object[]) org.mockito.ArgumentMatchers.any());
    }
}
