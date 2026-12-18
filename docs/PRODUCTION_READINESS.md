# Production readiness assessment — 18 December 2026

**Decision: hardened release candidate, production release blocked.** Baseline commit `4a0c31a07da0d6cdcf0dae96112b677540000895`. The changes are implemented in place with backward-compatible API paths where safe. New role provisioning, session IDs, citations and data deletion are intentional contract changes. Existing storage/credentials require migration and rotation review before any deployment.

## Scoring rubric

Ten equally weighted categories, each 0–10. Zero = absent, 2 = basic code exists with material gaps, 5 = implemented controls with partial verification, 8 = end-to-end verified controls with operational evidence, 10 = independent production/clinical validation where applicable. Score is the sum out of 100, and any critical release gate overrides the score.

| Category | Before | After | Rationale |
|---|---:|---:|---|
| Authentication and authorization | 2 | 8 | Role escalation blocked, active session checks, method policy and isolation exercised. Role review/key rotation/MFA pending. |
| Secrets and infrastructure | 1 | 6 | Runtime config, private ports, non-root images, credentialed Redis, pinned infrastructure. DB/S3 least privilege/TLS pending. |
| Input/output security | 2 | 6 | DTOs, upload/type limits, generic errors, bounded generation. Malware and advanced fuzzing pending. |
| Dependency/supply chain | 1 | 7 | Framework/AI/library updates, Gitleaks/OSV/CI. Compatible patches reduced scans to four residual Spring advisory IDs. Vendor applicability reviewed; image scan and Spring upgrade require verification. |
| RAG evidence and reliability | 2 | 6 | Real retrieval, exact citation validation and abstention, synthetic regression tests. Clinical semantic review incomplete. |
| Privacy and retention | 2 | 6 | Owner data removal and log hygiene, provider and retention governance pending. |
| Backend correctness/concurrency | 3 | 7 | Queue, worker, row locks, cancellation, rebooking and clean schema startup. Durable lease/reconciliation/DB migrations pending. |
| Performance/scalability | 2 | 5 | Actual local measurement, input bounds and queue. Representative capacity targets unverified. |
| Testing/build evidence | 1 | 7 | Maven/contract/isolated HTTP verification and gateway image build. Full container build/CI/DAST incomplete. |
| Operations/observability | 1 | 5 | Health/shutdown, structured request correlation, docs, basic CI. SLO alerting, incident/restore drill and cost dashboards pending. |
| **Total** | **17/100** | **63/100** | Major reduction in observed risk, material production blockers remain. |

## Actual verification

- Baseline: five Java modules compiled with the original cached dependencies, auth test was initially blocked by missing test provider. With public dependencies and isolated PostgreSQL/Redis available the original auth context test passed (1 test). Baseline initialization SQL failed on an absent diagnostic table, exit 3. Baseline auth and embedding ran for performance comparisons.
- Hardened: all six Java modules compiled, 12 tests passed (auth 4, gateway 2, diagnostic 6) and all six packages built. Python 5 API tests passed. Real updated embedding model loaded and encoded synthetic data (384 dimensions). PostgreSQL/Redis/RustFS containers and all six Java APIs were run on a disposable local synthetic stack; localhost only. A 24-check HTTP suite passed, including real retrieval with a deterministic local provider, concurrent booking, cross-user isolation, citation rejection, PDF and S3 deletion. The expanded final suite passed all 28 checks directly against the final patched Java artifacts and embedding application from the original repository, including owner chat/health deletion and account-specific credential throttling.
- Dependency scan: 398 baseline → 48 intermediate → 4 final distinct advisory IDs across 215/224 queried artifact versions. The four are in Spring Framework 6.2.19. GHSA CVSS rates three Critical/one Medium, but Spring rates three Medium/one Low. Current source has no affected features; independent applicability review and supported fixed release remain necessary. Bandit found no embedding application issues. Six Gitleaks historical matches remain; final staged scan returned no matches after replacing a synthetic CI signing-key literal with ephemeral key generation. Production secret rotation has not been performed.
- Performance/clinical results: see [RAG_EVALUATION.md](RAG_EVALUATION.md) for actual measured median/p95 and unmeasured metrics.
- Docker: Compose configuration validated, clean infrastructure services (PostgreSQL, Redis, RustFS with named volume) started from the original Compose file, and the gateway image built before final transitive patch overrides. Embedding image build attempt failed due to timeout downloading an official PyTorch CPU wheel; the same updated Python package set was installed and tested locally. The additive hardening migration ran successfully on the isolated populated test DB (exit 0). Full application container build/boot and image vulnerability scan remain unverified. No live credentials, medical data or external AI calls used.

## Release checklist

- [x] Environment-injected credentials and non-root application runtime defined.
- [x] Patient registration cannot self-assign privileged roles. Session revocation enforced and tested.
- [x] Authenticated ownership, reference ingestion role restrictions and worker flow exercised locally.
- [x] RAG provenance checks and abstention verified using synthetic data and real embeddings.
- [x] Regression tests, CI configuration, point-in-time OSV scan and Gitleaks history review completed.
- [ ] Review historically exposed credentials and existing privileged account assignments. Authorize and rotate through planned maintenance.
- [ ] Resolve the four remaining Spring version matches or obtain approved documented applicability assessment and upgrade strategy; run image scanning and SBOM generation.
- [ ] Validate clean full container build and complete staging boot with immutable images, integration test of migration/backup/rollback, restore and recovery drills.
- [ ] Implement per-service DB and S3 principals and enforce internal network/TLS and secret rotation lifecycle.
- [ ] Add bounded durable worker leases, per-user queue cap/orphan reconciliation and production data lifecycle/retention deletion workflows across domains and backups.
- [ ] Conduct malicious-file fuzzing/malware isolation, independent authenticated security testing and load testing.
- [ ] Validate clinical citation entailment, real provider faithfulness, urgent-query handling and prompt-injection resistance using reviewed de-identified data and approved provider terms.
- [ ] Establish privacy jurisdiction, legal/clinical review, retention/legal hold and redaction controls. No HIPAA/GDPR/DPDP or clinical compliance claim.
- [ ] Deploy centralized metrics, health alerts, error correlation, per-model usage/cost limits and on-call incident operations.

## Documents

[Architecture](ARCHITECTURE.md), [security audit](SECURITY_AUDIT.md), [threat model](THREAT_MODEL.md), [RAG evaluation](RAG_EVALUATION.md), [deployment](DEPLOYMENT.md), [operations runbook](OPERATIONS_RUNBOOK.md). The detailed dependency advisory evidence and [executed verification output](security/VERIFICATION.md) are in `docs/security/`.

## Subsequent product iteration

The document workspace adds owner-scoped status/pagination/deduplication/retry, bounded/fenced processing, and multi-turn private report conversations with validated citations. The historical readiness score above remains the security-hardening snapshot. See [FEATURE_ROADMAP.md](FEATURE_ROADMAP.md), [DOCUMENT_WORKSPACE.md](DOCUMENT_WORKSPACE.md) and [FEATURE_VERIFICATION.md](FEATURE_VERIFICATION.md) for new product decisions and tests. This iteration does not close the independent release, provider/privacy and clinical evaluation gates.
