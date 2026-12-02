package io.github.vedmider.sestacon;

import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Authored from dylext specs/S5.12-vector-mode-as-hybrid-setting.md: the LifecycleE2EIT cases with mode=vector. */
@Import(LifecycleE2EIT.TestBeans.class)
class LifecycleVectorModeFromSpecIT extends LifecycleE2EIT {

    @DynamicPropertySource
    static void vectorMode(DynamicPropertyRegistry registry) {
        registry.add("app.retrieval.mode", () -> "vector");
    }
}
