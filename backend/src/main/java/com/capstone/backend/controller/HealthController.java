package com.capstone.backend.controller;

import com.capstone.backend.service.DependencyPoolService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

@RestController
public class HealthController {

    private static final Logger logger = LoggerFactory.getLogger(HealthController.class);

    private final DependencyPoolService pool;

    @Value("${server.port:8080}")
    private String port = "8080";

    public HealthController(DependencyPoolService pool) {
        this.pool = pool;
    }

    /**
     * O2 reference check — naive check proving process is up and listening.
     * HAProxy's "shallow" config points here.
     */
    @GetMapping("/health/shallow")
    public ResponseEntity<Map<String, Object>> shallow() {
        boolean healthy = pool.shallowHealthy();
        int statusCode = healthy ? 200 : 503;

        // Structured JSON log for every health check result
        logger.info("{\"event\":\"health_check\",\"type\":\"shallow\",\"outcome\":{},\"healthy\":{},\"port\":\"{}\"}",
                statusCode, healthy, port);

        return ResponseEntity.status(statusCode).body(Map.of(
                "check", "shallow",
                "healthy", healthy,
                "port", port
        ));
    }

    /**
     * O3 contribution — reflects actual capability by inspecting spare pool capacity
     * via HikariPoolMXBean without borrowing a connection or blocking.
     * HAProxy's "deep" config points here.
     */
    @GetMapping("/health/deep")
    public ResponseEntity<Map<String, Object>> deep() {
        boolean healthy = pool.deepHealthy();
        int statusCode = healthy ? 200 : 503;

        int active = pool.getActiveConnections();
        int idle = pool.getIdleConnections();
        int waiting = pool.getThreadsAwaitingConnection();
        int total = pool.poolSize();

        // Structured JSON log with pool state
        logger.info("{\"event\":\"health_check\",\"type\":\"deep\",\"outcome\":{},\"healthy\":{},\"poolState\":{\"active\":{},\"idle\":{},\"waiting\":{},\"total\":{}},\"port\":\"{}\"}",
                statusCode, healthy, active, idle, waiting, total, port);

        Map<String, Object> body = new HashMap<>();
        body.put("check", "deep");
        body.put("healthy", healthy);
        body.put("availablePermits", pool.availablePermits());
        body.put("poolSize", pool.poolSize());
        body.put("port", port);
        body.put("active", active);
        body.put("idle", idle);
        body.put("waiting", waiting);
        return ResponseEntity.status(statusCode).body(body);
    }
}
