-- Review and execute only after backup and validation on a restored staging database.
-- New empty environments use init-db.sql plus Hibernate bootstrap.
BEGIN;
ALTER TABLE IF EXISTS diagnostic.knowledge_chunks ADD COLUMN IF NOT EXISTS source_url varchar(2048);
ALTER TABLE IF EXISTS diagnostic.scan_uploads ADD COLUMN IF NOT EXISTS analysis_started_at timestamp;
ALTER TABLE IF EXISTS diagnostic.findings ADD COLUMN IF NOT EXISTS source_chunk_id bigint,
    ADD COLUMN IF NOT EXISTS source_title varchar(255), ADD COLUMN IF NOT EXISTS source_url varchar(2048),
    ADD COLUMN IF NOT EXISTS evidence_excerpt text;
-- Remove only the prior single-column unique constraint for appointment.slot_id.
-- Existing canceled appointments are preserved. The application locks the slot row for all mutations.
DO $$ DECLARE item record;
BEGIN
    FOR item IN SELECT c.conname FROM pg_constraint c
      JOIN pg_attribute a ON a.attrelid=c.conrelid AND a.attname='slot_id'
      WHERE c.conrelid='appointment.appointments'::regclass AND c.contype='u'
        AND c.conkey = ARRAY[a.attnum]::smallint[]
    LOOP EXECUTE format('ALTER TABLE appointment.appointments DROP CONSTRAINT %I',item.conname); END LOOP;
END $$;
-- Existing Hibernate check constraints differ by version; replace only status checks that reference scan status.
DO $$ DECLARE item record;
BEGIN
    FOR item IN SELECT c.conname FROM pg_constraint c JOIN pg_attribute a
      ON a.attrelid=c.conrelid AND a.attname='status'
      WHERE c.conrelid='diagnostic.scan_uploads'::regclass AND c.contype='c' AND a.attnum=ANY(c.conkey)
    LOOP EXECUTE format('ALTER TABLE diagnostic.scan_uploads DROP CONSTRAINT %I',item.conname); END LOOP;
END $$;
ALTER TABLE diagnostic.scan_uploads ADD CONSTRAINT scan_status_hardening_check
    CHECK (status IN ('UPLOADED','ANALYSING','COMPLETED','FAILED','DELETE_PENDING'));
CREATE UNIQUE INDEX IF NOT EXISTS appointment_one_active_slot_idx ON appointment.appointments(slot_id) WHERE status='CONFIRMED';
CREATE INDEX IF NOT EXISTS idx_scan_patient_uploaded ON diagnostic.scan_uploads(patient_id,uploaded_at);
CREATE INDEX IF NOT EXISTS idx_scan_status_uploaded ON diagnostic.scan_uploads(status,uploaded_at);
COMMIT;
-- On a busy database create concurrently outside a transaction; analyze and measure before dropping the former IVFFlat index.
CREATE INDEX CONCURRENTLY IF NOT EXISTS knowledge_chunks_embedding_hnsw_idx
    ON diagnostic.knowledge_chunks USING hnsw (embedding vector_cosine_ops);
