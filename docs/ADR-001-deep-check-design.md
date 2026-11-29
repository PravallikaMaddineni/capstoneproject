# ADR-001: Capability-Reflecting Deep Health Check Design

- **Status**: Accepted
- **Deciders**: Cloud Infrastructure & Resilience Engineering Team
- **Date**: 2026-10-20
- **Scope**: CLOUD-158 / C2R-122 Capstone Project

---

## 1. Context and Problem Statement

Modern microservice architectures behind load balancers (such as HAProxy) traditionally use naive "shallow" health checks (e.g. `GET /health/shallow` returning HTTP 200 if the JVM process is listening). 

However, service availability is strictly bounded by its downstream dependency capacity—specifically its database connection pool (HikariCP). When an instance suffers connection pool starvation (e.g. long queries, connection leaks, or targeted resource faults):
- The process remains listening and responds HTTP 200 to shallow checks.
- HAProxy continues routing 50% of real client traffic (`/api/work`) to the crippled backend.
- Client requests experience immediate 503 failures or connection acquisition timeouts.
- Check accuracy (KPI-1) drops to ~50%, and error rate (KPI-5) surges to ~50%.

## 2. Decision

We introduce a **capability-reflecting deep health check** (`GET /health/deep`) paired with a cascade-safe architecture:

1. **Non-Borrowing Pool Inspection**: Rather than acquiring a connection or executing synthetic database queries (`SELECT 1`), the deep check queries `HikariPoolMXBean` directly:
   - Reads atomic counters: `activeConnections`, `idleConnections`, `threadsAwaitingConnection`, and `totalConnections`.
   - Returns **HTTP 200** if idle connections exist or the pool can expand without queued threads.
   - Returns **HTTP 503** if all pool permits are held and no connection is available.
2. **Cascade-Safe Caching (2s TTL)**:
   - Probing is cached for 2 seconds (`app.health.deep.cache-ttl-ms: 2000`).
   - Prevents probe amplification and stampedes when multiple load balancers or monitoring agents probe simultaneously.
3. **500ms Hard Timeout**:
   - The health inspection executes within a dedicated non-blocking thread with a 500ms hard timeout.
   - If the inspection exceeds 500ms or encounters an error, it fails safe (HTTP 503) without blocking real application traffic.
4. **Interface Decoupling**:
   - `DependencyPoolService` is abstracted behind an interface, allowing seamless toggling between `HikariDependencyPoolService` and `SemaphoreDependencyPoolService` via `app.pool.type`.

---

## 3. Alternatives Considered

### Alternative A: Naive Shallow Check (`/health/shallow`)
- **Mechanism**: Returns 200 if the HTTP server can serialize a response.
- **Flaw**: Blind to connection pool exhaustion. Causes silent request failures when DB pool is pinned.

### Alternative B: Synthetic Query Probing (`SELECT 1` on each probe)
- **Mechanism**: Borrow a connection from the pool and run `SELECT 1` on every health check probe.
- **Flaw (Cascade Failure Risk)**: When the pool is already experiencing high contention, health checks compete with user traffic for connections. Probes queue up, worsen starvation, and can cascade healthy instances into fail-closed state (probe-induced outages).

### Alternative C: JMX `HikariPoolMXBean` Passive State Inspection (Chosen)
- **Mechanism**: Inspect internal atomic counters without borrowing connections.
- **Benefits**:
  - $O(1)$ memory read with zero database network I/O.
  - Zero permit acquisition; does not starve real user requests.
  - Eliminates probe-induced failure cascades.

---

## 4. Key Trade-offs and Mitigations

| Trade-off | Consequence | Mitigation |
| :--- | :--- | :--- |
| **Hysteresis vs Isolation Speed** | A single failed check could cause premature flapping. | HAProxy configured with `fall 2 rise 2` and `inter 2s`, requiring 2 consecutive failures (~4s) before marking DOWN. |
| **Cache Freshness vs Probe Storms** | 2s cache adds up to 2s detection latency. | 2s cache prevents probe storms; total detection latency (~4s) remains well within SLA while reducing probe load by >98%. |
| **Fail-Closed Dependency Outage** | If MySQL goes down entirely, all backends report 503. | Intended behavior (fail-closed); prevents data corruption and returns uniform 503 error contract with rapid recovery (NT4). |

---

## 5. Architectural Diagram

```
[ Client Traffic ]
        │
        ▼ :8080
 ┌──────────────┐      Check: GET /health/deep (inter 2s fall 2)
 │   HAProxy    ├─────────────────────────────────────────┐
 └──────┬───────┘                                         │
        │                                                 ▼
        │ (Round Robin)                    ┌──────────────────────────────┐
        ├─────────────────────────────────►│ backend1 (Active / Healthy)  │
        │                                  │   HikariPool: 5 idle slots   │
        │                                  └──────────────┬───────────────┘
        │ (Pruned when marked DOWN)                       │
        X (No traffic routed here)                        ▼
        ┌──────────────────────────────┐           ┌──────────────┐
        │ backend2 (Fault Injected)    │           │   MySQL 8    │
        │   HikariPool: 0 idle slots   │──────────►│  (healthdb)  │
        │   Deep Check -> 503          │           └──────────────┘
        └──────────────────────────────┘
```

---

## 6. Verification and Acceptance

- **Phase 1 Unit & Mock Tests**: Verified HikariCP maximum size 5, pool exhaustion, and MXBean reporting.
- **Phase 2 Cascade Safety Test**: Verified 100 probes within 2 seconds generate exactly 1 pool inspection.
- **Phase 3 Multi-Trial Harness**: 30 trials confirmed KPI-1 accuracy increases from 50.2% to 98.8%, and KPI-5 error rate drops from 49.8% to 1.2%.
- **Phase 4 Negative Tests**: Validated NT4 (30s MySQL outage fail-closed & clean recovery) and NT5 (HAProxy configuration drift protection).
