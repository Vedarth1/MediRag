# MediRAG architecture

Reviewed baseline commit `4a0c31a07da0d6cdcf0dae96112b677540000895` and its local Git history. The backend is Java 21, Spring Boot 3.5.16, Spring Cloud 2025.0.3 with compatible patched Jackson, Netty, Tomcat, PostgreSQL JDBC and supporting libraries, and FastAPI with a pinned MiniLM model revision. No browser frontend is present. The public API remains under `/api`.

```mermaid
flowchart LR
    C[Client] --> G[Reactive gateway]
    G --> A[Auth]
    G --> B[Appointment]
    G --> H[Health]
    G --> M[Mental health]
    G --> D[Diagnostics]
    G --> R[(Redis)]
    A --> R
    A --> P[(PostgreSQL / five schemas)]
    B --> P
    H --> P
    M --> P
    D --> P
    D --> S[(Private S3 bucket)]
    D --> Q[Persistent scan status worker]
    Q --> E[Embedding service]
    Q --> V[(pgvector public reference knowledge)]
    Q --> L[Configured LLM provider]
    H --> L
    M --> L
```

| Service | Responsibility | Internal port |
|---|---|---:|
| Gateway | Routing, CORS, identity check, request size and rate limits, correlation and timing | 8080 |
| Auth | BCrypt credentials, patient registration, login and renewable single active session, logout | 8081 |
| Appointment | Verified doctor profiles, available time slots, patient bookings and notification | 8082 |
| Health | Health profile, sleep records, meal generation | 8083 |
| Mental health | Owner-scoped chat and resources | 8084 |
| Diagnostics | Upload, queued analysis, reference admin ingestion, private reports and deletion | 8085 |
| Embedding | Fixed 384-dimensional vectors with bounded batch and concurrency | 8086 |

## Data flow and trust

Clients send a bearer JWT. The gateway strips caller-supplied identity/forwarding headers and validates signature, expiration and Redis session ID. Each authenticated downstream endpoint also validates token and session. Signing keys and credentials arrive through runtime configuration. Public routes are method/path allowlisted. Administrative knowledge ingestion requires ADMIN. Doctor profiles resolve the signed account email rather than equating separately generated primary keys. Patient-owned data uses signed user IDs or owner-scoped repository queries.

The diagnostic upload checks size, type signature and filename, writes a UUID-named object to private S3 storage and commits an UPLOADED database record. A scheduler atomically claims a job, extracts text or preliminary image terms, retrieves reference chunks and invokes the configured model outside the claim transaction. A separate transaction persists findings and report state. PDF generation is best effort. Stale claimed jobs become FAILED after 30 minutes for operator review. Owner deletion marks a record DELETE_PENDING and the worker retries S3 and database removal. The same private object is signed on each authorized read. Legacy report URL paths are narrowly interpreted.

The reference corpus is global education material only. The admin submits reference text, HTTPS provenance, source classification and title. Text is normalized, split into bounded overlapping chunks, embedded in bounded batches and stored with source metadata. Queries use cosine similarity, deduplicate candidates and rank by each candidate's strongest matching report query. Legacy chunks without provenance are excluded. Patient reports are retrieval queries and are never inserted into the global reference corpus. System instructions and untrusted user/reference materials occupy separate model messages. The parser accepts findings only with retrieved chunk IDs, exact excerpts, bounded confidence and severity, and otherwise returns an explicit abstention. The model is neither authorized to call tools nor to write directly to databases.

## Storage and lifecycle

Direct database, cache, embedding and downstream service ports are internal in Compose. The gateway and local development S3 ports bind loopback. PostgreSQL schema separation currently shares a database principal, so schema permissions are not an isolation boundary until production roles are provisioned. Redis enforces session revocation and rate limits. Health and chat deletion endpoints remove owner-scoped records. Diagnostic deletion removes object references and files. Backups and provider retention require separately governed expiry.

## Design decisions and residual architecture work

Keep the existing service boundaries and API paths. New deletion operations and citation fields are additive. Privileged self-registration is intentionally removed. Asynchronous diagnostic processing makes HTTP 202 truthful, but stale jobs are marked failed rather than auto-repeating ambiguous paid requests. Strictly bound model input, output and the worker queue throughput; future improvements require durable leases, a per-user queued-job cap, retry classification and a failed-job recovery flow. No distributed transaction exists between object storage, PostgreSQL and Redis. Backups, reconciliation, production schema migrations, service-specific principals, external TLS and a clinical review process remain required.

## Product iteration: private document workspace

The diagnostic service now supports owner-scoped paginated documents, deduplicated uploads, explicit bounded retries and fenced analysis claims. A distinct persistent document conversation associates one to three completed text reports with bounded multi-turn questions and source-aware answers. Private retrieval uses transient normalized chunks and local embeddings with validated excerpts and PDF page references. The shared reference corpus remains separate. Source deletion removes dependent private transcripts. See [workspace API and behavior](DOCUMENT_WORKSPACE.md) and the [feature roadmap](FEATURE_ROADMAP.md).
