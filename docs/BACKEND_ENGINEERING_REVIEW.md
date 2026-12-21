# Backend engineering review and measured optimization

Baseline revision: `e28c2a6`. Evaluation date: December 21, 2026. All database data, uploads and provider prompts used by the review were synthetic. The existing deployment topology remains seven services with PostgreSQL, Redis and private object storage.

## Findings and changes

| Area | Confirmed problem | Implemented change |
|---|---|---|
| Chat history listing | ORM loaded every session's message collection to count messages, yielding one query per session and transferring message bodies | Owner-filtered scalar projection with correlated count, bounded list and index on session/message ordering |
| Appointment history | Eager to-one mappings produced secondary selects for doctor and slot | Explicit fetch joins with stable pagination; lazy associations; immutable email input |
| Diagnostic metadata | Optional inverse one-to-one report produced secondary reads when listing scans | Scalar metadata projection for status and both list endpoints; no report, file URL or patient email hydration |
| Multimodal private index | Indexed retrieval performed one query per selected file; values endpoint loaded full embeddings | One owner-filtered projection for selected completed files; lightweight structured-value projection without vector materialization; parse page values once during ingestion |
| Private health cache | Pre-commit eviction and concurrent cache refill could reintroduce stale deleted health data; Redis availability affected reads | Authoritative bounded database reads only for personal meal plans; no shared or cross-user result cache |
| Public cache | Arbitrary filter keys increased memory use; booking evicted a directory that it never changed; Redis reads could fail the endpoint | Only the first default public page is cached; directory generations change after committed doctor registrations; resource list has bounded cardinality; cache failure falls back to PostgreSQL |
| Provider transactions | Mental chat held session lock during generation, and meal generation could publish after profile deletion or change | Short durable claims and fenced completion with a two-minute lease, provider outside the transaction, per-owner chat concurrency admission, stale-result rejection |
| Expensive retried requests | A lost document-answer HTTP response could repeat paid generation | Optional durable conversation-scoped `Idempotency-Key` reservation and payload fingerprint; completed replay skips retrieval, quota and model; unresolved reservation rejects duplicate work |
| Queue fairness and retry | A saturated owner could occupy the oldest pending scan page; deletions waited behind multiple long ingestions; failed deletes retried on every poll | Select candidates below the owner cap, recheck under admission lock, process due deletions between ingestions, persist jittered exponential deletion backoff |
| Upload and embeddings | Image validation/hash work and shared knowledge embedding ran within transactions | Validation and hashing before admission transaction; shared embedding before atomic repository save |
| Storage consistency | Receipt upload followed by a database rollback could leave a new object behind | Transaction rollback compensation for receipt and scan objects; bounded storage connect/read/write/call timeouts |
| Appointment concurrency | Duplicate timestamps were not constrained, repeated successful bookings could conflict, and historical appointments could reference modified slots | Unique doctor/slot time; confirmed-slot index; same-patient identical booked-slot replay; historical slots cannot be altered/deleted |
| Background email | Async tasks were handed managed entities and could accumulate without an explicitly sized executor | Two threads, queue capacity 64, immutable response snapshots and post-commit best-effort dispatch |
| Unbounded reads/deletes | Several legacy list APIs read complete histories; per-entity delete could hydrate all data | Bounded page options and deterministic ordering; health and chat bulk child deletion with owner checks |
| Connection pools / Redis | Every database service reserved five idle connections; redis calls lacked explicit deadlines and memory cap | Configurable pools, default one minimum idle and ten maximum; five-second pool acquisition; two-second Redis deadlines; Redis memory cap with no silent session eviction |
| External providers | Health and mental services still used a retired fixed model identifier and could send private data when only an API key was set | Configurable model and explicit private-provider authorization, typed response extraction/limits, fallback or 503, no automatic generation retries |
| UI request amplification | Workspace refreshed all three metadata endpoints every five seconds even when idle/hidden | Five-second polling while jobs are pending, thirty-second idle refresh, no hidden-tab periodic polling, and no overlapping scheduled refreshes |
| Maintenance | Redundant test-only ranking function, unused query methods and image base64 helper, per-request Redis scripts | Reuse actual ranking in tests, remove proven unused paths, reuse immutable Redis script objects |

### Database integrity and operational decisions

The optimized indexes use owner/filter columns followed by ordered fields to support backwards B-tree traversal. Explicit FK-side indexes reduce lookup and deletion costs. `migrations/004_backend_efficiency.sql` adds claim metadata, idempotency reservations, constraints and indexes without removing customer records. The unique slot migration will reject an existing duplicate timestamp. Inspect duplicates on a restored database and resolve the business conflict before applying it. Keep the active-confirmed appointment partial unique index, which permits historical cancelled appointments and later rebooking.

The private index continues to store OCR chunks and 384-dimensional vectors once per upload. It is already a durable owner-scoped embedding cache. Re-indexing and document deletion use the database transaction and existing fenced lifecycle. A generic Redis cache of private documents, vectors, retrieved excerpts or answers would duplicate sensitive content and introduce invalidation races. It was deliberately excluded because the measured private retrieval path is bounded and inexpensive relative to external generation.

