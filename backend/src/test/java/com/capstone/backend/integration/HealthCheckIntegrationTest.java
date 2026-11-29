package com.capstone.backend.integration;

import com.capstone.backend.service.DependencyPoolService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class HealthCheckIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DependencyPoolService poolService;

    @BeforeEach
    void setUp() {
        poolService.resetFault();
    }

    @AfterEach
    void tearDown() {
        poolService.resetFault();
    }

    @Test
    void testExhaustPoolAssertsShallowIs200WhileDeepIs503() throws Exception {
        // Step 1: Baseline before fault
        mockMvc.perform(get("/health/shallow"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.healthy").value(true));

        mockMvc.perform(get("/health/deep"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.healthy").value(true));

        mockMvc.perform(get("/api/work"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        // Step 2: Inject fault (exhaust connection pool)
        mockMvc.perform(post("/fault/exhaust-pool"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.faultInjected").value(true));

        // Step 3: CORE CAPSTONE ASSERTION:
        // /health/shallow MUST be 200 (naive check sees process alive)
        mockMvc.perform(get("/health/shallow"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.healthy").value(true));

        // /health/deep MUST be 503 (capability check sees pool exhausted)
        mockMvc.perform(get("/health/deep"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.healthy").value(false));

        // /api/work MUST be 503 (real requests fail without connection)
        mockMvc.perform(get("/api/work"))
                .andExpect(status().isServiceUnavailable());

        // Step 4: Reset fault
        mockMvc.perform(post("/fault/reset"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.faultInjected").value(false));

        // Step 5: Recovery assertion
        mockMvc.perform(get("/health/deep"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.healthy").value(true));

        mockMvc.perform(get("/api/work"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }
}
