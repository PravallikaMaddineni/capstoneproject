# CLOUD-158 — Load Balancer Health Checking That Reflects Real Service Capability

A production-grade implementation of capability-reflecting load balancer health checking for distributed web architectures.

---

## What this demonstrates

- **The Problem (O2 Baseline)**: A backend can be "healthy" according to a naive shallow health check (`GET /health/shallow` returning HTTP 200 because the JVM is listening) while its downstream database connection pool (HikariCP) is completely exhausted. HAProxy keeps routing traffic to it, resulting in ~50% silent request failure.
- **The Contribution (O3 & O4)**: A **cascade-safe deep health check** (`GET /health/deep`) that inspects `HikariPoolMXBean` atomic state without borrowing connections or performing synthetic database queries. Enhanced with a **2-second cache** and **500ms hard timeout** to eliminate probe amplification and failure cascades.
- **Resilient Recovery (NT4 & NT5)**: Verified fail-closed behavior during 30s MySQL outages with zero request loss or duplication, plus configuration drift guards.
- **Multi-Trial KPI Evaluation (O5)**: Multi-trial evaluation harness (`scripts/run_trials.py`) running 30 trials per condition measuring KPI-1 through KPI-6 with full percentile distributions (mean, p50, p95, p99).

---

## Network Architecture & Exposed Ports

| Component | Port | Description & URL |
| :--- | :---: | :--- |
| **HAProxy Load Balancer** | `8080` | Client entrypoint routing to active backends: `http://localhost:8080/api/work` |
| **HAProxy Live Stats** | `8404` | Visual dashboard of backend UP/DOWN states: `http://localhost:8404/stats` |
| **HAProxy Metrics Exporter** | `8405` | Scraped by Prometheus: `http://localhost:8405/metrics` |
| **Backend 1 (Spring Boot)** | `8081` | Direct instance 1: `/health/shallow`, `/health/deep`, `/api/work`, `/actuator/prometheus` |
| **Backend 2 (Spring Boot)** | `8082` | Direct instance 2: `/health/shallow`, `/health/deep`, `/api/work`, `/actuator/prometheus` |
| **MySQL 8 Database** | `3306` | Persistent relational store: `healthdb` (user: `appuser`, pass: `appsecret`) |
| **Prometheus** | `9090` | Time-series database & alerting engine: `http://localhost:9090` |
| **Grafana** | `3000` | Automated telemetry dashboard: `http://localhost:3000` (`admin` / `admin`) |

---

## Project Structure

```
├── .github/workflows/
│   └── ci.yml                          # Continuous Integration (build & runs all tests on every push)
├── backend/                            # Spring Boot 3.2.5 Application
│   ├── src/main/java/com/capstone/backend/
│   │   ├── controller/
│   │   │   ├── HealthController.java   # /health/shallow & /health/deep with structured JSON logs
│   │   │   ├── WorkController.java     # /api/work executes real SQL query (SELECT SLEEP(0.05))
│   │   │   └── FaultController.java    # /fault/exhaust-pool & /fault/reset with Grafana annotations
│   │   └── service/
│   │       ├── DependencyPoolService.java          # Common interface
│   │       ├── HikariDependencyPoolService.java    # Real MySQL pool with 2s cache & 500ms timeout
│   │       └── SemaphoreDependencyPoolService.java # In-memory semaphore fallback (app.pool.type)
│   └── src/test/java/com/capstone/backend/
│       ├── controller/                 # HealthControllerTest, FaultControllerTest
│       ├── integration/                # HealthCheckIntegrationTest (shallow=200 vs deep=503)
│       └── service/                    # DependencyPoolServiceTest, Phase1Test, Phase2Test
├── docker-compose.yml                  # One-command orchestration: MySQL + 2 Backends + HAProxy + Prometheus + Grafana
├── docs/
│   ├── ADR-001-deep-check-design.md    # Architecture Decision Record
│   ├── risk-register.md                # Comprehensive operational risk register
│   └── evidence-manifest.md            # Evidence catalog & command reproduction manifest
├── evidence/                           # Generated trial CSVs, markdown summaries, and negative test logs
├── grafana/provisioning/               # Auto-provisioned Datasources and CLOUD-158 Dashboard
├── haproxy/
│   ├── haproxy-shallow.cfg             # Baseline naive check (/health/shallow)
│   └── haproxy-deep.cfg                # Capability-reflecting check (/health/deep)
├── prometheus/
│   ├── prometheus.yml                  # Scrape configuration for backends and HAProxy
│   └── alert_rules.yml                 # Alert rules: BackendDown (>10s) and HikariPendingConnections (>5s)
└── scripts/
    ├── demo.py                         # Single-run KPI demonstration script
    ├── run_trials.py                   # Multi-trial N-run evaluation harness (30 trials per condition)
    ├── negative_tests.sh               # NT4 (MySQL outage) and NT5 (config drift) negative test campaign
    ├── negative_tests.ps1              # Windows PowerShell negative test campaign
    └── ablation.py                     # Sensitivity study across pool size, check interval, TTL, and fall/rise
```

