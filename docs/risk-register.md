# Risk Register — CLOUD-158 / C2R-122

This risk register evaluates operational, architectural, and reliability risks associated with load balancer health checking and backend dependency monitoring.

---

## Risk Evaluation Matrix

| Risk ID | Risk Description | Likelihood | Impact | Severity | Mitigation Strategy | Owner / Status |
| :--- | :--- | :---: | :---: | :---: | :--- | :--- |
| **R-01** | **Cascade Failure from Deep Checks**<br>Health checks borrowing DB connections under high load exacerbate pool starvation, causing healthy nodes to fail probes and collapsing the entire cluster. | High | Critical | **High** | 1. **Non-borrowing inspection**: Deep check reads `HikariPoolMXBean` atomic state without acquiring connections.<br>2. **2-second caching**: Multiple probes within 2000ms hit memory cache.<br>3. **500ms hard timeout**: Check never blocks on database I/O. | Architecture / Mitigated & Verified (Phase 2 Test) |
| **R-02** | **Configuration Drift**<br>HAProxy deployed with shallow configuration instead of deep configuration, silently disabling capability checking. | Medium | High | **High** | 1. Automated test **NT5** verifies active HAProxy configuration matches expected config before traffic admission.<br>2. Configuration version logged in negative test evidence and telemetry dashboards. | DevOps / Active Guard (scripts/negative_tests.sh) |
| **R-03** | **Probe Amplification / Stampede**<br>Multiple monitoring agents (HAProxy, Prometheus, Kubernetes probes) querying `/health/deep` simultaneously, causing CPU/lock contention. | Medium | Medium | **Medium** | Atomic cache with TTL (2s) ensures all concurrent probes within the TTL window receive instant response with zero pool re-inspection. | Backend / Mitigated |
| **R-04** | **Transient Jitter & Server Flapping**<br>Minor transient network latency or GC pause causes backend to be prematurely pruned and re-added continuously. | Medium | Medium | **Medium** | HAProxy hysteresis configured with `inter 2s fall 2 rise 2`. Requires two consecutive failures to mark DOWN and two consecutive successes to mark UP. | LB Engineering / Implemented |
| **R-05** | **Complete Downstream Outage (MySQL Failure)**<br>Total database failure leaves zero backends capable of serving real requests. | Low | High | **High** | **Fail-Closed Strategy**: HAProxy cleanly returns 503 rather than corrupted or hung requests. Validated in **NT4** (30s MySQL outage recovery test) demonstrating zero request loss/duplication. | Resilience / Verified in NT4 |
| **R-06** | **Deadlock on Fault Injection Reset**<br>Held database connections during fault injection fail to close properly upon `/fault/reset`, permanently locking pool permits. | Low | High | **Medium** | `HikariDependencyPoolService` uses thread-safe `CopyOnWriteArrayList` and explicit connection `close()` within `try-catch` blocks with atomic permit reset. | Backend / Verified in Phase 1 & 7 Tests |
| **R-07** | **Prometheus / Alerting Latency**<br>Alerts triggering too late after service degradation, delaying operational awareness. | Low | Medium | **Low** | Configured Prometheus alert rules: `BackendDown` fires after 10s of downtime, and `HikariPendingConnections` fires after 5s of pool starvation. | SRE / Implemented in alert_rules.yml |

---

## Continuous Risk Review & Audit Cadence

1. **Pre-Deployment**: Run `scripts/negative_tests.sh` to ensure NT4 fail-closed compliance and NT5 configuration integrity.
2. **Build Stage**: Maven verify suite executes 18 unit/integration tests confirming non-blocking probe execution and cache TTL adherence.
3. **Runtime Monitoring**: Grafana dashboard alerts on `pool_waiting_threads > 0` and `haproxy_server_check_failures_total`.
