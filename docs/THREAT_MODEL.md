# MediRAG threat model

## Scope and assets

Threat actors include unauthenticated callers, malicious or compromised patients, unauthorized doctors/admins, compromised dependencies, malicious reference documents, and a compromised external AI or storage provider. Assets include credentials, active sessions, patient identity, appointments, mental-health conversations, profiles, images/reports, reference corpus, database and object-store backups, provider budget and audit records.

| Trust boundary | Threat / abuse case | Control | Residual risk |
|---|---|---|---|
| Client → gateway | Token forgery, spoofed headers, credential guessing, CORS abuse | Required runtime secret, signature/session validation, header stripping, method allowlist, rate limiter, account attempt limit | TLS and distributed abuse monitoring required. |
| Gateway → service | Direct access or bypass of public path restrictions | Downstream authentication, explicit role rules, internal-only ports | East-west TLS and least-privilege network policies pending. |
| Service → DB/Redis | IDOR, SQL injection, session theft, schema crossover | Signed identity ownership, parameterized JPA/native queries, Redis password, session IDs | Shared DB principal and Redis principal still broad. |
| Upload → parser/storage | Malformed files, path injection, parser DoS, object enumeration | Type signatures, size/text/page limits, opaque keys, private buckets, owner checks | MIME signatures are preliminary, malware scan and sandboxed parsers required. |
| Admin → knowledge store | Unauthorized poisoning, fabricated sources, accidental PHI | ADMIN route, metadata/provenance, bounded input, legacy exclusion | Admin can submit false or private reference content. Require human review and approved source registry. |
| Patient/ref data → model | Prompt injection, hallucination, unsupported claim | Message separation, fixed system guardrails, real retrieved IDs/exact quote validation, abstention, no agents | Exact quote matching checks provenance only. Clinical entailment and jailbreak evaluation remain. |
| Model provider → output | Untrusted text or oversized response, leakage | Bounded tokens and JSON validation, generic error output, no model tool access | Frontends must render model content as text; provider processing agreement and retention controls needed. |
| Worker → object store/DB | Duplicate work, inconsistent partial failure, stale jobs | Atomic claim, separate completion transaction, retryable owner deletion, rollback cleanup attempt | Orphan reconciliation and more robust lease/recovery needed. |
| Operator → infrastructure | Supply-chain compromise, exposed secrets, insecure deployment | Gitleaks, OSV, pinned infrastructure digests, non-root app images, CI scanner | Historical leaks need rotation; package advisories and container scan remain blockers. |

Apply STRIDE at each boundary: spoofing and privilege escalation are addressed by auth and role enforcement, tampering by validation and conditional state transitions, repudiation by correlation and structured events, disclosure by owner checks and log redaction, and denial of service by limits and job separation. The corpus contents, input and output are untrusted. Private provider calls may legally and operationally constitute disclosure of health information.

## Review gates

Operator must approve the deployment jurisdiction, permitted sensitive-data processing, retention, administrator onboarding, clinical role/claims, incident escalation, recovery time/point targets and provider terms before release. Require an independent security assessment and clinical content review.

References: [OWASP API risks](https://api-security.owasp.org/editions/2023/en/0x11-t10/), [OWASP LLM risks](https://genai.owasp.org/llmrisk/llm01-prompt-injection/), [vector/embedding risks](https://genai.owasp.org/llmrisk/llm082025-vector-and-embedding-weaknesses/).
