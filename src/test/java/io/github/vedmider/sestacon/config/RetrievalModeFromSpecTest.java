package io.github.vedmider.sestacon.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Authored from dylext specs/S5.12-vector-mode-as-hybrid-setting.md (UC-G12.4). */
class RetrievalModeFromSpecTest {

    @Test
    void aMissingModeMeansHybrid() {
        assertThat(AdapterConfig.lexicalFor(null)).isTrue();
        assertThat(AdapterConfig.lexicalFor(" ")).isTrue();
        assertThat(new RetrievalProperties().getMode()).isEqualTo("hybrid");
    }

    @Test
    void vectorTurnsTheFullTextArmOffAndHybridKeepsIt() {
        assertThat(AdapterConfig.lexicalFor("vector")).isFalse();
        assertThat(AdapterConfig.lexicalFor("hybrid")).isTrue();
    }

    @Test
    void anUnknownModeIsRejected() {
        assertThatThrownBy(() -> AdapterConfig.lexicalFor("bm25")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("hybrid or vector");
    }
}