Public directory cache keys are versioned and expire after the configured ten-minute TTL. Relaxation resources cache only the default page for sixty minutes because there is no write API. A future resource editing API must invalidate that page after commit. Filtered and paginated queries bypass Redis to avoid arbitrary key proliferation. Existing legacy meal-plan cache keys are no longer read or written and expire under their previous TTL. For an upgrade requiring immediate deletion of remaining legacy copies, have the storage operator remove the old owner-specific keys under the normal retention process.

Redis remains shared by authentication, throttling and the small public caches. The default 256 MB cap is configurable via `REDIS_MAXMEMORY`; `noeviction` prevents a cache write from silently removing session/rate-limit state. Monitor used memory and rejected writes, and size the cap for the deployment. Public caches fail open to the database; authentication and quota enforcement fail closed. Pool maximum and minimum idle are `DB_POOL_MAX` and `DB_POOL_MIN_IDLE`. With five database services the configured minimum idle floor drops from 25 to 5 and the default aggregate maximum remains 50 per application deployment. Size these alongside PostgreSQL's connection limit and replicas. Eleven idle JDBC connections were observed after the synthetic full-stack checks, before shutdown; this is an observation, not a controlled pool-size comparison.

### Request behavior and compatibility

Existing list endpoints retain their JSON list shape. They now accept `page` (zero-based, up to 10,000) and `size` (1–100, default 50). Diagnostic document and conversation page-response endpoints retain existing bounds and shape. Clients needing older records should request later pages. Appointment slot listing excludes past slots. Historical booked or cancelled appointment references cannot be changed through slot update/delete. A repeated identical confirmed booking by the same patient returns the saved appointment without another email.

Document turn creation accepts an optional `Idempotency-Key` header of 1–80 letters, digits, hyphens or underscores. Reusing it with the same normalized question and mode returns the saved turn without another model call or quota charge. Reuse with different content or an admitted unfinished/uncertain result returns 409. There are at most 200 keyed admissions per conversation. The workspace retains its key on request failure, clears it on success, cancellation or changed input, and uses memory only. Explicitly start a new request if a prior key's outcome is unavailable. Keys are removed with the conversation.

Concurrent chat/meal requests return 409 for an already active claim; chat also limits concurrent inference per verified owner, default two, configurable by `CHAT_MAX_ACTIVE_INFERENCES`. Retryable failed ingestion continues through the existing owner retry endpoint with a maximum of three attempts. There is no automatic paid-model retry. On a timeout or crash, a pending keyed diagnostic request remains reserved to avoid an uncertain duplicate charge. Chat and meal leases expire and permit a later explicit request. Completed-response replay is currently implemented for document turns and identical active appointment bookings; wellness endpoints prevent concurrent duplication but do not persist an idempotency key for a completed turn. The optional private external AI setting now covers all three generation-oriented services. Use an approved endpoint and model; without approved configuration chat falls back and meal generation returns 503.

## Measurements

### PostgreSQL baseline and optimized query patterns

Measured locally with PostgreSQL 16.16 in a disposable pgvector container. The fixture had 5,000 synthetic chat sessions, 200,000 messages (40 per session, message bodies 180 characters), 100,000 appointments and 100,000 sleep rows. Each chat listing returned 100 sessions with 4,000 total messages. A Java JDBC harness used the same fixture before and after the equivalent SQL projection/index changes, with two warmups and five measured listings. The unoptimized comparison fetched each session's entire message set, matching Hibernate's previous collection-size path. The optimized query selected message counts using a correlated subquery and row-owner indexes.

| Measure | Before | After |
|---|---:|---:|
| Chat listing SQL statements | 101 | 1 |
| Chat listing rows received by client | 4,100 | 100 |
| Chat listing median | 671.70 ms | 0.76 ms |
| Four-client throughput, completed listings in six seconds | 12 (2.00/s) | 38,171 (6,361.83/s) |
| Appointment owner/sort query, EXPLAIN execution | 5.113 ms | 0.037 ms |
| Appointment query buffer accesses | 834 | 4 |
| Sleep history owner/sort query, EXPLAIN execution | 5.357 ms | 0.049 ms |
| Sleep query buffer accesses | 640 | 4 |

Both ordered-history plans changed from sequential scan plus explicit sort (99,900 filtered rows) to backward index-only scan; 50 rows were returned, with zero heap fetches in this read-only fixture. These are controlled local SQL query shapes under a small synthetic workload, not production HTTP capacity or clinical performance. The large speedup reflects removal of repeated full scans and transfer of message bodies. Disk/CPU usage and end-to-end production latency were not measured.

The SQL fixture can be reproduced with a disposable schema: insert 5,000 sessions, assign 100 consecutive sessions per owner, insert 200,000 messages with `session_id = ((id-1)/40)+1`, and insert 100,000 appointment/sleep rows with ownership `((id-1)/100)+1`. Query owner 42. The old chat query first selects session IDs and then selects `id,content FROM chat_messages WHERE session_id=? ORDER BY sent_at` for every ID. The optimized query is:

