package com.capstone.backend.controller;

import com.capstone.backend.service.DependencyPoolService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FaultControllerTest {

    private DependencyPoolService mockPool;
    private FaultController faultController;

    @BeforeEach
    void setUp() {
        mockPool = Mockito.mock(DependencyPoolService.class);
        faultController = new FaultController(mockPool);
    }

    @Test
    void testExhaustPoolTriggersFaultInjection() {
        when(mockPool.isFaultInjected()).thenReturn(true);
        when(mockPool.availablePermits()).thenReturn(0);

        ResponseEntity<Map<String, Object>> response = faultController.exhaustPool();

        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(true, response.getBody().get("faultInjected"));
        assertEquals(0, response.getBody().get("availablePermits"));
        verify(mockPool, times(1)).injectFault();
    }

    @Test
    void testResetClearsFault() {
        when(mockPool.isFaultInjected()).thenReturn(false);
        when(mockPool.availablePermits()).thenReturn(5);

        ResponseEntity<Map<String, Object>> response = faultController.reset();

        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(false, response.getBody().get("faultInjected"));
        assertEquals(5, response.getBody().get("availablePermits"));
        verify(mockPool, times(1)).resetFault();
    }
}
