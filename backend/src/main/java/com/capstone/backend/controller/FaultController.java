package com.capstone.backend.controller;

import com.capstone.backend.service.DependencyPoolService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Fault-injection surface used for CP1's O2 reproduction and CP2's NT1-NT4
 * negative-test / recovery campaign.
 */
@RestController
public class FaultController {

    private static final Logger logger = LoggerFactory.getLogger(FaultController.class);

    private final DependencyPoolService pool;

    @Value("${server.port:8080}")
    private String port = "8080";

    public FaultController(DependencyPoolService pool) {
        this.pool = pool;
    }

    @PostMapping("/fault/exhaust-pool")
    public ResponseEntity<Map<String, Object>> exhaustPool() {
        pool.injectFault();

        int active = pool.getActiveConnections();
        int idle = pool.getIdleConnections();
        int waiting = pool.getThreadsAwaitingConnection();

        // Structured JSON log for fault start
        logger.info("{\"event\":\"fault_injection\",\"action\":\"exhaust-pool\",\"status\":\"active\",\"poolState\":{\"active\":{},\"idle\":{},\"waiting\":{}},\"port\":\"{}\"}",
                active, idle, waiting, port);

        // Async Grafana annotation for fault start
        postGrafanaAnnotation("Fault Injected: Connection Pool Exhausted on instance port " + port,
                new String[]{"fault", "exhaust-pool", "start", "instance-" + port});

        return ResponseEntity.ok(Map.of(
                "faultInjected", pool.isFaultInjected(),
                "availablePermits", pool.availablePermits()
        ));
    }

    @PostMapping("/fault/reset")
    public ResponseEntity<Map<String, Object>> reset() {
        pool.resetFault();

        int active = pool.getActiveConnections();
        int idle = pool.getIdleConnections();
        int waiting = pool.getThreadsAwaitingConnection();

        // Structured JSON log for fault reset
        logger.info("{\"event\":\"fault_injection\",\"action\":\"reset\",\"status\":\"cleared\",\"poolState\":{\"active\":{},\"idle\":{},\"waiting\":{}},\"port\":\"{}\"}",
                active, idle, waiting, port);

        // Async Grafana annotation for fault end
        postGrafanaAnnotation("Fault Cleared: Connection Pool Reset on instance port " + port,
                new String[]{"fault", "reset", "end", "instance-" + port});

        return ResponseEntity.ok(Map.of(
                "faultInjected", pool.isFaultInjected(),
                "availablePermits", pool.availablePermits()
        ));
    }

    private void postGrafanaAnnotation(String text, String[] tags) {
        CompletableFuture.runAsync(() -> {
            String[] targetUrls = new String[]{
                    "http://grafana:3000/api/annotations",
                    "http://localhost:3000/api/annotations"
            };
            for (String endpoint : targetUrls) {
                try {
                    URL url = new URL(endpoint);
                    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setRequestProperty("Content-Type", "application/json");
                    conn.setRequestProperty("Authorization", "Basic " + java.util.Base64.getEncoder().encodeToString("admin:admin".getBytes(StandardCharsets.UTF_8)));
                    conn.setConnectTimeout(500);
                    conn.setReadTimeout(500);
                    conn.setDoOutput(true);

                    StringBuilder tagsJson = new StringBuilder("[");
                    for (int i = 0; i < tags.length; i++) {
                        tagsJson.append("\"").append(tags[i]).append("\"");
                        if (i < tags.length - 1) tagsJson.append(",");
                    }
                    tagsJson.append("]");

                    String payload = String.format("{\"text\":\"%s\",\"tags\":%s,\"time\":%d}",
                            text, tagsJson.toString(), System.currentTimeMillis());

                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(payload.getBytes(StandardCharsets.UTF_8));
                    }
                    int responseCode = conn.getResponseCode();
                    if (responseCode >= 200 && responseCode < 300) {
                        break;
                    }
                } catch (Exception ignored) {
                    // Non-blocking; Grafana may not be running in test or local context
                }
            }
        });
    }
}
