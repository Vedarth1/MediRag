# MediRAG multimodal document workspace

December 18, 2026

## Product boundary

A patient can upload medical documents and raster images, choose up to three completed files, ask cited questions, inspect original files and review explicitly printed laboratory results. The workspace provides information and document understanding. Clinical diagnosis, treatment, radiology interpretation and clinical confidence require qualified human review and clinical validation.

## Baseline and gap analysis

The starting point was commit 63b168f. The existing Java 21 Spring Boot services authenticate through JWT and Redis session validation at the gateway. Diagnostic-service uses PostgreSQL with pgvector, private S3-compatible object storage, a scheduled fenced worker, SHA-256 deduplication, and an internal FastAPI sentence-transformers embedding service. The document workspace already supported persistent owner-scoped conversations, search, deletion, bounded retries and verified exact-substring citations.

| Capability | Existing implementation | Improved implementation | Priority |
|---|---|---|---|
| Native text documents | PDFBox, POI, TXT, page citations | Native page text, preserved table rows, cached private embeddings | P0 |
| Scanned and mixed PDFs | Blank pages discarded; insufficient text failed | Per-page native/OCR selection, original page provenance, partial/unreadable status | P0 |
| Medical photographs | Routed directly to two-stage generic vision | Validated raster decoding, OCR on ingestion and explicit original-image queries | P0 |
| Radiology images | Automatic preliminary and final generic vision requests, self-reported confidence | Secure originals, lazy constrained visual observations, receipt without diagnosis or confidence | P0 |
| Retrieval | Extract and batch-embed original report on each question | Persist private vectors, hybrid lexical/semantic and structured-name matching, diverse selected-file evidence | P0 |
| Source trust | Text quotes and page references | OCR engine confidence, image observation provenance, numeric claim check, source-specific citation links | P0 |
| Medical measurements | Plain text only | Conservative explicit numeric rows, source/date/unit/range/flag fields | P1 |
| Conversation | Persistent document-only chat, recent questions always influenced retrieval | Mixed source selection, follow-up-aware retrieval, cancellation fencing | P1 |
| Identity/resource admission | Redis gateway request limits, PostgreSQL owner lock, pending queue cap | Configurable storage, daily modality/job/request limits, weighted reservations, reported token accounting, concurrent ingestion/inference caps | P0 |
| Client | No tracked frontend application | Real same-origin gateway workspace for uploads, status, retry, selection, conversation, values, previews, cancellation, quotas | P1 |
| Advanced document understanding | No layout-aware OCR or vision embeddings | Local OCR with rotation fallback and row preservation, model-neutral visual API | P1 |
| Clinical accuracy | Unvalidated general model | Explicit limitations and human review gate | P0 |

P2 work includes richer table layout and multi-language OCR, reliable dated longitudinal comparison with methods/units, provider-specific streaming and true provider cancellation, background migration of legacy document indexes, larger-scale reranking and evaluation. P3 work includes DICOM, multimodal vector retrieval, clinical model deployment and regulated clinical workflows. These require datasets, infrastructure or validation whose value depends on measured demand.

The prior fixture run recorded one document question at 777.1 ms and queue-to-report at 1,374.9 ms. These are small synthetic observations from the preceding version, with different ingestion behavior and no scanned document support. They provide context for the new evaluation, without establishing a controlled speedup.

## Architecture

```mermaid
flowchart TD
    U[Authenticated workspace browser] --> G[Gateway JWT session and rate limits]
    G --> D[Diagnostic API]
    D --> A[PostgreSQL owner admission and usage]
    D --> S[Private object storage]
    D --> J[Durable scan lifecycle row]
    J --> W[Fenced background worker]
    W --> S
    W --> F[Native document or validated raster]
    F -->|Native PDF DOCX TXT| N[Page text and rows]
    F -->|Scanned page or raster| O[Local Tesseract OCR]
    O --> N
    N --> E[Batch MiniLM embeddings]
    N --> V[Conservative printed values]
    E --> I[Private pgvector chunks]
    V --> I
    W --> R[Ingestion receipt and page manifest]
    D --> Q[Owner-selected conversation]
    Q --> I
    Q --> H[Lexical semantic and value matching]
    I --> H
    H --> T[Text generation or evidence-only]
    Q -->|Visual route| M[Original images from private storage]
    M --> L[Configured vision model]
    H --> L
    L --> C[Provenance and citation checks]
    T --> C
    C --> P[Persist fenced conversation turn]
    P --> U
```

