# Multimodal verification and evaluation

Evaluation run on December 18–19, 2026 against an isolated local stack. Synthetic content only. PostgreSQL with pgvector, Redis, RustFS S3-compatible object storage, Java 21 services, the pinned local MiniLM embedding model, Tesseract 5.5.1 English OCR, and a deterministic loopback chat-completion fixture were used. The tests did not call a paid or live external generation model.

## Automated results

| Suite | Passed | Scope |
|---|---:|---|
| Diagnostic Java tests | 24 | Existing workspace and RAG security, numeric citation verification, OCR parsing, provenance, routing, cached index, structured values, provider access policy and usage parsing |
| Authentication Java tests | 4 | Auth security and application context |
| Gateway Java tests | 2 | Gateway security |
| Mental health Java tests | 1 | Conversation context |
| Appointment and health Maven builds | Successful | No Java tests present |
| Existing service integration smoke | 28 | Authentication, other services, booking race, diagnostic receipt, isolation and deletion |
| Updated document workspace integration smoke | 21 | Queue/dedup races, scope, citations, history, provider-independent ingestion and deletion |
| Browser workflow | 5 | Real headless Chrome sign-in, quota, upload, query, value review, signed preview, deletion and sign-out |
| Multimodal integration smoke | 30 | Native/scanned/mixed PDF, raster formats/rotation, OCR accuracy, indexed queries, structured values, cross-modal provenance, exact original byte delivery, abstention, quotas, cancellation, failed OCR retry and deletion |

Total passing Java tests: 31. Total passing integration and browser checks: 84.

Migration 003 was successfully applied repeatedly to the isolated test schema. The final changed diagnostic and gateway test suites also passed from the original repository checkout. A redacted secret scan of the 45-file staged change set found no leaks.

The regression assertions for automatic diagnostic findings were intentionally updated to the safer ingestion receipt and cited question workflow. The initial cancellation test exposed a stale persistence-context race; disabling diagnostic Open EntityManager in View ensures the completion transaction sees a current fenced claim. The rerun passed. A failing OCR subprocess was injected once, then the actual OCR engine was used on owner retry.

## Deployment verification

A complete Linux source compilation and container assembly succeeded using an offline Maven dependency cache populated by the verified tests, with the same Java 21 Alpine runtime, Tesseract installation, non-root user and entry point as the diagnostic Dockerfile. The assembled image reported Java 21.0.13.1, included English OCR data and correctly recognized the synthetic phrase `Synthetic marker ALPHA 108 mg/dL`. The ordinary fresh-network Docker build was stopped during slow Maven dependency prefetch after the OCR package installation succeeded. The complete end-to-end integration tests ran against isolated local services and Docker-backed test infrastructure. A production deployment and a full clean-network Compose rebuild were outside this verification run.

## Reproducible synthetic corpus

`tests/multimodal_smoke.py` generates its inputs with Pillow, including native and mixed PDF, rasterized PDF, clean/rotated/degraded photographs, a blank image, contradictory hypothetical reports, and an annotated nonclinical image phantom. It also exercises JPEG and WebP and checks the original PNG SHA-256 at the loopback vision fixture.

All measurements below come from the final multimodal integration run. Character error rate (CER) and word error rate (WER) use Levenshtein distance on whitespace-normalized extracted text versus the known synthetic content. Structured rows count an exact match of test name, value, unit and printed interval.

| OCR fixture | CER | WER | Exact structured rows | Extracted rows |
|---|---:|---:|---:|---:|
| Clean photo | 0.00% | 0.00% | 2/2 | 2 |
| Rotated photo | 0.00% | 0.00% | 2/2 | 2 |
| Scanned PDF | 7.55% | 4.55% | 1/2 | 1 |
| Mixed PDF scanned page | 0.00% | 0.00% | 2/2 | 2 |
| Deliberately degraded photo | 25.16% | 27.27% | 0/2 | 0 |

Seven of ten expected structured rows were recovered exactly. Seven rows were emitted and all seven matched this small synthetic reference. This observed precision and recall are fixture-specific. The degraded image demonstrates why OCR confidence and a source preview must remain visible, and why uncertain values are withheld.

The end-to-end suite confirmed correct retrieval from a selected indexed source, unsupported question abstention, text and image mode separation, a cross-modal response containing both source kinds, a fabricated visual source rejection, a fabricated text citation rejection, unreadable-file abstention, and unchanged contradictory printed units. The deterministic fixture validates integration and citation checks. It cannot establish answer faithfulness of a deployed LLM, clinically relevant image observations, or diagnostic accuracy. The annotated phantom is a synthetic transport/reference-label fixture without clinical validation. A clinically reviewed radiograph corpus is still required.

## Performance and cost

