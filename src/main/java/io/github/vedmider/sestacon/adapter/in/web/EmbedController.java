package io.github.vedmider.sestacon.adapter.in.web;

import io.github.vedmider.sestacon.domain.port.out.EmbeddingProvider;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Stateless text embedding for Dylext's semantic code index (S5.11a); stores nothing. */
@RestController
@RequestMapping("/api/embed")
@Tag(name = "Embed", description = "Turn texts into vectors with the configured embedding model")
public class EmbedController {

    public record EmbedRequest(List<String> texts, String model) {
    }

    private final EmbeddingProvider embeddings;
    private final String role;
    private final String modelId;
    private final int maxTexts;
    private final int maxChars;

    public EmbedController(EmbeddingProvider embeddings, @Value("${app.embed.role:indexer}") String role,
                           @Value("${app.embed.model-id:}") String modelId,
                           @Value("${app.embed.max-texts:256}") int maxTexts,
                           @Value("${app.embed.max-chars:8000}") int maxChars,
                           @Value("${app.embedding.provider:local}") String provider,
                           @Value("${app.embedding.openai.model:text-embedding-3-small}") String openAiModel,
                           @Value("${spring.ai.embedding.transformer.onnx.model-uri:all-MiniLM-L6-v2/model.onnx}")
                           String localModelUri) {
        this.embeddings = embeddings;
        this.role = role;
        this.modelId = modelId != null && !modelId.isBlank() ? modelId
                : "openai".equalsIgnoreCase(provider) ? "openai:" + openAiModel : "local:" + modelName(localModelUri);
        this.maxTexts = maxTexts;
        this.maxChars = maxChars;
    }

    @PostMapping
    @Operation(summary = "Embed texts", description = "One vector per text, same order. Requires the indexer role.")
    public Map<String, Object> embed(@RequestBody EmbedRequest request,
                                     @RequestHeader(value = "X-Roles", required = false) String roles) {
        if (!RoleHeader.parse(roles).contains(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "the " + role + " role is required");
        }
        List<String> texts = request == null || request.texts() == null ? List.of() : request.texts();
        if (texts.isEmpty() || texts.size() > maxTexts) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "texts must hold 1.." + maxTexts + " entries");
        }
        for (String t : texts) {
            if (t == null || t.isBlank() || t.length() > maxChars) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "each text must be 1.." + maxChars + " non-blank characters");
            }
        }
        String model = request.model();
        if (model != null && !model.equals("default") && !model.equals(modelId) && !model.equals(reported())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown model: " + model);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("model", reported());
        out.put("dimensions", embeddings.dimensions());
        out.put("vectors", embeddings.embedAll(texts));
        return out;
    }

    /** Model id plus dimensions: a client keys vectors by it and re-embeds when it changes (dylext S5.11b). */
    private String reported() {
        return modelId + "/" + embeddings.dimensions();
    }

    // ".../all-MiniLM-L6-v2/model.onnx" -> "all-MiniLM-L6-v2"
    static String modelName(String uri) {
        String u = uri == null ? "" : uri.replace('\\', '/');
        String[] parts = u.split("/");
        int n = parts.length;
        return n >= 2 && parts[n - 1].contains(".") ? parts[n - 2] : n >= 1 ? parts[n - 1] : "unknown";
    }
}
