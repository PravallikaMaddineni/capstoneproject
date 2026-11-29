package com.capstone.backend.service;

import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Production-grade HikariCP dependency pool implementation against MySQL.
 * Active by default (matchIfMissing = true) or when app.pool.type=hikari.
 * 
 * Deep check reads HikariPoolMXBean (active, idle, waiting) without borrowing
 * any connection or blocking on the database.
 * 
 * Phase 2 cascade safety:
 * - 2-second cache prevents probe storms and repeated load
 * - 500ms hard timeout prevents blocking on stalled dependencies
 */
@Service
@Primary
@ConditionalOnProperty(name = "app.pool.type", havingValue = "hikari", matchIfMissing = true)
public class HikariDependencyPoolService implements DependencyPoolService {

    private static final int DEFAULT_POOL_SIZE = 5;

    private final DataSource dataSource;
    private final AtomicBoolean faultInjected = new AtomicBoolean(false);
    private final AtomicInteger faultPermitsAcquired = new AtomicInteger(0);
    private final List<Connection> heldConnections = new CopyOnWriteArrayList<>();

    // Metrics counters
    private final Counter workTotal;
    private final Counter workSuccess;
    private final Counter workFailure;

    // Phase 2: Cascade safety (2s cache, 500ms hard timeout)
    @Value("${app.health.deep.cache-ttl-ms:2000}")
    private long cacheTtlMs = 2000;

    @Value("${app.health.deep.timeout-ms:500}")
    private long timeoutMs = 500;

    private volatile boolean cachedDeepHealthResult = true;
    private volatile long lastInspectionTimestamp = 0;
    private final AtomicLong poolInspectionCount = new AtomicLong(0);

