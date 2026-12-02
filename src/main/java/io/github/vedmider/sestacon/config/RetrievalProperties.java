package io.github.vedmider.sestacon.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Retrieval ranking. {@code mode=hybrid} (default) fuses dense vectors and PostgreSQL full-text search with RRF;
 * {@code mode=vector} is the same store with the full-text arm off (S5.12).
 */
@ConfigurationProperties(prefix = "app.retrieval")
public class RetrievalProperties {

    /** vector | hybrid */
    private String mode = "hybrid";

    /** RRF rank constant (k): larger de-emphasises top ranks. */
    private int rrfK = 60;

    /** PostgreSQL text-search configuration used for tsvector/tsquery. */
    private String textSearchConfig = "english";

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public int getRrfK() {
        return rrfK;
    }

    public void setRrfK(int rrfK) {
        this.rrfK = rrfK;
    }

    public String getTextSearchConfig() {
        return textSearchConfig;
    }

    public void setTextSearchConfig(String textSearchConfig) {
        this.textSearchConfig = textSearchConfig;
    }
}
