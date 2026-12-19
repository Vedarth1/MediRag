# Document workspace and conversations

## User workflow

1. Upload one or more PDF, DOCX or TXT reports using the existing single-file endpoint. The gateway accepts a burst of three uploads per user and replenishes one upload per minute; each upload keeps independent status and failure handling. Existing image workflows remain supported for diagnostic analysis. The system does not require a new UI to use these APIs.
2. Poll the individual document status or browse the paginated library. Recoverable failed analysis can be requeued with an explicit owner retry. Report generation remains background work.
3. Select one to three completed text reports and create a named conversation. Ask a question, review its cited excerpts, and continue with a follow-up. Rename, search or delete the conversation. The transcript is a paginated JSON resource and can be saved by an authorized client.
4. Click a citation's `sourcePath` using an authenticated request to obtain a fresh signed URL. If `pageNumber` is present, navigate to that physical PDF page (1-based). DOCX/TXT have `null` because they do not have stable PDF page numbers. The excerpt is verbatim within the normalized extracted text; whitespace may differ from the visual document.

## API contract

All endpoints below require the existing bearer JWT and active session. The API returns 404 for another user's document or conversation. A document being analyzed or deleted cannot be selected. Status and result fields are additive to the existing upload/list responses.

| Method and path | Body/query | Response |
|---|---|---|
| `POST /api/diagnostics/upload` | Multipart `file`, optional `scanType` | 202 document status, includes `duplicate` |
| `GET /api/diagnostics/documents` | `status` optional, `page=0`, `size=20` (max 50) | 200 `{items,page,size,totalElements,hasNext}` |
| `GET /api/diagnostics/{id}/status` | — | 200 document status, pipeline, size, attempts, failure code and retry eligibility |
| `POST /api/diagnostics/{id}/retry` | — | 202 requeued; 409 ineligible, 429 queue full |
| `DELETE /api/diagnostics/{id}` | — | 202 deletion queued; dependent conversation history removed immediately |
| `POST /api/diagnostics/conversations` | `{"title":"Review test report","scanIds":[21,22]}` | 201 named conversation with selected document IDs |
| `GET /api/diagnostics/conversations` | `search` title substring (case insensitive), `page`, `size` | 200 paginated owner conversations |
| `GET /api/diagnostics/conversations/{id}` | — | 200 conversation details |
| `PUT /api/diagnostics/conversations/{id}` | `{"title":"Updated title"}` | 200 renamed conversation |
| `GET /api/diagnostics/conversations/{id}/turns` | `page`, `size` | 200 chronological paginated history |
| `POST /api/diagnostics/conversations/{id}/turns` | `{"question":"Which value is mentioned on the report?"}` | 201 persisted answer and validated citations |
| `DELETE /api/diagnostics/conversations/{id}` | — | 204 conversation and turns removed |

Document state is `UPLOADED` (waiting), `ANALYSING` (claimed), `COMPLETED`, `FAILED` or `DELETE_PENDING`. `analysisAttempts` counts new worker claims (legacy rows with no counter report zero). `failureCode` is `INVALID_DOCUMENT`, `PROCESSING_FAILED` or `LEASE_EXPIRED`. Unreadable/permanently invalid documents require correction and a new upload; temporary I/O, provider or expired claim failures may be retried up to three total claims. Historical failed rows with an inconsistent persisted report require operator reconciliation. Retrying an active or completed document is rejected. No expensive provider call is automatically repeated after an ambiguous failure.

Duplicates are exact SHA-256 byte matches within the same patient and requested scan type, regardless of filename. The original row, status and stored object are returned, with `duplicate=true`; changed bytes create a new record. Historical uploads have no digest and are not backfilled automatically. The queue admits at most ten pending/active scans per patient. A fresh UUID claim fences late worker completion and failures, and a 30-minute stale claim is marked failed. This deliberately avoids re-playing paid analysis by default. Storage cleanup after transaction failure remains best effort and requires operational orphan reconciliation.

## Answer and evidence semantics

Example synthetic response:

```json
{
  "id": 12,
  "question": "What marker does the report mention?",
  "answer": "The report mentions a fictional marker.\n\nFor information only. Discuss medical interpretation with a qualified healthcare professional.",
  "outcome": "ANSWERED",
  "citations": [{"scanId": 22, "fileName": "sample.pdf", "pageNumber": 2,
    "excerpt": "Synthetic page two contains the fictional BETA marker and value 456.",
    "sourcePath": "/api/diagnostics/22/view"}],
  "createdAt": "2026-12-18T12:00:00"
}
```

