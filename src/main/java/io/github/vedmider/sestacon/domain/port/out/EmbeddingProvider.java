package io.github.vedmider.sestacon.domain.port.out;

/** Outbound port for turning text into an embedding vector. */
public interface EmbeddingProvider {

    float[] embed(String text);

    int dimensions();

    /** One vector per text, same order (S5.11a); providers with a batch API override this. */
    default java.util.List<float[]> embedAll(java.util.List<String> texts) {
        return texts.stream().map(this::embed).toList();
    }
}
