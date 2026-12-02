package io.github.vedmider.sestacon;

import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Authored from dylext specs/S5.12-vector-mode-as-hybrid-setting.md: the ConcurrentReingestIT cases with mode=vector. */
@Import(ConcurrentReingestIT.TestBeans.class)
class ConcurrentReingestVectorModeFromSpecIT extends ConcurrentReingestIT {

    @DynamicPropertySource
    static void vectorMode(DynamicPropertyRegistry registry) {
        registry.add("app.retrieval.mode", () -> "vector");
    }
}
