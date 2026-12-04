package io.github.vedmider.sestacon.adapter.in.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** dylext S5.32 UC-G32.1: behind an authenticating gateway, a direct /api call without the internal token gets 401. */
class InternalTokenFilterTest {

    @RestController
    static class Dummy {
        @GetMapping("/api/ping")
        String ping() {
            return "pong";
        }

        @GetMapping("/actuator/health")
        String health() {
            return "up";
        }
    }

    private MockMvc mvc(String token, boolean loopbackBypass) {
        return MockMvcBuilders.standaloneSetup(new Dummy())
                .addFilter(new InternalTokenFilter(token, loopbackBypass)).build();
    }

    @Test
    void withoutAConfiguredTokenEveryCallerPasses() throws Exception {
        mvc("", true).perform(get("/api/ping").with(r -> { r.setRemoteAddr("10.0.0.9"); return r; }))
                .andExpect(status().isOk());
    }

    @Test
    void aDirectCallWithoutTheTokenIsUnauthorizedWithAProblemBody() throws Exception {
        mvc("s3cret", false).perform(get("/api/ping"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.title").value("Unauthorized"));
    }

    @Test
    void aWrongTokenIsUnauthorized() throws Exception {
        mvc("s3cret", false).perform(get("/api/ping").header("X-Sestacon-Token", "nope"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void theGatewaysTokenPasses() throws Exception {
        mvc("s3cret", false).perform(get("/api/ping").header("X-Sestacon-Token", "s3cret"))
                .andExpect(status().isOk());
    }

    @Test
    void withLoopbackBypassALoopbackCallerPassesButARemoteOneNeedsTheToken() throws Exception {
        mvc("s3cret", true).perform(get("/api/ping")).andExpect(status().isOk());
        mvc("s3cret", true).perform(get("/api/ping").with(r -> { r.setRemoteAddr("10.0.0.9"); return r; }))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void healthStaysOpen() throws Exception {
        mvc("s3cret", false).perform(get("/actuator/health")).andExpect(status().isOk());
    }
}
