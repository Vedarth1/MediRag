# Document workspace verification

Final tests ran directly from the original repo, using a disposable PostgreSQL/pgvector, Redis and S3-compatible RustFS stack, the actual cached MiniLM embedding model, and a deterministic loopback LLM fixture. No clinical patient data or external model calls were used.

| Verification | Result |
|---|---|
| Java build and package (all six services) | 6/6 successful |
| Java automated tests | 23/23 passed (auth 4, diagnostic 16, gateway 2, mental-health 1) |
| New tests added | 11 (10 workspace tests, 1 bounded mental-health history test) |
| New workspace synthetic HTTP checks | 22/22 passed |
| Existing full synthetic HTTP regression checks | 28/28 passed |
| Migration 002 | Exit 0 on populated disposable DB and a minimal legacy schema, existing scan row preserved |
| Secret scan of staged source | Gitleaks exit 0, no matches |
| Runtime | All six Java services and the real 384-dimensional embedding service started locally |

The first successful document question across synthetic TXT and two-page PDF took 562.1 ms. The final original-checkout run measured 777.1 ms including retrieval, deterministic provider, persistence and response. This is a small synthetic local measurement; capacity, clinical accuracy, real provider latency, privacy review and prior production release gates are outstanding. No new runtime dependency was introduced.

## Final workspace HTTP output

```text
PASS administrator reference seeded
PASS queued upload returns status and attempt metadata
PASS concurrent repeated uploads return original document
PASS only one persisted document for duplicate bytes
PASS same bytes uploaded by another user remain isolated
PASS concurrent first-time upload stores exactly one logical document
PASS foreign document status denied
PASS document library paginates status-filtered owner records
PASS foreign document cannot be selected in conversation
PASS duplicate source selection rejected
PASS persistent conversation rename and search
PASS conversation and transcript access are owner scoped
METRIC document_question_ms 777.1
PASS document-specific answer carries real page and source link
PASS multi-turn context resolves follow-up
PASS transcript persists with bounded pagination
PASS fabricated citation rejected and not exposed
PASS provider outage recorded as retryable failure
PASS owner retry succeeds with incremented attempt
PASS permanent extraction failure does not permit retries
PASS owner can delete a standalone conversation
PASS source deletion removes dependent conversation immediately
PASS source deletion does not affect another user workspace
RESULT 22 passed
```

## Existing workflows HTTP output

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
METRIC synthetic_ingestion_ms 520.7
PASS spoofed PDF rejected
PASS scan accepted into persistent queue
PASS cross-user scan denied
PASS retrieved evidence and citation delivered
METRIC queue_to_report_ms 1374.9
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