Observed upload-to-COMPLETED times below include polling, local S3, background queue, extraction, embedding, database writes and receipt generation.

| Input | Time |
|---|---:|
| Native PDF | 761 ms |
| Scanned PDF | 2,173 ms |
| Mixed PDF | 2,198 ms |
| Clean PNG | 1,484 ms |
| Rotated PNG | 2,186 ms |
| JPEG | 1,484 ms |
| WebP | 1,577 ms |
| Degraded PNG | 1,489 ms |
| Unreadable PNG | 2,197 ms |
| Historical TXT | 757 ms |
| Contradictory TXT | 1,472 ms |

The retrieved text question took 84.2 ms, unrelated abstention 34.6 ms, text-only query with selected image 34.2 ms, and cross-modal question 312.1 ms. A phantom query took 75.9 ms. The cancellation fixture deliberately delayed the completion for three seconds. It verified that no cancelled turn was persisted. Previous-version isolated measurements recorded 777.1 ms for a text document question and 1,374.9 ms queue-to-report. These are individual fixture observations with different test conditions, so the figures are illustrative rather than a controlled benchmark.

The private index reuses OCR results and batched embeddings. The cache regression test verifies that an indexed question invokes neither S3 extraction nor repeat batch embedding. A 384-dimensional float vector occupies approximately 1,536 bytes before row and index overhead. The quota API measures original-file bytes and weighted units per owner. The eleven regenerated primary fixture files occupy 415,584 bytes of encoded input (about 406 KiB). Actual total disk usage additionally includes receipt PDFs, metadata, text, vector storage and backups. The measured run did not record aggregate disk consumption or peak CPU/RSS, and it did not generate billable token usage. Provider usage counters are populated only when the actual response includes token counts.

The local OCR and embedding workflows incurred no external inference fees. For illustration only, the documented preview Qwen 3.8 27B API pricing on the evaluation date was $0.80 per million input tokens and $4.00 per million output tokens. With an assumed 2,000 text input tokens and 700 generated tokens, the arithmetic estimate is $0.0044 for one question. With an assumed 2,000 text tokens, one image at 2,048 input tokens, and 500 output tokens, the estimate is about $0.00524. These are hypothetical, unbilled scenarios. Real prices and token counts vary with the selected provider, model, context and contract. [Groq model card](https://console.groq.com/docs/model/qwen/qwen3.8-27b)

## Re-run

Use a disposable local test system and set:

```bash
export MEDIRAG_TEST_BASE=http://127.0.0.1:38080
export MEDIRAG_TEST_DIAGNOSTIC=http://127.0.0.1:38085
export MEDIRAG_TEST_DB_CONTAINER=medirag-hardening-test-multimodal-postgres-1
```

Configure the diagnostic service with a loopback fixture endpoint and a synthetic API key plus `MEDIRAG_TEXT_MODEL=synthetic-text`, `MEDIRAG_VISION_MODEL=synthetic-vision`. Run `tests/fixture_llm.py` with its loopback port, and use a real private local embedding and Tesseract service. To exercise the daily limit assertion use `WORKSPACE_DAILY_VISION=2` in the diagnostic worker and `MEDIRAG_TEST_VISION_LIMIT=2` in the test runner. To exercise the one-shot OCR failure, configure `rag.ocr-command` to an absolute trusted executable path pointing to `tests/ocr_fixture.sh` and set `MEDIRAG_TEST_OCR_FAIL_FILE` to the same writable temporary marker path in both the test and worker. Never configure the test fixture in production.

Run from the repository:

```bash
python3 -m pip install Pillow
python3 tests/smoke_test.py
python3 tests/document_workspace_smoke.py
python3 tests/multimodal_smoke.py
```

Use Java 21 and each service's Maven wrapper to run its unit suite. The auth context test requires a disposable PostgreSQL instance with the auth schema and disposable Redis, plus synthetic environment variables. On recent JDKs use the Mockito Java agent if required by the environment.

An optional real browser check is provided in `tests/workspace_browser.cjs`. Use Node with playwright-core available on the module path, and set `MEDIRAG_TEST_CHROME` to an installed Chromium executable. It uses a new synthetic patient, signs in, uploads a fake laboratory report, verifies a cited response, opens the signed original, inspects structured rows, deletes the file and signs out.

## Remaining evaluation requirements

Use reviewed and representative medical document datasets to compare OCR and table recognition, validate reference range and unit fidelity, measure retrieval recall and human claim-level faithfulness, and verify reliable abstention. Include a qualified clinician-reviewed annotated imaging evaluation before real diagnostic or treatment-related workflows. Complete production load, security and privacy assessments, including hostile document processing, malware screening, TLS, encrypted storage, retention governance and provider controls. Production clinical accuracy and regulatory compliance have not been established.