    private final ExecutorService healthCheckExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "health-check-pool-inspector");
        t.setDaemon(true);
        return t;
    });

    public HikariDependencyPoolService(DataSource dataSource, MeterRegistry registry) {
        this.dataSource = dataSource;

        Gauge.builder("pool_available_permits", this, HikariDependencyPoolService::availablePermits)
                .description("Free permits / idle connections in the dependency pool")
                .register(registry);

        Gauge.builder("pool_size", this, s -> (double) s.poolSize())
                .description("Total capacity of the dependency pool")
                .register(registry);

        Gauge.builder("pool_fault_injected", faultInjected, fi -> fi.get() ? 1.0 : 0.0)
                .description("1 when fault is active (pool exhausted by injection), 0 otherwise")
                .register(registry);

        Gauge.builder("pool_active_connections", this, HikariDependencyPoolService::getActiveConnections)
                .description("Active connections in the Hikari pool")
                .register(registry);

        Gauge.builder("pool_idle_connections", this, HikariDependencyPoolService::getIdleConnections)
                .description("Idle connections in the Hikari pool")
                .register(registry);

        Gauge.builder("pool_waiting_threads", this, HikariDependencyPoolService::getThreadsAwaitingConnection)
                .description("Threads waiting for a connection in the Hikari pool")
                .register(registry);

        workTotal = Counter.builder("work_requests_total")
                .description("Total /api/work requests handled by this instance")
                .register(registry);
        workSuccess = Counter.builder("work_requests_success")
                .description("Successful /api/work requests (HTTP 200)")
                .register(registry);
        workFailure = Counter.builder("work_requests_failure")
                .description("Failed /api/work requests (HTTP 503 — pool exhausted)")
                .register(registry);
    }

    public HikariDataSource getHikariDataSource() {
        if (dataSource instanceof HikariDataSource) {
            return (HikariDataSource) dataSource;
        }
        try {
            if (dataSource.isWrapperFor(HikariDataSource.class)) {
                return dataSource.unwrap(HikariDataSource.class);
            }
        } catch (SQLException ignored) {}
        return null;
    }

    public HikariPoolMXBean getHikariPoolMXBean() {
        HikariDataSource ds = getHikariDataSource();
        if (ds != null) {
            return ds.getHikariPoolMXBean();
        }
        return null;
    }

    @Override
    public boolean tryDoRealWork(long acquireTimeoutMillis) {
        try (Connection conn = dataSource.getConnection()) {
            try (Statement stmt = conn.createStatement()) {
                DatabaseMetaData meta = conn.getMetaData();
                String dbName = (meta != null && meta.getDatabaseProductName() != null)
                        ? meta.getDatabaseProductName().toLowerCase() : "";
                if (dbName.contains("mysql")) {
                    stmt.execute("SELECT SLEEP(0.05)");
                } else {
                    stmt.execute("SELECT 1");
                    Thread.sleep(50);
                }
                workTotal.increment();
                workSuccess.increment();
                return true;
            }
        } catch (Exception e) {
            workTotal.increment();
            workFailure.increment();
            return false;
        }
    }

    @Override
    public boolean shallowHealthy() {
        return true;
    }

    /**
     * Cascade-safe deep check:
     * - Returns cached result if called within cacheTtlMs (default 2s)
     * - Enforces hard timeout (default 500ms) on real inspection
     * - Inspects HikariPoolMXBean counters without borrowing a connection
     */
    @Override
    public boolean deepHealthy() {
        long now = System.currentTimeMillis();
        if (cacheTtlMs > 0 && (now - lastInspectionTimestamp < cacheTtlMs)) {
            return cachedDeepHealthResult;
        }

        CompletableFuture<Boolean> future = CompletableFuture.supplyAsync(this::inspectPoolInternal, healthCheckExecutor);
        try {
            boolean result = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            cachedDeepHealthResult = result;
            lastInspectionTimestamp = now;
            return result;
        } catch (TimeoutException te) {
            future.cancel(true);
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Inspects pool capacity via MXBean without borrowing a connection.
     * Increments inspection counter for unit test verification.
     */
    public boolean inspectPoolInternal() {
        poolInspectionCount.incrementAndGet();
        HikariPoolMXBean mxBean = getHikariPoolMXBean();
        if (mxBean != null) {
            int idle = mxBean.getIdleConnections();
            int waiting = mxBean.getThreadsAwaitingConnection();
            int total = mxBean.getTotalConnections();
            int max = poolSize();
            return (idle > 0) || (total < max && waiting == 0);
        }
        return !faultInjected.get();
    }

    @Override
    public long getPoolInspectionCount() {
        return poolInspectionCount.get();
    }

    @Override
    public void resetInspectionCount() {
        poolInspectionCount.set(0);
        lastInspectionTimestamp = 0;
    }

    @Override
    public void setCacheTtlMs(long ms) {
        this.cacheTtlMs = ms;
    }

    public void setTimeoutMs(long ms) {
        this.timeoutMs = ms;
    }

    @Override
    public int availablePermits() {
        HikariPoolMXBean mxBean = getHikariPoolMXBean();
        if (mxBean != null) {
            return mxBean.getIdleConnections();
        }
        return Math.max(0, poolSize() - faultPermitsAcquired.get());
    }

    @Override
    public int poolSize() {
        HikariDataSource ds = getHikariDataSource();
        if (ds != null) {
            return ds.getMaximumPoolSize();
        }
        return DEFAULT_POOL_SIZE;
    }

    @Override
    public boolean isFaultInjected() {
        return faultInjected.get();
    }

    @Override
    public synchronized void injectFault() {
        if (faultInjected.compareAndSet(false, true)) {
            int max = poolSize();
            for (int i = 0; i < max; i++) {
                try {
                    Connection conn = dataSource.getConnection();
                    heldConnections.add(conn);
                } catch (SQLException e) {
                    break;
                }
            }
            faultPermitsAcquired.set(heldConnections.size());
            // Immediately invalidate cached health check so probes reflect exhaustion
            lastInspectionTimestamp = 0;
        }
    }

    @Override
    public synchronized void resetFault() {
        if (faultInjected.compareAndSet(true, false)) {
            for (Connection conn : heldConnections) {
                try {
                    if (conn != null && !conn.isClosed()) {
                        conn.close();
                    }
                } catch (SQLException ignored) {}
            }
            heldConnections.clear();
            faultPermitsAcquired.set(0);
            // Invalidate cached health check so probes reflect recovery
            lastInspectionTimestamp = 0;
        }
    }

    @Override
    public int getActiveConnections() {
        HikariPoolMXBean mxBean = getHikariPoolMXBean();
        if (mxBean != null) {
            return mxBean.getActiveConnections();
        }
        return faultPermitsAcquired.get();
    }

    @Override
    public int getIdleConnections() {
        HikariPoolMXBean mxBean = getHikariPoolMXBean();
        if (mxBean != null) {
            return mxBean.getIdleConnections();
        }
        return availablePermits();
    }

    @Override
    public int getThreadsAwaitingConnection() {
        HikariPoolMXBean mxBean = getHikariPoolMXBean();
        if (mxBean != null) {
            return mxBean.getThreadsAwaitingConnection();
        }
        return 0;
    }
}
