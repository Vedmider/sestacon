package io.github.vedmider.sestacon.adapter.in.web;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.vedmider.sestacon.domain.port.out.DocumentStore;
import io.github.vedmider.sestacon.domain.port.out.EmbeddingProvider;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** Authored from dylext specs/S5.11a-sestacon-embed-endpoint.md (UC-G11.10). */
@WebMvcTest(controllers = EmbedController.class,
        excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
                classes = io.github.vedmider.sestacon.ratelimit.WebConfig.class))
class EmbedControllerWebTest {

    @Autowired
    private MockMvc mockMvc;
    @MockBean
    private EmbeddingProvider embeddings;
    @MockBean
    private DocumentStore store;

    private org.springframework.test.web.servlet.ResultActions embed(String body, String roles) throws Exception {
        var req = post("/api/embed").contentType(MediaType.APPLICATION_JSON).content(body);
        return mockMvc.perform(roles == null ? req : req.header("X-Roles", roles));
    }

    @Test
    void returnsOneVectorPerTextInOrderAndStoresNothing() throws Exception {
        when(embeddings.embedAll(anyList())).thenReturn(List.of(new float[]{1f, 0f}, new float[]{0f, 1f}));
        when(embeddings.dimensions()).thenReturn(2);

        embed("{\"texts\":[\"a\",\"b\"]}", "indexer").andExpect(status().isOk())
                .andExpect(jsonPath("$.dimensions").value(2))
                .andExpect(jsonPath("$.vectors.length()").value(2))
                .andExpect(jsonPath("$.vectors[1][1]").value(1.0));
        Mockito.verifyNoInteractions(store);
    }

    @Test
    void theIndexerRoleIsRequired() throws Exception {
        embed("{\"texts\":[\"a\"]}", null).andExpect(status().isForbidden());
        embed("{\"texts\":[\"a\"]}", "eng").andExpect(status().isForbidden());
    }

    @Test
    void oversizedOrInvalidBatchesAreRejected() throws Exception {
        embed("{\"texts\":[]}", "indexer").andExpect(status().isBadRequest());
        embed("{\"texts\":[\" \"]}", "indexer").andExpect(status().isBadRequest());
        embed("{\"texts\":[\"" + "x".repeat(8001) + "\"]}", "indexer").andExpect(status().isBadRequest());
        StringBuilder many = new StringBuilder("{\"texts\":[");
        for (int i = 0; i < 257; i++) {
            many.append(i == 0 ? "" : ",").append("\"t\"");
        }
        embed(many.append("]}").toString(), "indexer").andExpect(status().isBadRequest());
        embed("{\"texts\":[\"a\"],\"model\":\"other-model\"}", "indexer").andExpect(status().isBadRequest());
    }

    @Test
    void theReportedModelNamesTheConfiguredModelSoAClientCanDetectAChange() throws Exception {
        when(embeddings.embedAll(anyList())).thenReturn(List.<float[]>of(new float[]{1f, 0f}));
        when(embeddings.dimensions()).thenReturn(2);

        embed("{\"texts\":[\"a\"]}", "indexer").andExpect(status().isOk())
                .andExpect(jsonPath("$.model").value("local:all-MiniLM-L6-v2/2"));
        embed("{\"texts\":[\"a\"],\"model\":\"local:all-MiniLM-L6-v2/2\"}", "indexer").andExpect(status().isOk());
    }
}
