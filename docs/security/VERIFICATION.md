# Executed verification evidence

Final source checkout `/Users/vedarthambilkar/Documents/WTF/MediRag`. All tests used synthetic data. No live credentials or external LLM calls.

## Maven test and package (directly in original repo, with final dependency overrides)

| Module | Tests | Failures/errors | Build |
|---|---:|---:|---|
| auth-service | 4 | 0 | SUCCESS |
| gateway | 2 | 0 | SUCCESS |
| appointment-service | 0 | 0 | SUCCESS |
| health-service | 0 | 0 | SUCCESS |
| mental-health-service | 0 | 0 | SUCCESS |
| diagnostic-service | 6 | 0 | SUCCESS |

Python original checkout contract: `Ran 5 tests`, `OK`. SHA-256 checked Gitleaks 8.30.1 final staged scan exit 0. Historical scan exit 1 (six findings). Bandit 1.9.4 Python app results: zero. OSV final: 224 versions queried, 3 affected packages, 4 advisory IDs.

## Final HTTP result (original checkout)

```text
PASS auth route health and request correlation
PASS appointments route health and request correlation
PASS health route health and request correlation
PASS mental-health route health and request correlation
PASS diagnostics route health and request correlation
PASS public admin registration denied
PASS spoofed privileged request denied
PASS patient cannot poison reference knowledge
PASS logout revokes access across services
PASS health profiles isolated
PASS chat session ownership enforced
PASS concurrent booking has one winner and one conflict
PASS cross-user cancellation denied
PASS cancellation is idempotent and slot rebookable
METRIC synthetic_ingestion_ms 942.0
PASS spoofed PDF rejected
PASS scan accepted into persistent queue
PASS cross-user scan denied
PASS retrieved evidence and citation delivered
METRIC queue_to_report_ms 1309.7
PASS authorized object read
PASS authorized generated report PDF
PASS cross-user deletion denied
PASS owner deletion removes database record and report
PASS deleted scan object unavailable
PASS fabricated citation triggers abstention
PASS cross-user chat deletion denied
PASS owner chat deletion
PASS owner health data deletion
PASS account-specific credential abuse throttled
RESULT 28 passed
```

## Migration and deployment

Baseline init: exit 3 on missing scan_uploads table. Hardening migration against isolated populated DB: exit 0. Original Compose PostgreSQL, Redis, RustFS clean infrastructure: all reported healthy; S3 readiness returned HTTP 200. Gateway image built prior to final compatible dependency overrides. Embedding image build did not finish due to PyTorch wheel download timeout. Full container build and image CVE scanning therefore remain unverified.

## Local benchmark output

```json
{
  "baseline_auth": {
    "n": 100,
    "concurrency": 4,
    "median_ms": 1.63,
    "p95_ms": 2.52,
    "requests_per_second": 2037.94
  },
  "hardened_auth": {
    "n": 100,
    "concurrency": 4,
    "median_ms": 2.14,
    "p95_ms": 4.67,
    "requests_per_second": 1612.69
  },
  "baseline_embedding": {
    "n": 30,
    "concurrency": 1,
    "median_ms": 5.77,
    "p95_ms": 6.05,
    "requests_per_second": 170.1
  },
  "hardened_embedding": {
    "n": 30,
    "concurrency": 1,
    "median_ms": 7.04,
    "p95_ms": 8.5,
    "requests_per_second": 137.4
  }
}
```
