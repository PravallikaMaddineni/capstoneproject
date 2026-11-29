package com.capstone.backend.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Semaphore-backed dependency pool simulation (original implementation).
 * Active when app.pool.type=semaphore.
 */
@Service
@ConditionalOnProperty(name = "app.pool.type", havingValue = "semaphore")
public class SemaphoreDependencyPoolService implements DependencyPoolService {

    private static final int POOL_SIZE = 5;
    private static final int FAULT_PERMITS_HELD = POOL_SIZE;

    private final Semaphore pool = new Semaphore(POOL_SIZE, true);
    private final AtomicBoolean faultInjected = new AtomicBoolean(false);
    private final AtomicInteger faultPermitsAcquired = new AtomicInteger(0);

    private final Counter workTotal;
    private final Counter workSuccess;
    private final Counter workFailure;

    public SemaphoreDependencyPoolService(MeterRegistry registry) {
        Gauge.builder("pool_available_permits", pool, Semaphore::availablePermits)
                .description("Free permits in the dependency pool (0 = pool exhausted)")
                .register(registry);

        Gauge.builder("pool_size", this, s -> (double) POOL_SIZE)
                .description("Total capacity of the dependency pool")
                .register(registry);

        Gauge.builder("pool_fault_injected", faultInjected, fi -> fi.get() ? 1.0 : 0.0)
                .description("1 when fault is active (pool exhausted by injection), 0 otherwise")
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

    @Override
    public boolean tryDoRealWork(long acquireTimeoutMillis) {
        boolean acquired = false;
        try {
            acquired = pool.tryAcquire(acquireTimeoutMillis, TimeUnit.MILLISECONDS);
            if (!acquired) {
                workTotal.increment();
                workFailure.increment();
                return false;
            }
            Thread.sleep(15);
            workTotal.increment();
            workSuccess.increment();
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            workTotal.increment();
            workFailure.increment();
            return false;
        } finally {
            if (acquired) {
                pool.release();
            }
        }
    }

    @Override
    public boolean shallowHealthy() {
        return true;
    }

    @Override
    public boolean deepHealthy() {
        boolean gotOne = pool.tryAcquire();
        if (gotOne) {
            pool.release();
        }
        return gotOne;
    }

    @Override
    public int availablePermits() {
        return pool.availablePermits();
    }

    @Override
    public int poolSize() {
        return POOL_SIZE;
    }

    @Override
    public boolean isFaultInjected() {
        return faultInjected.get();
    }

    @Override
    public synchronized void injectFault() {
        if (faultInjected.compareAndSet(false, true)) {
            int acquired = 0;
            for (int i = 0; i < FAULT_PERMITS_HELD; i++) {
                if (pool.tryAcquire()) {
                    acquired++;
                }
            }
            faultPermitsAcquired.set(acquired);
        }
    }

    @Override
    public synchronized void resetFault() {
        if (faultInjected.compareAndSet(true, false)) {
            int held = faultPermitsAcquired.getAndSet(0);
            pool.release(held);
        }
    }

    @Override
    public int getActiveConnections() {
        return POOL_SIZE - pool.availablePermits();
    }

    @Override
    public int getIdleConnections() {
        return pool.availablePermits();
    }

    @Override
    public int getThreadsAwaitingConnection() {
        return pool.getQueueLength();
    }
}
