package com.medirag.diagnostic_service.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;

/** Serializes workspace mutations for the same patient in the current PostgreSQL transaction. */
@Component
@RequiredArgsConstructor
public class WorkspaceAdmission {
    private final JdbcTemplate jdbc;

    public void lock(Long patientId) {
        // A namespaced advisory key; transaction completion releases it even on rollback.
        jdbc.query("select pg_advisory_xact_lock(hashtextextended('medirag-workspace:' || cast(? as text), 0))",
                rs -> null, patientId);
    }
}