The storage and worker are reused. The new private index lives in the same diagnostic database and stores pgvector 384-dimensional embeddings. The owner constraint is applied when loading each selected scan. At most 240 normal chunks are retrieved across three documents, so exact in-process cosine ranking is bounded; an approximate nearest-neighbor index would add operational overhead with little benefit at this scale. The shared administrative reference corpus stays separate. Legacy completed text documents without an index remain queryable using the earlier extraction path. Legacy image files are usable in the visual route; they are not automatically reprocessed.

### Ingestion

Uploads verify signatures, bound size to 20 MiB and decode raster file headers before allocating an image. JPEG, PNG and WebP are decoded using ImageIO and the WebP plugin. Images are limited to 8,192 pixels per dimension and 24 million pixels in total. PDFBox reads at most 50 pages and 24,000 extracted characters. Pages with fewer than 20 alphanumeric text-layer characters are candidates for OCR, up to ten pages per PDF; the remaining pages receive explicit unreadable status. OCR downsizes a working copy to a 2,400-pixel maximum side and retries rotations when the initial result lacks sufficient recognition confidence. Original images are never resampled for visual queries.

Tesseract runs locally in a bounded subprocess with a 15-second timeout per attempt, redirected private temporary files, output size checks and cleanup. It emits word-level TSV confidence. Numeric tokens below 85 engine confidence are replaced with an unreadable marker; pages with insufficient usable text or confidence below 70 remain unreadable. Pages with uncertainty or omissions are marked partial at the file level. These thresholds are engineering heuristics and can miss errors. Mixed layouts and handwritten text remain difficult.

DOCX tables retain explicit cell delimiters; native PDFs use position-sorted text and preserve page boundaries. Row-aware chunks keep short rows together. Conservative structured extraction supports rows containing an explicit test name, number, unit and printed numeric interval, with optional laboratory flag and explicit ISO collection/report date printed on the page. The source row and OCR confidence are preserved. No missing numerical value, unit, reference interval or date is inferred. Complex multi-column PDFs and OCR rows can remain plain text if parsing is ambiguous.

The worker extracts, embeds and prepares chunks before the completion transaction. The claim token is checked before writing index entries and the receipt. The worker uses bounded owner-wide jobs and the existing retry/lease mechanism. Generation is no longer an ingestion dependency. Failed workers can retry while unreadable media remains available for original-image queries.

### Retrieval and answer generation

The conversation API accepts AUTO, TEXT or VISUAL mode. TEXT only retrieves document/OCR passages. AUTO uses a vision request for selected image-specific questions or when no text is selected and an image is present. VISUAL requests original raster bytes. The original image limit for a provider request is three million bytes per file and two images. A file larger than this remains stored and viewable, with explicit visual unavailability.

Hybrid ranking combines cosine similarity and query token overlap, plus a boost for explicit structured test names. Source diversity preserves the highest ranked candidate from each relevant selected document, then fills up to six passages. Nearby conversational questions are used only for follow-up-like wording. A text prompt contains the current question, up to five previous turns, source identifiers and bounded passages. It requires exact excerpts, printed units and ranges, and attribution of OCR/contradictory data. The server rejects fabricated source IDs, nonverbatim excerpts, duplicate citations and newly introduced numeric claims. These checks verify evidence boundaries; semantic faithfulness still depends on the model and human review.

Visual prompts combine source excerpts and original image bytes. The response may cite a text report and list clearly identified visual observations. Only nonclinical visible properties such as labels, orientation and image quality are requested. Image citations are labeled VISUAL_OBSERVATION and carry the configured model ID; their content is an unverified model observation. A vision abstention may return retrieved text excerpts. Provider failures or unapproved configuration return evidence-only or explicit visual unavailability.

## Model decisions

| Candidate | Domain and engineering tradeoffs | Decision |
|---|---|---|
| Tesseract English | Local CPU OCR, word scores, mature CLI, Apache 2.0; limited handwriting and complex tables | Implemented and tested with 5.5.1 |
| PaddleOCR / PP-StructureV3 | Layout and table structure recognition; larger Python/model runtime and deployment surface | Evaluate on real layout corpus before adoption |
| all-MiniLM-L6-v2 | Existing pinned 384-dimensional text encoder, small, local, 256-wordpiece input limit; general-domain vocabulary | Retained, batch embedded; test terms also matched lexically |
| BiomedCLIP | Research biomedical image/text contrastive model; useful for large image collections rather than generating cited clinical reports | Defer until a retrieval corpus and clinically relevant benchmark exist |
| Generic vision model via compatible chat API | Original image input, replaceable endpoint/model; medical reliability, privacy and cost dependent on provider | Explicitly configured, nonclinical observations, disabled for unapproved external providers |
| Medically specialized VLM | Potential domain knowledge, research or model-specific licensing and hardware, clinical validation necessary | No deployment until a reviewed evaluation and appropriate data-handling authorization |

