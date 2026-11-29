package com.capstone.backend.service;

/**
 * Common interface for dependency pool services.
 * Allows switching between the original in-memory Semaphore implementation
 * and the production-grade HikariCP / MySQL implementation via configuration.
 */
public interface DependencyPoolService {

    /**
     * Executes real work against the dependency pool.
     * For Semaphore: acquires a permit and simulates work.
     * For Hikari: borrows a connection and executes a query (e.g. SELECT SLEEP(0.05)).
     */
    boolean tryDoRealWork(long acquireTimeoutMillis);

    /**
     * Shallow check: verifies the process is up and running.
     * Always returns true if HTTP can be served.
     */
    boolean shallowHealthy();

    /**
     * Deep check: checks whether connections/permits are available
     * without borrowing a connection or blocking on real work.
     * Uses a 2s cache and 500ms timeout for cascade-safety.
     */
    boolean deepHealthy();

    /** Number of available permits or idle connections. */
    int availablePermits();

    /** Total pool capacity. */
    int poolSize();

    /** Whether fault injection (pool exhaustion) is currently active. */
    boolean isFaultInjected();

    /** Injects fault by exhausting all connections/permits in the pool. */
    void injectFault();

    /** Resets fault injection, releasing all held connections/permits. */
    void resetFault();

    /** Active/in-use connections. */
    default int getActiveConnections() {
        return poolSize() - availablePermits();
    }

    /** Idle/free connections in the pool. */
    default int getIdleConnections() {
        return availablePermits();
    }

    /** Threads currently waiting for a connection. */
    default int getThreadsAwaitingConnection() {
        return 0;
    }

    /** Returns count of real pool capacity inspections performed (excluding cache hits). */
    default long getPoolInspectionCount() {
        return 0;
    }

    /** Resets inspection count and invalidates cache. */
    default void resetInspectionCount() {}

    /** Sets the cache TTL in milliseconds for the deep check. */
    default void setCacheTtlMs(long ms) {}
}
