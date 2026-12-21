# MediRAG — AI-assisted healthcare backend

Java 21 and Spring Boot microservices, FastAPI embeddings, PostgreSQL/pgvector, Redis and private S3 object storage. The API supports patient authentication, appointments, wellness, mental-health conversations and educational report analysis. Diagnostic results require qualified clinical review. The repository is a hardened release candidate with production blockers documented below.

## Getting started

See [deployment instructions](docs/DEPLOYMENT.md) before running Docker Compose, especially for an existing MinIO installation. Use independent secrets in `.env`, synthetic data and a new local project while testing. Only the gateway and local S3 endpoint are bound to loopback by default. The application requires approved privacy and clinical review for real medical information.

## Medical document workspace

Patients can browse and track their private uploads, retry recoverable failures, and ask questions across up to three completed text reports in a persistent conversation. Validated citations provide source excerpts and PDF page navigation. See [document workspace API](docs/DOCUMENT_WORKSPACE.md) and the [prioritized feature roadmap](docs/FEATURE_ROADMAP.md).

## Engineering documentation

- [Architecture](docs/ARCHITECTURE.md)
- [Security audit](docs/SECURITY_AUDIT.md)
- [Threat model](docs/THREAT_MODEL.md)
- [Production readiness and release checklist](docs/PRODUCTION_READINESS.md)
- [RAG evaluation and actual benchmark results](docs/RAG_EVALUATION.md)
- [Deployment and migrations](docs/DEPLOYMENT.md)
- [Operations runbook](docs/OPERATIONS_RUNBOOK.md)
- [Feature verification](docs/FEATURE_VERIFICATION.md)

Existing project reports and architecture image remain under `Resources/`. The design now includes Redis session revocation, protected reference ingestion, a persistent diagnostic worker, citations, evidence abstention, owner-scoped deletion, rate limits and structured request telemetry.

## Original project references

![Original architecture diagram](Resources/MediRAG.png)

[Original project report](https://docs.google.com/document/d/1ulWP9ggSW_vwUgjTTFjhJCC-oYw1BQrm0BAJSodKd2Q)

## Multimodal document workspace

Open the gateway at `/workspace/index.html` after deploying and signing in. The workspace supports private documents, scanned-page OCR, report photographs, source-linked queries and explicitly requested visual observations. See [multimodal architecture and deployment](docs/MULTIMODAL_RAG.md) and [evaluation results](docs/MULTIMODAL_EVALUATION.md).

### Backend reliability and performance

See [backend engineering review](docs/BACKEND_ENGINEERING_REVIEW.md) for measured PostgreSQL query plans, concurrency and idempotency behavior, caching policy, migration 004, and verification results.
