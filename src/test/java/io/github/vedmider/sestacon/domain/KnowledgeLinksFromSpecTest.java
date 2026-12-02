package io.github.vedmider.sestacon.domain;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.sestacon.domain.model.KnowledgeLinks;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

/** Authored from dylext specs/S5.2-knowledge-link-matching.md. */
class KnowledgeLinksFromSpecTest {

    private static final String FX = "fx:src/fx/PgStore.java:fx.PgStore";
    private static final String BILLING = "billing:src/com/billing/PgStore.java:com.billing.PgStore";

    @Test
    void aLinkToAnotherReposSameNamedTypeDoesNotMatch() {
        assertThat(KnowledgeLinks.symbolMatches(BILLING, FX, "fx")).isFalse();
        assertThat(KnowledgeLinks.symbolMatches("repo://billing/src/com/billing/PgStore.java#com.billing.PgStore", FX,
                "fx")).isFalse();
    }

    @Test
    void aQualifiedLinkToTheSameTypeMatches() {
        assertThat(KnowledgeLinks.symbolMatches(FX, FX, "fx")).isTrue();
        assertThat(KnowledgeLinks.symbolMatches("repo://fx/src/fx/PgStore.java#fx.PgStore", FX, null)).isTrue();
        assertThat(KnowledgeLinks.symbolMatches("fx.PgStore", FX, null)).isTrue();
    }

    @Test
    void aLinkToAnotherPackagesSameNamedTypeDoesNotMatch() {
        assertThat(KnowledgeLinks.symbolMatches("com.billing.PgStore", FX, null)).isFalse();
    }

    @Test
    void aMemberLinkWithoutParametersMatchesEveryOverload() {
        assertThat(KnowledgeLinks.symbolMatches("fx.PgStore#put", "fx:a/PgStore.java:fx.PgStore#put(String)", null))
                .isTrue();
        assertThat(KnowledgeLinks.symbolMatches("PgStore#put", "fx:a/PgStore.java:fx.PgStore#put(String,int)", null))
                .isTrue();
        assertThat(KnowledgeLinks.symbolMatches("fx.PgStore#put", "fx:a/PgStore.java:fx.PgStore#get(String)", null))
                .isFalse();
    }

    @Test
    void aBareTargetUsesTheRequestRepo() {
        assertThat(KnowledgeLinks.symbolMatches(BILLING, "PgStore", "fx")).isFalse();
        assertThat(KnowledgeLinks.symbolMatches(FX, "PgStore", "fx")).isTrue();
    }

    @Test
    void aBareTargetWithoutRequestRepoMatchesBySimpleName() {
        assertThat(KnowledgeLinks.symbolMatches(BILLING, "PgStore", null)).isTrue();
        assertThat(KnowledgeLinks.symbolMatches("PgStore", FX, "fx")).as("bare link: documented heuristic").isTrue();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "fx:src/fx/PgStore.java:fx.PgStore#put(String) | fx | fx.PgStore#put | put",
            "repo://fx/src/fx/PgStore.java#fx.PgStore      | fx | fx.PgStore     | PgStore",
            "fx.PgStore#put                                |    | fx.PgStore#put | put",
            "PgStore#put(String,int)                       |    | PgStore#put    | put",
            "PgStore                                       |    |                | PgStore"})
    void everyLinkFormIsParsed(String link, String repo, String qualified, String simple) {
        KnowledgeLinks.Ref ref = KnowledgeLinks.parse(link);
        assertThat(ref.repo()).isEqualTo(repo);
        assertThat(ref.qualified()).isEqualTo(qualified);
        assertThat(ref.simple()).isEqualTo(simple);
    }
}
