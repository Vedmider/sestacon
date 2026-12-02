package io.github.vedmider.sestacon;

import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Authored from dylext specs/S5.12-vector-mode-as-hybrid-setting.md: the ResolveContextE2EIT cases with mode=vector. */
@Import(ResolveContextE2EIT.TestBeans.class)
class ResolveContextVectorModeFromSpecIT extends ResolveContextE2EIT {

    @DynamicPropertySource
    static void vectorMode(DynamicPropertyRegistry registry) {
        registry.add("app.retrieval.mode", () -> "vector");
    }
}
