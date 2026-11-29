package com.capstone.backend.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class DependencyPoolServiceTest {

    @Autowired
    private DependencyPoolService poolService;

    @BeforeEach
    void setUp() {
        poolService.resetFault();
    }

    @Test
    void testHikariPoolInitialCapacity() {
        assertEquals(5, poolService.poolSize(), "Pool capacity should be 5");
        assertTrue(poolService.availablePermits() > 0, "Idle permits should be available");
        assertFalse(poolService.isFaultInjected(), "Fault should not be injected initially");
        assertTrue(poolService.shallowHealthy(), "Shallow check should be healthy");
        assertTrue(poolService.deepHealthy(), "Deep check should be healthy");
    }

    @Test
    void testRealWorkExecution() {
        boolean success = poolService.tryDoRealWork(100);
        assertTrue(success, "Real work query should succeed with available pool connection");
    }

    @Test
    void testFaultInjectionExhaustsPool() {
        poolService.injectFault();
        assertTrue(poolService.isFaultInjected(), "Fault should be marked active");
        assertTrue(poolService.shallowHealthy(), "Process is still up, so shallow check must return true");
        assertFalse(poolService.deepHealthy(), "Pool is exhausted, so deep check must return false");
        assertEquals(0, poolService.availablePermits(), "Available permits should be 0");

        // Real work must fail when pool is exhausted
        assertFalse(poolService.tryDoRealWork(50), "Real work must fail when pool is exhausted");

        // Reset
        poolService.resetFault();
        assertFalse(poolService.isFaultInjected(), "Fault should be reset");
        assertTrue(poolService.deepHealthy(), "Deep check should recover after reset");
        assertTrue(poolService.availablePermits() > 0, "Permits should be restored");
    }

    @Test
    void testSemaphoreImplementationUnitBehavior() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SemaphoreDependencyPoolService semService = new SemaphoreDependencyPoolService(registry);

        assertEquals(5, semService.poolSize());
        assertEquals(5, semService.availablePermits());
        assertTrue(semService.shallowHealthy());
        assertTrue(semService.deepHealthy());
        assertTrue(semService.tryDoRealWork(50));

        semService.injectFault();
        assertTrue(semService.isFaultInjected());
        assertTrue(semService.shallowHealthy());
        assertFalse(semService.deepHealthy());
        assertEquals(0, semService.availablePermits());
        assertFalse(semService.tryDoRealWork(10));

        semService.resetFault();
        assertFalse(semService.isFaultInjected());
        assertTrue(semService.deepHealthy());
        assertEquals(5, semService.availablePermits());
    }
}
