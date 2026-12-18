# RAG evaluation — synthetic local environment

## Protocol

No real patient data, paid model request or external AI service was used. PostgreSQL 16 with pgvector, Redis 7, S3-compatible RustFS 1.0.7, six Java services and the pinned real MiniLM 384-dimensional embedding model were run locally. The loopback `tests/fixture_llm.py` implements deterministic synthetic provider responses solely to exercise integration. `tests/smoke_test.py` uses random synthetic account identifiers, title, test reports and a private reference corpus. Baseline auth and embedding were run from the original Git revision against an isolated baseline database. Local tests cover component boundaries but are not clinical evaluation.

## Executed component and integration tests

- Maven all six modules `test package`: 12 JUnit tests passed (auth 4 including the original Spring context, gateway 2, diagnostics 6). The other three modules compile/package and are exercised through HTTP.
- Python API contract: 5 tests passed. Readiness, validation redaction, bounded batch, provider failure and concurrency saturation. The real updated model returned dimension 384 and successful embeddings separately.
- End-to-end synthetic HTTP regression: completed run verified 24 checks including role restrictions, spoofed identity, revocation, isolation, exactly one concurrent booking winner, canceled slot rebooking, real ingestion/retrieval, upload rejection, persisted citations, object and PDF access, owner deletion and fabricated-citation abstention. The expanded final suite passed all 28 checks from the original patched checkout, including owner health/chat deletion, cross-user chat deletion denial and credential abuse throttling.

## RAG observed results

| Case | Expected | Observed |
|---|---|---|
| Matching synthetic report/reference | Retrieved chunk with real ID/source and exact evidence | Passed through real MiniLM and pgvector, fixture provider, parser, report and PDF. |
| Empty retrieved data | Abstain without generation | Passed Java test. |
| Fabricated source ID | Reject generated findings and abstain | Passed Java and HTTP adversarial tests. |
| Fabricated quotation | Reject even when ID is retrieved | Passed Java test. |
| Out-of-range confidence / malformed JSON | Abstain | Passed Java tests. |
| Untrusted instruction text | Untrusted data is separate from system instructions | Passed prompt construction regression. |
| Long unpunctuated input | Bounded chunk size and termination | Passed Java test. |
| Spoofed upload MIME | Reject | Passed Java and HTTP tests. |
| Owner-only deletion and report retrieval | Unauthorized denied and authorized removal | Passed HTTP test. |

Citation correctness here means ID and exact substring membership in the retrieved context. The synthetic supported-citation and fabricated-citation cases passed. This is a controlled end-to-end functional check, not statistical accuracy, context precision/recall, faithfulness or clinical hallucination performance. Semantic claim support remains unverified. No live LLM prompt-injection resistance, jailbreak success rate, calibrated medical confidence, clinician disagreement, broad retrieval relevance, clinical hallucination rate or production token costs were measured. Do not report a clinical accuracy percentage from these tests.

## Performance measurements

Warm local Mac, Java 21, same synthetic inputs, HTTP client from loopback. Auth `/api/auth/health` 100 requests, four concurrent workers, five warm-up requests per service. Embedding `/embed` 30 requests, one worker, five warm-ups, same synthetic reference text and cached pinned weights. Measurements are point estimates, not production load-test capacities.

| Operation | Before median / p95 | After median / p95 | Throughput before → after |
|---|---:|---:|---:|
| Auth health | 1.63 / 2.52 ms | 2.14 / 4.67 ms | 2037.94 → 1612.69 r/s |
| Real embedding | 5.77 / 6.05 ms | 7.04 / 8.50 ms | 170.10 → 137.40 r/s |

The updated stack shows a modest absolute latency increase on these microbenchmarks; security controls and dependency changes were verified, not a performance improvement claim. In the first successful RAG run ingestion took 605.3 ms and completion polling observed a cited report after 679.1 ms. In the final original-checkout run these measurements were 942.0 ms and 1,309.7 ms. These include the synthetic local model fixture, scheduling delay and storage. No comparable baseline RAG pipeline measurement exists because the original clean database initialization failed and the original retrieval path could not reliably persist vectors/reports. Baseline PostgreSQL init actually exited 3 on `diagnostic.scan_uploads` missing. No separate production DB p95, vector p95, image pipeline latency, provider p95, CPU/heap saturation or concurrency-at-scale benchmark was conducted. The HNSW index is appropriate for empty/local corpus bootstrapping; evaluate recall and query plans with realistic data before tuning.

Initial suggested preproduction targets (not SLO commitments): gateway non-AI p95 <100 ms at 50 concurrent users, owner-scoped DB reads <50 ms p95, vector search <100 ms p95 on representative 100k+ corpus, embedding p95 <250 ms on deployed CPU, accepted upload response <1 s excluding network upload, worker completion p95 <60 s under defined provider budget. Track per-user queued jobs, CPU, memory, DB pool, LLM tokens and cost. Re-run benchmarks against deployment hardware; establish sample sizes, clinically reviewed reference corpus, ground truth and adversarial query set before promotion.