```sql
SELECT (SELECT count(*) FROM chat_messages m WHERE m.session_id=s.id)
FROM chat_sessions s
WHERE s.user_id=42 ORDER BY last_message_at DESC,id DESC LIMIT 100;
```

For comparison use `EXPLAIN (ANALYZE, BUFFERS)` on `SELECT id FROM appointments WHERE patient_id=42 ORDER BY booked_at DESC,id DESC LIMIT 50` and the same pattern with `sleep_logs(user_id,date,id)`. Apply only the equivalent indexes in the benchmark schema (session owner/last/ID, messages session/time/ID, appointments patient/time/ID, sleep user/date/ID), analyze, and repeat. The JPA regression tests independently assert one prepared statement for a chat summary, appointment fetch-join and private batch projection. A three-document metadata page previously prepared four statements with the optional report relation; its scalar projection prepared one on the same real test database. A full page may also require a count query.

### Provider and resource behavior

A synthetic loopback provider delayed health/chat generation by three seconds. In the final integration run, deleting a profile while generation was waiting took 7.4 ms and deleting a chat took 9.1 ms. Both late responses were rejected and no private result was persisted. This is an observed post-change result, and the old blocking path was identified by transaction inspection rather than a matched HTTP latency benchmark.

A repeated document request returned the same turn with exactly one fixture provider invocation across both requests. Competing meal and chat requests each consumed one fixture provider invocation in total; the duplicate received 409. No live LLM fees or actual provider token usage were incurred during those tests. Reusing private vectors and fetching only structured values reduces model calls and vector bytes transferred. Indexed retrieval can now load up to three selected documents in one SQL statement rather than three.

## Verification

- 44 Java tests passed, including real PostgreSQL projection tests. Auth 4, appointment 3, health 3, mental-health 4, diagnostic 28, gateway 2.
- 28 service integration, 21 document workspace, 30 multimodal and 8 new backend reliability checks passed against the synthetic stack using real local embeddings and OCR.
- 5 embedding API contract tests passed with a temporary compatible test-only HTTP client in the existing local environment; the real local pinned embedding model was also used by the integration checks.
- 5 real Chrome workflow checks passed.
- Migration 004 executed twice successfully on the isolated application schema. Docker Compose configuration parsed using synthetic variables.
- No external generation provider or production data was used. Test resources and transient build outputs are removed after verification.

Run the Java suites with JDK 21 and disposable PostgreSQL/Redis, setting `MEDIRAG_DB_REVIEW_TEST=true` to enable the actual repository tests. CI provisions pgvector-compatible PostgreSQL and creates the service schemas. Run `tests/backend_efficiency_smoke.py` alongside the prior smoke suites using the synthetic fixture provider and explicit loopback URLs. The fixture's metrics endpoint counts calls solely for the test. Use `MEDIRAG_TEST_BASE`, `MEDIRAG_TEST_DIAGNOSTIC`, `MEDIRAG_TEST_HEALTH`, `MEDIRAG_TEST_MENTAL`, `MEDIRAG_TEST_PROVIDER` and `MEDIRAG_TEST_DB_CONTAINER` pointing at an isolated stack.

## Deployment and remaining engineering work

Apply migrations 001–004 to the intended environment after backing up and verifying on staging. Migration 004 must run without an outer single transaction because it uses concurrent index creation. Its initial constraint section takes locks and must be scheduled in a maintenance window. Provision the new configuration from `.env.example` and verify provider consent and the model ID. No migration was applied to user production data during this review.

The following improvements are deferred pending workload evidence or additional design:

- For upload admission, the actual object-store transfer still happens while the owner transaction is active. It is time-bounded and rollback-compensated. A durable staged-object reservation and orphan reconciliation process would make abrupt process-death cleanup stronger; the existing compensation cannot guarantee recovery from a crash between upload and commit.
- Receipt generation and object deletion still require cross-system coordination. Deletion is idempotent and has durable backoff; permanent storage corruption requires operator review. Failed ingestion status supplies a small durable retry queue with explicit admission; an additional broker or dead-letter service is unwarranted at current scale.
- Paid inference retries are deliberately absent. Provider connect/read timeouts and admission limits handle transient failures. A measured multi-replica failure-rate threshold and circuit-breaker behavior can be added if real provider outages justify it. Completed idempotent response replay for wellness endpoints needs its own durable request identity and retention design.
- Deep offset pages are capped. Evaluate seek-based pagination and trigram search only if genuine production cardinalities justify them.
- Remaining legacy internal diagnostic reference-analysis code is retained for existing callers/tests; no patient-facing path invokes it automatically. Standardize all older generic exception-to-400 mappings when API clients can adopt a coordinated error contract.
- Clinical validation, provider load/cost measurement, continuous performance regression budgets, production connection/saturation telemetry and adversarial fault injection remain separate from the local engineering benchmark.
