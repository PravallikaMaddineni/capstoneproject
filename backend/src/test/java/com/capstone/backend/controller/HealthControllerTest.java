package com.capstone.backend.controller;

import com.capstone.backend.service.DependencyPoolService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class HealthControllerTest {

    private DependencyPoolService mockPool;
    private HealthController healthController;

    @BeforeEach
    void setUp() {
        mockPool = Mockito.mock(DependencyPoolService.class);
        healthController = new HealthController(mockPool);
    }

    @Test
    void testShallowHealthReturns200WhenProcessIsUp() {
        when(mockPool.shallowHealthy()).thenReturn(true);

        ResponseEntity<Map<String, Object>> response = healthController.shallow();

        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals("shallow", response.getBody().get("check"));
        assertEquals(true, response.getBody().get("healthy"));
    }

    @Test
    void testDeepHealthReturns200WhenPoolHasAvailableConnections() {
        when(mockPool.deepHealthy()).thenReturn(true);
        when(mockPool.availablePermits()).thenReturn(5);
        when(mockPool.poolSize()).thenReturn(5);
        when(mockPool.getActiveConnections()).thenReturn(0);
        when(mockPool.getIdleConnections()).thenReturn(5);
        when(mockPool.getThreadsAwaitingConnection()).thenReturn(0);

        ResponseEntity<Map<String, Object>> response = healthController.deep();

        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals("deep", response.getBody().get("check"));
        assertEquals(true, response.getBody().get("healthy"));
        assertEquals(5, response.getBody().get("availablePermits"));
    }

    @Test
    void testDeepHealthReturns503WhenPoolIsExhausted() {
        when(mockPool.deepHealthy()).thenReturn(false);
        when(mockPool.availablePermits()).thenReturn(0);
        when(mockPool.poolSize()).thenReturn(5);
        when(mockPool.getActiveConnections()).thenReturn(5);
        when(mockPool.getIdleConnections()).thenReturn(0);
        when(mockPool.getThreadsAwaitingConnection()).thenReturn(3);

        ResponseEntity<Map<String, Object>> response = healthController.deep();

        assertEquals(503, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals("deep", response.getBody().get("check"));
        assertEquals(false, response.getBody().get("healthy"));
        assertEquals(0, response.getBody().get("availablePermits"));
        assertEquals(5, response.getBody().get("active"));
        assertEquals(3, response.getBody().get("waiting"));
    }
}
