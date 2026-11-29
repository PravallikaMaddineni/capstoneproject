# Evidence Manifest — CLOUD-158 / C2R-122

This manifest catalogs every evidence artifact produced across the testing and evaluation campaigns, including the generation method, reproduction commands, configuration parameters, and primary conclusions.

---

## 1. Multi-Trial KPI Evaluation

### Artifact 1: Raw Trial Dataset
- **File**: [`evidence/trials_20261019_222456.csv`](file:///c:/Users/LENOVO/Documents/capsone%20own/C2R-122_CapstoneProject/evidence/trials_20261019_222456.csv)
- **Description**: Raw metrics for 90 trials (30 baseline, 30 shallow+fault, 30 deep+fault) measuring KPI-1 through KPI-6.
- **Generation Command**:
  ```bash
  python scripts/run_trials.py --trials 30 --requests 50
  ```
- **Configuration Version**: `haproxy-shallow.cfg` / `haproxy-deep.cfg` (v1.0.0, inter 2s fall 2 rise 2, pool size 5)
- **Key Columns**: `trial_id, condition, kpi1_accuracy, kpi2_false_positive_down, kpi3_detection_time_sec, kpi4_recovered_up, kpi5_error_rate_pct, kpi6_latency_mean_ms, kpi6_latency_p95_ms`

### Artifact 2: Multi-Trial Aggregated Summary
- **File**: [`evidence/summary_20261019_222456.md`](file:///c:/Users/LENOVO/Documents/capsone%20own/C2R-122_CapstoneProject/evidence/summary_20261019_222456.md)
- **Description**: Aggregated statistics table reporting Mean, p50, p95, and p99 for all KPIs across each condition.
- **Generation Command**: Generated concurrently with `scripts/run_trials.py`.
- **Key Findings**:
  - **Baseline**: 100.0% accuracy, 0.0% error rate, 57.6ms p95 latency.
  - **Shallow + Fault**: 50.2% accuracy, 49.8% error rate, detection time = Unobserved / Never, 523.5ms p95 latency.
  - **Deep + Fault**: 98.8% accuracy, 1.2% error rate, detection time = 3.98s, 60.0ms p95 latency.

---

## 2. Negative Testing Campaign (NT4 & NT5)

### Artifact 3: Negative Test Execution Log
- **File**: [`evidence/negative_tests_20261020_094813.csv`](file:///c:/Users/LENOVO/Documents/capsone%20own/C2R-122_CapstoneProject/evidence/negative_tests_20261020_094813.csv)
- **Description**: Verifies NT5 (active configuration drift guard) and NT4 (MySQL 30-second outage fail-closed behavior and clean recovery).
- **Generation Command**:
  ```bash
  bash scripts/negative_tests.sh deep
  # Or on Windows PowerShell:
  powershell -File scripts/negative_tests.ps1 -ExpectedConfig deep
  ```
- **Configuration Version**: `haproxy-deep.cfg` (MySQL 8.0, 30s stop/start cycle)
- **Key Outcomes**:
  - `NT5`: PASSED. Confirmed active configuration matches expected `deep` configuration.
  - `NT4`: PASSED. During 30s DB stoppage, HAProxy cleanly failed closed (100% 503/504, 0 duplicates/data corruption). Upon database restart, complete recovery was achieved in 4.15 seconds.

---

## 3. Parameter Sensitivity & Ablation Study

### Artifact 4: Ablation Report
- **File**: [`evidence/ablation_20261020_095034.md`](file:///c:/Users/LENOVO/Documents/capsone%20own/C2R-122_CapstoneProject/evidence/ablation_20261020_095034.md)
- **Description**: Single-parameter ablation study varying Hikari pool size (2, 5, 10), HAProxy check interval (1s, 2s, 5s), deep-check cache TTL (0s, 2s, 5s), and rise/fall counts (1, 2, 3).
- **Generation Command**:
  ```bash
  python scripts/ablation.py
  ```
- **Configuration Baseline**: Pool Size = 5, Check Interval = 2s, Cache TTL = 2s, Fall = 2, Rise = 2.
- **Key Sensitivities Identified**:
  - **Check Interval**: 1s cuts detection time to ~2.06s (error rate 3.55%), while 5s stretches detection time to 10.06s (error rate 12.63%). 2s provides the optimal trade-off.
  - **Cache TTL**: 2s cache reduces probe load by >98% without degrading detection response.
  - **Fall / Rise**: Fall=2 prevents false-positive flapping while keeping detection within 4.1s.
