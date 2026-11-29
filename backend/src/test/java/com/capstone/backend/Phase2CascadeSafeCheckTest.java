package com.capstone.backend;

import com.capstone.backend.controller.HealthController;
import com.capstone.backend.service.DependencyPoolService;
import com.capstone.backend.service.HikariDependencyPoolService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class Phase2CascadeSafeCheckTest {

    @Autowired
    private DependencyPoolService poolService;

    @Autowired
    private HealthController healthController;

    @BeforeEach
    void setUp() {
        poolService.resetFault();
        poolService.resetInspectionCount();
        poolService.setCacheTtlMs(2000);
    }

    @Test
    void testHundredCallsWithinTwoSecondsCauseOnlyOneRealInspection() {
        assertEquals(0, poolService.getPoolInspectionCount(), "Inspection count should start at 0");

        long startTime = System.currentTimeMillis();

        // Perform 100 calls in rapid succession (within 2 seconds)
        for (int i = 0; i < 100; i++) {
            ResponseEntity<Map<String, Object>> response = healthController.deep();
            assertEquals(200, response.getStatusCode().value());
            assertTrue((Boolean) response.getBody().get("healthy"));
        }

        long duration = System.currentTimeMillis() - startTime;
        assertTrue(duration < 2000, "100 cached calls should complete well within 2000ms");

        // Assert exactly 1 real inspection was performed
        assertEquals(1, poolService.getPoolInspectionCount(),
                "100 calls within 2 seconds must cause only one real pool inspection");
    }

    @Test
    void testCacheExpiresAfterTwoSeconds() throws InterruptedException {
        poolService.resetInspectionCount();

        // 1st call triggers 1st inspection
        assertTrue(poolService.deepHealthy());
        assertEquals(1, poolService.getPoolInspectionCount());

        // Repeated calls within 2s use cache
        for (int i = 0; i < 10; i++) {
            assertTrue(poolService.deepHealthy());
        }
        assertEquals(1, poolService.getPoolInspectionCount());

        // Wait for cache TTL (2 seconds) to expire
        Thread.sleep(2100);

        // Next call must trigger 2nd inspection
        assertTrue(poolService.deepHealthy());
        assertEquals(2, poolService.getPoolInspectionCount(),
                "A call after the 2-second cache TTL must perform a new pool inspection");
    }

    @Test
    void testHardTimeoutSafety() throws Exception {
        if (poolService instanceof HikariDependencyPoolService hikariService) {
            // Configure a very short timeout of 10ms to verify timeout safety
            hikariService.setTimeoutMs(10);
            hikariService.resetInspectionCount();

            // Calling deepHealthy under normal conditions finishes quickly or fails safely
            long start = System.currentTimeMillis();
            boolean result = hikariService.deepHealthy();
            long elapsed = System.currentTimeMillis() - start;

            // Must never hang or exceed safe threshold
            assertTrue(elapsed < 600, "Deep check must never block and must return within timeout limit");

            // Restore 500ms timeout
            hikariService.setTimeoutMs(500);
        }
    }
}