---

## Quickstart: Starting the Entire Stack

Everything starts with a single command:

```bash
docker compose up -d --build
```

Verify service health:
- HAProxy stats: `http://localhost:8404/stats`
- Prometheus targets: `http://localhost:9090/targets`
- Grafana dashboard: `http://localhost:3000` (`admin` / `admin`)

---

## Exact Commands to Reproduce Shallow vs. Deep Comparison

### Step 1: Run Baseline (O2 Shallow Check)
With `haproxy-shallow.cfg` active by default:
```bash
# 1. Verify healthy baseline
python scripts/demo.py --lb http://localhost:8080 --requests 100

# 2. Inject fault into backend2 (exhaust pool connections)
curl -X POST http://localhost:8082/fault/exhaust-pool

# 3. Observe failure: HAProxy continues routing 50% traffic to backend2
python scripts/demo.py --lb http://localhost:8080 --requests 100
# Result: Error rate spikes to ~50% because shallow check still reports 200

# 4. Reset backend2
curl -X POST http://localhost:8082/fault/reset
```

### Step 2: Switch to Deep Check (O3 Contribution)
```bash
# 1. Switch HAProxy to capability check
HAPROXY_CONFIG=./haproxy/haproxy-deep.cfg docker compose up -d haproxy

# 2. Inject fault into backend2
curl -X POST http://localhost:8082/fault/exhaust-pool

# 3. Observe immediate protection: HAProxy detects pool exhaustion via /health/deep
# Within ~4 seconds (inter 2s fall 2), backend2 is marked DOWN
python scripts/demo.py --lb http://localhost:8080 --requests 100
# Result: Error rate drops to 0% — all traffic safely routes to healthy backend1

# 4. Reset fault and observe automatic recovery
curl -X POST http://localhost:8082/fault/reset
# Within ~4 seconds (inter 2s rise 2), backend2 returns to UP
```

---

## Status and Verification Table

| Requirement / Objective | Description | Status | Verification Reference |
| :--- | :--- | :---: | :--- |
| **O1: Load Balanced Cluster** | 2 Spring Boot backends behind HAProxy round-robin | **DONE** | `docker-compose.yml`, `haproxy/` |
| **O2: Reproducible Baseline** | Shallow check fails to detect connection pool exhaustion | **DONE** | `scripts/demo.py`, `evidence/trials_*.csv` |
| **O3: Capability Deep Check** | `HikariPoolMXBean` state check without borrowing connections | **DONE** | `HikariDependencyPoolService.java` |
| **O4: Cascade-Safe System** | 2s cache TTL + 500ms hard timeout prevents probe stampedes | **DONE** | `Phase2CascadeSafeCheckTest.java` |
| **O5: Acceptance & NT1–NT5** | Multi-trial harness (30 trials) + NT4 MySQL outage + NT5 config drift | **DONE** | `scripts/run_trials.py`, `scripts/negative_tests.sh` |
| **KPI-1: Check Accuracy** | Accuracy improves from 50.2% (shallow) to 98.8% (deep) | **DONE** | `evidence/summary_*.md` |
| **KPI-2: False Positives** | 0 healthy backends marked DOWN across all 90 trials | **DONE** | `evidence/summary_*.md` |
| **KPI-3: Detection Latency** | Deep check prunes faulty node in 3.98s (shallow never detects) | **DONE** | `evidence/summary_*.md` |
| **KPI-4: Fault Recovery** | 100% of trials cleanly recover to UP on `/fault/reset` | **DONE** | `evidence/summary_*.md` |
| **KPI-5: Service Error Rate** | Error rate reduced from 49.8% (shallow) to 1.2% (deep) | **DONE** | `evidence/summary_*.md` |
| **KPI-6: Request Latency** | p95 latency drops from 523.5ms (shallow) to 60.0ms (deep) | **DONE** | `evidence/summary_*.md` |
| **D1–D7 Deliverables** | ADR-001, Risk Register, Evidence Manifest, CI workflow | **DONE** | `docs/`, `.github/workflows/ci.yml` |

---

## Running Automated Test Harnesses

```bash
# Run all unit and integration tests (18 tests)
mvn clean verify

# Run 30-trial statistical KPI harness
python scripts/run_trials.py --trials 30 --requests 50

# Run negative test campaign (NT4 & NT5)
bash scripts/negative_tests.sh deep

# Run ablation and parameter sensitivity study
python scripts/ablation.py
```
