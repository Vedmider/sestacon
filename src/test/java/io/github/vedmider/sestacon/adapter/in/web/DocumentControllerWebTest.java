package io.github.vedmider.sestacon.adapter.in.web;

import io.github.vedmider.sestacon.domain.model.DocumentChunk;
import io.github.vedmider.sestacon.domain.model.DocumentVersion;
import io.github.vedmider.sestacon.domain.port.in.DeleteDocumentUseCase;
import io.github.vedmider.sestacon.domain.port.in.DocumentVersionUseCase;
import io.github.vedmider.sestacon.domain.port.in.IngestChunksUseCase;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = DocumentController.class,
        excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
                classes = io.github.vedmider.sestacon.ratelimit.WebConfig.class))
class DocumentControllerWebTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private IngestChunksUseCase ingestion;

    @MockBean
    private DeleteDocumentUseCase deletion;

    @MockBean
    private DocumentVersionUseCase versions;

    @MockBean
    private io.github.vedmider.sestacon.domain.port.in.GetDocumentUseCase documents;

    @MockBean
    private io.github.vedmider.sestacon.config.IngestProperties properties;

    @org.junit.jupiter.api.BeforeEach
    void stubLimits() {
        when(properties.getMaxChunksPerRequest()).thenReturn(1000);
        when(properties.getMaxChunkContentBytes()).thenReturn(1024L * 1024);
    }

    @Test
    void storesChunksFromStandardContract() throws Exception {
        when(ingestion.ingestWithVersions(anyList(), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(new io.github.vedmider.sestacon.domain.port.in.IngestChunksUseCase.IngestChunksResult(
                        2, List.of(new io.github.vedmider.sestacon.domain.model.DocumentDiff(
                                "manual.pdf", io.github.vedmider.sestacon.domain.model.DocumentDiff.Status.NEW,
                                List.of("0:Ch1", "1:")))));

        mockMvc.perform(post("/api/documents").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                [
                                  {"documentId":"manual.pdf","sectionPath":"Ch1","content":"brake torque is 120Nm",
                                   "metadata":{"lang":"en"},"aclTags":["engineering"]},
                                  {"documentId":"manual.pdf","content":"error ERR-503-GATEWAY"}
                                ]"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stored").value(2))
                .andExpect(jsonPath("$.changes[0].documentId").value("manual.pdf"))
                .andExpect(jsonPath("$.changes[0].status").value("NEW"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<DocumentChunk>> captor = ArgumentCaptor.forClass(List.class);
        org.mockito.Mockito.verify(ingestion).ingestWithVersions(captor.capture(), org.mockito.ArgumentMatchers.anyString());
        List<DocumentChunk> sent = captor.getValue();
        assertThat(sent).hasSize(2);
        assertThat(sent.get(0).aclTags()).containsExactly("engineering");
        assertThat(sent.get(1).aclTags()).containsExactly(DocumentChunk.PUBLIC);
        assertThat(sent.get(1).sectionPath()).isEmpty();
    }

    @Test
    void emptyArrayReturns400() throws Exception {
        mockMvc.perform(post("/api/documents").contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void tooManyChunksReturns413() throws Exception {
        // PT-02: the pre-chunked endpoint must bound intake like the file endpoint does.
        when(properties.getMaxChunksPerRequest()).thenReturn(2);
        String body = "[" + String.join(",", java.util.Collections.nCopies(3,
                "{\"documentId\":\"d\",\"content\":\"x\"}")) + "]";
        mockMvc.perform(post("/api/documents").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test
    void anOversizedChunkReturns413() throws Exception {
        when(properties.getMaxChunkContentBytes()).thenReturn(8L);
        mockMvc.perform(post("/api/documents").contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"documentId\":\"d\",\"content\":\"way too long content\"}]"))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test
    void blankContentReturns400() throws Exception {
        mockMvc.perform(post("/api/documents").contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"documentId\":\"d\",\"content\":\"  \"}]"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deleteReturnsRemovedCount() throws Exception {
        when(deletion.delete(eq("law:gdpr"), eq(List.of()))).thenReturn(4);

        mockMvc.perform(delete("/api/documents/{id}", "law:gdpr"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentId").value("law:gdpr"))
                .andExpect(jsonPath("$.deleted").value(4));
    }

    @Test
    void deleteOfUnknownDocumentIsIdempotentZero() throws Exception {
        when(deletion.delete(eq("missing"), eq(List.of()))).thenReturn(0);

        mockMvc.perform(delete("/api/documents/{id}", "missing"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(0));
    }

    @Test
    void deletePassesXRolesThrough() throws Exception {
        when(deletion.delete(eq("law:gdpr"), eq(List.of("legal")))).thenReturn(2);

        mockMvc.perform(delete("/api/documents/{id}", "law:gdpr").header("X-Roles", "legal"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(2));

        verify(deletion).delete("law:gdpr", List.of("legal"));
    }

    @Test
    void deleteRefusedByRbacIsOpaqueZero() throws Exception {
        // PT-03: a caller who cannot see the whole document gets the same 200/deleted=0 as an unknown
        // id, so the service already resolved the RBAC refusal to 0 — no 403 that reveals existence.
        when(deletion.delete(eq("eng-only"), eq(List.of()))).thenReturn(0);

        mockMvc.perform(delete("/api/documents/{id}", "eng-only"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(0));
    }

    @Test
    void versionReturnsStoredIdentity() throws Exception {
        when(versions.version(eq("manual.pdf"), anyList())).thenReturn(java.util.Optional.of(
                new DocumentVersion("manual.pdf", "deadbeef", 1234L, 2,
                        java.util.Map.of("chunk-0", "h0", "chunk-1", "h1"))));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/documents/{id}/version", "manual.pdf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.docHash").value("deadbeef"))
                .andExpect(jsonPath("$.chunkCount").value(2))
                .andExpect(jsonPath("$.sectionHashes['chunk-0']").value("h0"));
    }

    @Test
    void versionPassesXRolesThrough() throws Exception {
        when(versions.version(eq("manual.pdf"), eq(List.of("legal")))).thenReturn(java.util.Optional.of(
                new DocumentVersion("manual.pdf", "deadbeef", 1L, 1, java.util.Map.of())));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/documents/{id}/version", "manual.pdf").header("X-Roles", "legal"))
                .andExpect(status().isOk());

        verify(versions).version("manual.pdf", List.of("legal"));
    }

    @Test
    void versionOfUnknownOrRestrictedDocumentReturns404() throws Exception {
        when(versions.version(eq("nope"), anyList())).thenReturn(java.util.Optional.empty());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/documents/{id}/version", "nope"))
                .andExpect(status().isNotFound());
    }

    @Test
    void getDocumentReturnsItsChunksAndPassesTheCallersRoles() throws Exception {
        when(documents.get(org.mockito.ArgumentMatchers.eq("manual.pdf"), org.mockito.ArgumentMatchers.eq(List.of("engineering"))))
                .thenReturn(java.util.Optional.of(new io.github.vedmider.sestacon.domain.model.DocumentContent(
                        "manual.pdf", List.of(new io.github.vedmider.sestacon.domain.model.DocumentContent.Part("Ch1", "brake torque")))));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/documents/manual.pdf").header("X-Roles", "engineering"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentId").value("manual.pdf"))
                .andExpect(jsonPath("$.chunks[0].sectionPath").value("Ch1"))
                .andExpect(jsonPath("$.chunks[0].content").value("brake torque"));
    }

    @Test
    void getUnknownOrRestrictedDocumentIsA404WithNoDistinction() throws Exception {
        when(documents.get(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(java.util.Optional.empty());

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/documents/secret.pdf"))
                .andExpect(status().isNotFound());
    }
}
