# Deployment and migration

## Status

This checkout is a hardened development/release candidate. Use synthetic data until all gates in [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md) are closed. Do not expose it publicly through the defaults.

## New local environment

Install Docker with Compose, Java 21, Maven and Python 3.11. Copy `.env.example` to `.env` only if it does not already exist. Generate independent 32-byte random JWT, PostgreSQL and Redis secrets, and an S3 access identity/secret. Preserve permissions and do not commit `.env`. The provider key is optional and absence causes AI generation to abstain or become unavailable. Configure a local test SMTP server when using synthetic fixtures; do not send real emails. Real SMTP and provider credentials require approved processing terms.

```sh
# For a new, isolated development project after filling in .env:
docker compose -p medirag-dev config --quiet
docker compose -p medirag-dev up -d --build
docker compose -p medirag-dev ps
curl -f http://127.0.0.1:8080/api/auth/health
```

Only gateway 8080 and local S3 ports 9000/9001 are published to loopback. App containers use non-root users. Production should terminate TLS at a reviewed proxy, configure trusted host/origin policy and expose only the application endpoint. Replace development object links with TLS public S3 URLs using the signed external endpoint configuration. MinIO SDK is retained. Because the upstream MinIO community image is no longer published, new development Compose uses the verified RustFS S3 image (1.0.7) and its own `rustfs_data` volume. Existing MinIO data is not converted; use the overlay below. See [MinIO source distribution notice](https://github.com/minio/minio) and [RustFS deployment](https://docs.rustfs.com/en/installation/container/docker).

## Existing repository / data

Do not start a fresh RustFS stack against an existing deployment until a plan for its S3 data has been approved. `compose.existing-minio.yml` preserves the original `minio_data` volume and requires a vetted MinIO-compatible image. Identify the original project and volume names, confirm credentials match existing stored state, and back up data before changing images or schemas. An example with the original project name and reviewed `.env`:

```sh
docker compose -f docker-compose.yml -f compose.existing-minio.yml config --quiet
```

A change to the environment variable does not rotate an existing PostgreSQL password or S3 root account. Rotate historical JWT and storage/database credentials in a separately authorized maintenance window with coordinated restarts and rollback. All older JWTs must reauthenticate with a new session ID. Inspect users with privileged roles and confirm their authorization before release. Promote verified accounts through a restricted DBA/identity administration workflow rather than making ADMIN/DOCTOR selectable in public registration.

The init SQL is only executed for a new PostgreSQL volume. For existing data, back up, restore into staging, review [migration 001](../migrations/001_hardening.sql) and execute it against the restored database first. It adds provenance/analysis/citation fields, enables new statuses and changes the old booking-slot uniqueness constraint to permit rebooking. Confirm constraints and application compatibility. It does not migrate storage, rotate credentials or delete patient records. After initial schema reconciliation, configure `HIBERNATE_DDL_AUTO=validate`; use an approved migration principal then separate least-privilege schema-specific app principals. Clean Compose still uses Hibernate update for empty developer databases. Full production migration baseline and role provisioning remain a release gate.

## Document workspace migration

The later product iteration adds `migrations/002_document_workspace.sql`. Apply it after migration 001 on a restored database first, before rolling out the workspace APIs. It adds nullable scan fingerprints/claim metadata and conversation tables and indexes. It does not backfill old document hashes or modify existing private object contents. See [document workspace](DOCUMENT_WORKSPACE.md) for feature behavior and limits.

## Testing

Java: run `mvn -B verify` in each module. The auth context integration test needs a disposable PostgreSQL auth schema and Redis connectivity, environment values as in CI. Python: `python -m unittest -v test_api` with `embedding-service/requirements.txt` installed. The local synthetic integration harness `tests/smoke_test.py` is deliberately restricted to loopback and a test-only named DB container. `tests/fixture_llm.py` is an isolated test fixture. It is excluded from application Docker contexts. The test harness can use separate host ports and Synthetic DB roles, and must never run against a production database. See `docs/RAG_EVALUATION.md` for the actual test results.

## Release and rollback

CI builds and tests Java, tests the Python contract and scans manifests/source. Require passing tests, resolved or formally accepted findings, image provenance review, SBOM and container scan before promotion. Prefer immutable image digests, staged migration and controlled rollout. Keep the preceding images and a tested restore point for PostgreSQL and S3. Roll back by deploying the prior compatible code/config only after proving schema compatibility on staging; if incompatible, restore the isolated backup and reconcile any post-backup writes. Never roll back to exposed secrets or privileged self-registration. Monitor health, HTTP errors, queue ages and provider usage during rollout. No external deployment or live credential rotation was performed during this work.
