package com.capstone.backend;

import com.capstone.backend.controller.FaultController;
import com.capstone.backend.controller.HealthController;
import com.capstone.backend.controller.WorkController;
import com.capstone.backend.service.DependencyPoolService;
import com.capstone.backend.service.HikariDependencyPoolService;
import com.capstone.backend.service.SemaphoreDependencyPoolService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;

import javax.sql.DataSource;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class Phase1DependencyPoolTest {

    @Autowired
    private DependencyPoolService poolService;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private HealthController healthController;

    @Autowired
    private FaultController faultController;

    @Autowired
    private WorkController workController;

    @AfterEach
    void tearDown() {
        poolService.resetFault();
    }

    @Test
    void testHikariPoolIsActiveAndMaximumSizeIs5() {
        assertTrue(poolService instanceof HikariDependencyPoolService, "Default pool service should be Hikari");
        assertEquals(5, poolService.poolSize());
        assertTrue(poolService.availablePermits() > 0);
    }

    @Test
    void testRealWorkExecution() {
        ResponseEntity<Map<String, Object>> response = workController.doWork();
        assertEquals(200, response.getStatusCode().value());
        assertTrue((Boolean) response.getBody().get("success"));
    }

    @Test
    void testHealthShallowReturns200AlwaysWhenProcessIsUp() {
        ResponseEntity<Map<String, Object>> response = healthController.shallow();
        assertEquals(200, response.getStatusCode().value());
        assertTrue((Boolean) response.getBody().get("healthy"));
    }

    @Test
    void testExhaustPoolCausesDeepHealth503AndShallowHealth200() {
        // Before fault: shallow=200, deep=200, work=200
        assertEquals(200, healthController.shallow().getStatusCode().value());
        assertEquals(200, healthController.deep().getStatusCode().value());
        assertEquals(200, workController.doWork().getStatusCode().value());

        // Inject fault (exhaust pool)
        ResponseEntity<Map<String, Object>> exhaustResp = faultController.exhaustPool();
        assertEquals(200, exhaustResp.getStatusCode().value());
        assertTrue(poolService.isFaultInjected());

        // Shallow check must still return 200 (process is alive)
        ResponseEntity<Map<String, Object>> shallowResp = healthController.shallow();
        assertEquals(200, shallowResp.getStatusCode().value());
        assertTrue((Boolean) shallowResp.getBody().get("healthy"));

        // Deep check must return 503 (no connection available in pool)
        ResponseEntity<Map<String, Object>> deepResp = healthController.deep();
        assertEquals(503, deepResp.getStatusCode().value());
        assertFalse((Boolean) deepResp.getBody().get("healthy"));

        // Work must also fail with 503
        ResponseEntity<Map<String, Object>> workResp = workController.doWork();
        assertEquals(503, workResp.getStatusCode().value());

        // Reset fault
        ResponseEntity<Map<String, Object>> resetResp = faultController.reset();
        assertEquals(200, resetResp.getStatusCode().value());
        assertFalse(poolService.isFaultInjected());

        // Deep check and work recover to 200
        assertEquals(200, healthController.deep().getStatusCode().value());
        assertEquals(200, workController.doWork().getStatusCode().value());
    }

    @Test
    void testSemaphoreImplementationRemainsAvailable() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SemaphoreDependencyPoolService semaphorePool = new SemaphoreDependencyPoolService(registry);
        assertEquals(5, semaphorePool.poolSize());
        assertTrue(semaphorePool.shallowHealthy());
        assertTrue(semaphorePool.deepHealthy());

        semaphorePool.injectFault();
        assertTrue(semaphorePool.isFaultInjected());
        assertTrue(semaphorePool.shallowHealthy());
        assertFalse(semaphorePool.deepHealthy());

        semaphorePool.resetFault();
        assertFalse(semaphorePool.isFaultInjected());
        assertTrue(semaphorePool.deepHealthy());
    }
}
