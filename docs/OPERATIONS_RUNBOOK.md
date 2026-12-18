# Operations runbook

## Health and monitoring

Check gateway and each service's `/actuator/health`, readiness and liveness endpoints on the appropriate internal network. `GET /api/<service>/health` is a routing smoke check. Inspect JSON structured logs by generated `requestId`, route, status and duration. Alerts should monitor 5xx, auth 401/403 and 429 spikes, DB/Redis saturation, queue backlog and oldest age, storage errors, stale analyses, embedding failures and provider latency/token usage. Central metrics collection, cost alerts, immutable audit export and on-call routing still need deployment configuration. Never ingest request/response bodies, user identity, bearer header, presigned URL, provider responses or medical text into logs or incident tickets.

## Incidents and recovery

| Symptom | First action | Follow-through |
|---|---|---|
| Many 401s | Verify Redis health, signing key consistency and session format without printing values | Reauthenticate; investigate repeated failures and credential theft. |
| 429 responses | Check per-IP/per-account budgets and queue saturation | Adjust only from measurements. Block abusive accounts and protect cost limits. |
| Upload 400 | Verify extension/MIME, byte signature and size with synthetic sample | Do not ask for private originals in incident channels. |
| UPLOADED backlog | Check worker logs, embedding health, DB and S3 | Compare oldest age; capacity review. |
| ANALYSING beyond 30 minutes | Worker marks stale job FAILED | Investigate provider and storage state; require explicit operator review before resubmitting paid work. |
| No findings | Check source provenance, embedding health and eligibility | Abstention is expected with inadequate evidence. Send for clinician review. |
| DELETE_PENDING | Check private S3 access and DB progress | Retry is idempotent. Reconcile objects before closure. |
| PDF link expired | Request fresh link from the authorized report endpoint | Never share or log signed URLs. |
| Unexpected exposure | Contain access, preserve redacted evidence, notify privacy/security lead | Revoke affected sessions, authorize credential rotation, follow jurisdictional notification obligations. |

## Backup and recovery

Establish encrypted PostgreSQL backups using a restricted backup principal, private object-store snapshots/replication, configuration/secret recovery through the approved secrets store, and signed backup manifests. Test restoring to a separate isolated network; validate schema, object count/checksum, authorization and synthetic RAG smoke tests. Redis session data can be discarded through a coordinated session invalidation; retain rate limit/cache data only where operationally justified. Example logical backup for a local isolated environment (read-only):

```sh
pg_dump --format=custom --file=medirag-backup.dump --dbname=medirag_db
pg_restore --list medirag-backup.dump
```

The operator must define recovery point/time objectives, backup retention and key access. No production backup or restore was executed. Never run `docker compose down -v` on existing deployments. A backup containing erased personal data must be isolated, expired on schedule and have deletion reconciled if restored.

## Privacy and retention

Owner-facing deletion: `DELETE /api/diagnostics/{scanId}` queues private scan/report/file removal; `DELETE /api/health/my-data` removes profile, sleep and meal records; `DELETE /api/mental-health/chat/{sessionId}` removes owned chat and messages. Existing issued object links expire shortly or fail after object removal. Account-wide and appointment deletion, legally required medical-record holds, provider-side deletion, backup expiry, retention schedule and audit retention are unresolved policy/workflow decisions. Do not use the corpus as a patient data store.

For an India-based deployment, evaluate the Digital Personal Data Protection Act 2023 and associated 2025 Rules, notice/consent or applicable lawful processing, data principal requests, safeguards, breach response, children's data and cross-border/provider handling. For EU/US deployments evaluate GDPR health-data obligations or HIPAA covered-entity/business-associate status where applicable. Determine requirements with jurisdiction-specific counsel and clinical leadership. [India DPDP Act](https://www.meity.gov.in/static/uploads/2024/06/2bf1f0e9f04e6fb4f8fef35e82c42aa5.pdf) and [DPDP Rules](https://www.meity.gov.in/static/uploads/2025/11/53450e6e5dc0bfa85ebd78686cadad39.pdf).
