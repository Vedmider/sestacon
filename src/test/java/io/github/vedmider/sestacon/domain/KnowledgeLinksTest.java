package io.github.vedmider.sestacon.domain;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.sestacon.domain.model.ContentHash;
import io.github.vedmider.sestacon.domain.model.KnowledgeLinks;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KnowledgeLinksTest {

    @Test
    void sectionHashesOfDocumentsWithoutLinksAreUnchangedAndLinksChangeThem() {
        String plain = ContentHash.ofSection("text", List.of("public"));
        assertThat(ContentHash.ofSection("text", List.of("public"), Map.of("docType", "md", "sourceSystem", "x")))
                .isEqualTo(plain);
        assertThat(ContentHash.ofSection("text", List.of("public"), Map.of("symbols", List.of("A"))))
                .isNotEqualTo(plain)
                .isNotEqualTo(ContentHash.ofSection("text", List.of("public"), Map.of("symbols", List.of("B"))));
        assertThat(ContentHash.ofSection("t", List.of("public"), Map.of("symbols", List.of("A", "B"))))
                .isEqualTo(ContentHash.ofSection("t", List.of("public"), Map.of("symbols", List.of("B", "A"))));
    }

    @Test
    void symbolsMatchByIdOrSimpleNameAndPathsByGlob() {
        assertThat(KnowledgeLinks.simpleName("dylext:src/a/B.java:a.B#run(String)")).isEqualTo("run");
        assertThat(KnowledgeLinks.symbolMatches("dylext:src/a/B.java:a.B", "B", null)).isTrue();
        assertThat(KnowledgeLinks.symbolMatches("repo://dylext/src/a/B.java#a.B", "a.B", null)).isTrue();
        assertThat(KnowledgeLinks.symbolMatches("a.B", "a.C", null)).isFalse();
        assertThat(KnowledgeLinks.pathMatches("**/*.sql", "q.sql")).isTrue();
        assertThat(KnowledgeLinks.pathMatches("src/**/web/**", "src/x/web/C.java")).isTrue();
        assertThat(KnowledgeLinks.pathMatches("src/**/web/**", "src/x/api/C.java")).isFalse();
        assertThat(KnowledgeLinks.split(List.of("a, b", "c"))).containsExactly("a", "b", "c");
    }
}