As of December 18, 2026, Groq documents Qwen/Qwen3.8-27B (model ID `qwen/qwen3.8-27b`) as a preview text/image model. The previous Llama 4 Scout model has a documented deprecation history. A preview provider is not an appropriate fixed production dependency. The configuration leaves both generation model IDs empty. Select approved models with independently verified accuracy and availability. An OpenAI-compatible endpoint can be local or explicitly authorized HTTPS. No live model comparison was conducted because this run uses synthetic data and a deterministic loopback fixture.

Sources for model capabilities and engineering rationale:

- [Tesseract OCR quality guidance](https://github.com/tesseract-ocr/tessdoc/blob/main/ImproveQuality.md)
- [Tesseract CLI reference](https://github.com/tesseract-ocr/tesseract/blob/main/doc/tesseract.1.asc)
- [MiniLM model card](https://huggingface.co/sentence-transformers/all-MiniLM-L6-v2)
- [PaddleOCR project](https://github.com/PaddlePaddle/PaddleOCR)
- [BiomedCLIP model card](https://huggingface.co/microsoft/BiomedCLIP-PubMedBERT_256-vit_base_patch16_224)
- [Groq model deprecations](https://console.groq.com/docs/deprecations)
- [Groq Qwen 3.8 27B model card and pricing](https://console.groq.com/docs/model/qwen/qwen3.8-27b)
- [Groq vision API](https://console.groq.com/docs/vision)

## API contract

All workspace endpoints use verified bearer authentication and ownership checks. JSON response fields added to prior contracts are backward compatible. Ingestion formerly produced automatically inferred medical findings; new uploads generate a document-processing receipt with empty findings and no numerical model confidence.

| Endpoint | Description |
|---|---|
| POST /api/diagnostics/upload | Multipart file, optional scanType. Returns 202 queued scan or owner-scoped duplicate. Repeat for multiple files. |
| GET /api/diagnostics/documents | Existing paginated list plus `extractionState`, `indexedChunks`, `pageManifest` |
| GET /api/diagnostics/{id}/status | Same status/attempt metadata; page manifest entries such as `1:NATIVE_TEXT,2:OCR:94` |
| POST /api/diagnostics/{id}/retry | Owner-only retry for eligible failure |
| GET /api/diagnostics/{id}/values | Printed value records with page, method, OCR recognition score and original row |
| GET /api/diagnostics/{id}/view | Short-lived signed original object URL |
| GET /api/diagnostics/{id}/report | Ingestion receipt and signed receipt PDF |
| POST /api/diagnostics/conversations | Create selected-document/image scope, max 3 sources |
| GET /api/diagnostics/conversations | Paginated history and title search |
| POST /api/diagnostics/conversations/{id}/turns | Question and optional `mode` AUTO / TEXT / VISUAL |
| GET /api/diagnostics/conversations/{id}/turns | Paginated persisted turns |
| POST /api/diagnostics/conversations/{id}/cancel | Mark active claim cancelled; return 204, pending inference finishes or times out, no turn committed |
| GET /api/diagnostics/usage | UTC daily limits/counters, storage, weighted units and provider-reported token counts |
| DELETE /api/diagnostics/{id} | Async deletion of original, receipt, private chunks and dependent conversations |

Example request:

```json
{"question":"Compare the glucose results printed in the selected reports.","mode":"TEXT"}
```

Citation response fields include scanId, fileName, pageNumber, excerpt, sourcePath, kind (NATIVE_TEXT, OCR, VISUAL_OBSERVATION), ocrConfidence and model. Older persisted citations may have null metadata. Outcome includes ANSWERED, EVIDENCE_ONLY, NO_EVIDENCE, RESPONSE_REJECTED, VISUAL_OBSERVATION or VISUAL_UNAVAILABLE. A rate or quota violation returns 429. An absent source returns 404. A cancelled or concurrent conversation request returns 409.

A browser workspace is available at `/workspace/index.html` from the gateway. It supports file selection and drag-drop, statuses, retry, tabs for original PDF/image viewing, structured rows, persisted chats, citations and cancel. The JWT is kept in memory during the session; document filenames/model answers are rendered as text nodes. The gateway upload bucket may limit batches to its capacity and the user can retry files that exceed it. True incremental token streaming is deferred until a safe verified streaming protocol exists. Cancellation prevents persistence and keeps the inference slot occupied until the provider call returns, so it does not guarantee immediate termination or cost avoidance.

## Resource limits and security

The existing database owner advisory lock serializes quota reservations, new queue entries, claims and conversation admission. Redis gateway limits remain enabled. Daily counters are per authenticated owner and UTC date. Default caps are 25 documents, 15 images, 20 potentially OCR-consuming jobs, 100 text and 15 potentially visual queries, 200 MiB original file bytes, 10 queued/active jobs, 1 active ingestion per owner, 2 active inferences and 2,000,000 weighted reservation units/day. AUTO on mixed image conversations reserves vision capacity conservatively, even when text suffices. PDF uploads reserve one OCR job because scanned-page needs are not known until processing; retries reserve again. Visual and text reservations are 32,000 and 16,000 units respectively. They are admission estimates, not provider tokens. When supplied, provider usage.total_tokens is recorded separately; requests are denied once reported usage reaches the configured daily ceiling. In-flight reservations are conservative and cannot guarantee an exact billed-token cap for every model.

The existing private object storage and short-lived signed access remain. Private index rows have a scan FK and explicit deletion in the fenced cleanup transaction. PDFs, images, OCR output, chunks and histories are sensitive even when stored privately. No medical contents or prompts should appear in application logs. External private AI access is off by default. Explicit authorization, approved endpoint, encryption and contractual data handling are prerequisites for external generation. Loopback development endpoints permit synthetic fixtures.

For public or production deployment, require TLS termination, encryption of database and object volumes/backups at rest, secret rotation, egress allowlisting, malware screening/quarantine and retention/deletion governance. Apply OS/container memory/CPU/PID limits and use bounded temporary storage for OCR and PDFBox. The existing local development compose is not a compliance-certified environment. Complex malicious compressed PDFs need stronger isolated parsing and resource limits before untrusted internet exposure. No DICOM parsing or clinical image claims are implemented.

## Migration and deployment

Back up the application's database and object metadata before upgrading. With diagnostic service stopped, apply existing migrations in chronological order, then `migrations/003_multimodal.sql` using migration privileges. The upgrade adds optional scan metadata and a non-null cancellation flag with a default, a private chunk table with vector and FK, and a daily usage table. The script is repeatable. There is no automatic rewrite or deletion of older reports; legacy records may contain earlier model-generated findings and confidence estimates. For new entries use the private workspace instead.

The diagnostic Dockerfile installs Tesseract English data. For native development, install Tesseract and verify `tesseract --version` (and `tesseract --list-langs` includes eng). Set `rag.ocr-command` only to a trusted executable. Use `.env.example` to configure quotas and models. The provider API URL is `LLM_API_URL`. Explicitly set `MEDIRAG_TEXT_MODEL` and `MEDIRAG_VISION_MODEL` only after provider approval; set `MEDIRAG_ALLOW_EXTERNAL_PRIVATE_AI=true` only with approved external HTTPS data handling. Models and the original database can remain untouched while local retrieval and OCR work.

Start the existing services with Docker Compose after the migration/build. Open the gateway workspace at http://localhost:8080/workspace/index.html and sign in with a patient account. For synthetic tests use a dedicated isolated stack and loopback fixture, never a production database.

## Clinical validation gates

- Use appropriately licensed or de-identified diverse medical report layouts, dates, units and handwritten or poor scans to measure OCR field-level error, abstention and contradictory-document handling.
- Review image observations with qualified radiologists using reference annotations and task-specific protocols. The synthetic PNG fixture tests transport, source provenance and abstention routes only.
- Establish claim-level human faithfulness evaluation, adversarial injection resistance, representativeness and model version monitoring before clinical deployment.
- Add a human-review workflow and applicable medical, privacy and regulatory assessment before diagnosis, triage or treatment functionality.

See [MULTIMODAL_EVALUATION.md](MULTIMODAL_EVALUATION.md) for measured fixtures, scope and performance.