- `ANSWERED`: provider answer plus one or more validated exact source excerpts. The source ID, file, physical PDF page and navigation path are assigned by the server.
- `EVIDENCE_ONLY`: provider is disabled or unavailable, but local retrieval found relevant excerpts. No generated medical interpretation is supplied.
- `NO_EVIDENCE`: retrieval or provider found inadequate evidence, so the system abstains.
- `RESPONSE_REJECTED`: malformed or invented provider citations/invalid response are discarded and the system abstains.
- 503 indicates an embedding/storage failure; the active turn is released and no incomplete answer is written. 422 indicates unsupported extraction or a report set exceeding the bounded workload. 409 indicates an unavailable source, a concurrent active turn, or an expired/replaced claim. 429 indicates a rate or workspace cap.

The system never grants the model access to authorization, databases or storage tools. Only selected owner-authorized report excerpts and bounded recent history enter the configured provider request. The model cannot choose extra documents. Cite validation proves exact excerpt membership, not clinical entailment. Medical diagnosis, treatment and urgent triage require qualified review. Input and document instructions remain untrusted, and no raw private text is logged. Provider retention and processing must be separately approved for real patient data.

## Persistence and performance

The workspace reuses `scan_uploads`, S3 storage, the existing text parser and embedding client. The new diagnostic schema contains `document_conversations`, its selected scan IDs, and `document_turns` (question, outcome, answer, citation records). The source document corpus is deliberately private and transient in this first bounded release: each question extracts the selected report pages and generates local embeddings, scores against current/recent questions, sends the top six excerpts to the configured LLM, and discards the transient chunk/embedding set. This keeps the original file as the source of truth and avoids storing extra raw report copies or mixing personal data into the shared admin corpus. Recent context includes five turns; retrieval uses the two most recent user questions to help resolve follow-ups. The response is capped at 2,000 generated characters, each user question at 1,000 characters and each request at three documents, 240 passages and six selected excerpts. A conversation has at most 100 turns and a patient at most 100 conversations. The gateway permits an initial burst of two questions and a sustained question approximately every six seconds. Document question generation occurs outside database transactions. An owner-scoped active token permits one active turn per conversation, expires after five minutes and prevents stale results from being committed.

Repeated extraction/embedding is the main scaling trade-off and should be measured before introducing a private persistent index with consent, encryption, lifecycle and delete semantics. PDF extraction uses one-based page provenance and preserves standalone numeric values. DOCX tables are now included; scanned-image PDFs and OCR are still unsupported. When a source is deleted, all conversations referencing it and their history are removed as part of the owner mutation, before asynchronous object removal. This can delete a multi-document conversation even if other selected files survive. Clients should confirm this in the UI. An already-running provider call may finish externally, but deleted or stale conversation state cannot accept its result. Backups and external provider retention remain governed separately.

Mental-health chat remains a separate product flow. Its provider context now reads only the latest twelve chronological messages from the repository and counts the full history separately; the response's total remains correct. Existing endpoints and stored transcripts are retained.

## Deployment and verification

For new local databases Hibernate development schema update creates the workspace tables. Existing installations should back up, review and apply `migrations/002_document_workspace.sql` on a restored staging database before deployment or `HIBERNATE_DDL_AUTO=validate`. No existing patient rows need to be rewritten. The migration preserves legacy documents and nullable metadata. An existing deployment's clinical permissions, provider terms, secrets and production release requirements remain in the security/production documents.

`tests/document_workspace_smoke.py` exercises the new HTTP workflow using synthetic content, a real local embedding model, PostgreSQL, Redis, S3-compatible storage and the test-only `tests/fixture_llm.py`. The fixture may be launched on a custom loopback port through `MEDIRAG_FIXTURE_PORT`. The workspace smoke script uses environment variables `MEDIRAG_TEST_BASE`, `MEDIRAG_TEST_DIAGNOSTIC`, and `MEDIRAG_TEST_DB_CONTAINER` which must point to a disposable test stack. It exercises the gateway and uses direct downstream requests for explicit concurrency and rate-limit-independent regression checks. Never point either smoke script at live databases or a real provider. The existing `tests/smoke_test.py` verifies the original full application's flows. The Java component tests cover hash, retry limits, ownership, fencing, ranking, citation rejection, document pages/tables, no-evidence and provider fallback, and bounded mental-health context. See `FEATURE_VERIFICATION.md` for executed outcomes.

## Multimodal upgrade

For new uploads, the document workspace supports native text, scanned PDFs, photos and selected images. Generation is separated from ingestion. See [multimodal architecture and API](MULTIMODAL_RAG.md) for the updated receipt, source types, visual route, quotas and migration.
