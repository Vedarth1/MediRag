# MediRAG product and engineering roadmap

The current product is a backend API for patient account sessions, verified doctor appointments, health profiles/sleep/meal plans, mental-health chat and asynchronous diagnostic report analysis. The diagnostic service owns private patient files, the administrator-managed reference corpus and report generation. Mental-health chat has its own persistence and context; it does not perform document RAG. The embedding service runs a pinned 384-dimensional model. There is no user-facing web client in this repository.

## Current workflows and weaknesses

| Area | Implemented | Partial or missing | Consequence |
|---|---|---|---|
| Identity | Patient enrollment, login, single active session and owner claims | Operator role provisioning; no workspace UI | Authorization is enforced; real release still needs identity governance. |
| Appointments | Doctor profile, slots, concurrent booking/cancellation and email | Durable notification outbox, paging and recovery | Workflow is usable but notifications are best effort. |
| Wellness | Private profile, sleep, meals and owner deletion | Pagination, clinical suitability and data lifecycle validation | Keep this distinct from document interpretation. |
| Mental-health chat | Persisted sessions/messages, limited conversation context, owner deletion | Creation stores opening text as title rather than first exchange; full history fetched before truncation; search/paging/retry | Existing chat requires bounded history queries and clearer first-message behavior. |
| Diagnostics | Single file upload, DB queue, image/report analysis, report PDF, owner-scoped reads/removal | No per-document status endpoint, bounded retry, content deduplication or fenced lease; fallback sometimes obscures provider failure | Users can poll a list but cannot reliably recover or manage a growing library. |
| Medical RAG | Global administrator reference retrieval, exact source IDs/quotes, abstention | No patient document follow-up, private report search, page citations or multi-document selection | The central document experience ends after initial analysis. |
| Deployment | Docker/CI, logs, health, synthetic integration evidence | Capacity, release gates and clinical evaluation remain | Product additions do not confer clinical or regulatory approval. |

## Priority decisions

Factors are qualitative (H/M/L). Complexity and ongoing cost reflect implementation and operations. Security impact identifies the principal risk; dependencies name the existing capability or preceding roadmap item. Maintenance considers new state and operational responsibility.

| Priority | Capability / current state | Value | Complexity | Security impact | Performance / cost | Dependency / maintenance decision |
|---|---|---|---|---|---|---|
| P0 | Personal document library / exists, weak management | H | L | owner-only IDs, signed links | bounded page reads / L | Reuse scans and status. Add filters, status detail and progress stages. |
| P0 | Background analysis / exists, weak fencing | H | M | stale worker writes and cross-retry races | capped queue / L | Reuse PostgreSQL worker; fence claims and cap attempts. |
| P0 | Failed analysis retry / missing | H | M | duplicate paid calls, partial artifacts | explicit bounded retry / M | Needs fenced claim, eligible failures, retry rate limit; no automatic paid replay. |
| P0 | Content deduplication / missing | H | M | hash lookup must be owner scoped | fewer storage/LLM calls / L | SHA-256 plus unique owner/content/type, serialize admission. Legacy rows remain valid. |
| P1 | Document-specific and selected-collection querying / missing | H | M | private document isolation, data sent to configured LLM | local bounded retrieval / M | Use explicit 1–3 report IDs; no ingestion into global corpus. Avoid new vector storage for first bounded release; measure demand. |
| P1 | Persistent multi-turn document conversations / missing in diagnostics | H | M | PHI retention, concurrent turns | bounded context / M | New owner-scoped conversations/turns in diagnostic schema; separate from mental-health chat. |
| P1 | Citations, relevant excerpts and PDF page references / partial global citations | H | M | fabricated evidence, private source navigation | small candidate set / L | Validate exact excerpts, use server-owned document IDs/page indices and authorized view endpoint. |
| P1 | Conversation search, rename, management, deletion / existing mental-health list/delete; missing in diagnostics | H | M | title/message search and deletion ownership | indexed paging / L | Owner-scoped title search, bounded transcript, cascade deletion of dependent conversations when source removed. |
| P1 | Multiple uploads / current endpoint supports repeated single uploads | H | L | request size and queue abuse | independent retries / L | Allow a burst of three independent multipart upload calls, selected documents in shared conversation. Defer batch endpoint until demand. |
| P1 | Persistent private indexing / missing | H | M | extra stored PHI, index deletion | improves repeat latency / M | Measure bounded transient retrieval first; implement durable index only with measured throughput and retention requirement. |
| P2 | Conversation/document export / PDF and view already exist | M | L | bulk PHI disclosure | L | JSON transcript is already available; downloadable bundles need export permission/audit. |
| P2 | Response regeneration and cancellation / missing | M | M | duplicate cost, stale turn writes | M | Synchronous bounded turns first; explicit idempotency and active-turn state as prerequisite. |
| P2 | Streaming LLM / missing | M | H | exposure of unvalidated claims before citation checks | higher concurrency / M | Defer; medical outputs must pass complete-response verification before showing claims. |
| P2 | User feedback / missing | M | L | avoid storing unnecessary PHI | L | Add after product usage supports evaluation and clinical feedback workflow. |
| P2 | User-level usage and admin monitoring / route logs only | H | M | aggregation, private usage data | M | Define cost units, privacy-safe counters and policy after actual model usage; no artificial metrics. |
| P3 | User-selectable model / configured server model only | L | H | inconsistent safety/quality, cost escalation | H | Defer until evaluated provider fleet and authorization; server-configured model remains. |

## Increment implemented in this iteration

P0 document admission, per-document tracking, deduplication and fenced worker retry; P1 owner-scoped report conversations over one or several selected private text reports, bounded recent context, title search, rename/delete, validated citations and page navigation. PDF pages are exact extraction pages, DOCX/TXT citations have no computed page number. Images continue through the existing diagnostic analysis path. Existing APIs are maintained, and mental-health chat recent context is now fetched in a bounded database query. New endpoints and limits are documented after implementation in `DOCUMENT_WORKSPACE.md`.

Medical responses remain educational. A valid quote confirms source provenance, not clinical interpretation. Real provider evaluation, production load, privacy governance, independent security review and prior release gates remain outstanding. Prefer completing these and validating the document workflow before investing in streaming, model selection or analytics dashboards.
