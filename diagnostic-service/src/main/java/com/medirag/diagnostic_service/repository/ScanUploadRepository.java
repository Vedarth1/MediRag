package com.medirag.diagnostic_service.repository;

import com.medirag.diagnostic_service.entity.ScanUpload;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.time.LocalDateTime;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import java.util.Optional;

public interface ScanUploadRepository extends JpaRepository<ScanUpload, Long> {
    interface SummaryView extends com.medirag.diagnostic_service.dto.ScanMetadata {}

    String SUMMARY = """
        select s.id as id,s.fileName as fileName,s.scanType as scanType,s.status as status,s.uploadedAt as uploadedAt,
               s.contentType as contentType,s.fileSizeBytes as fileSizeBytes,s.pipeline as pipeline,
               s.analysisStartedAt as analysisStartedAt,s.analysisAttempts as analysisAttempts,s.failureCode as failureCode,
               s.indexedChunks as indexedChunks,s.extractionState as extractionState,s.pageManifest as pageManifest
        from ScanUpload s
        """;

    @Query(SUMMARY + " where s.patientId = :owner order by s.uploadedAt desc,s.id desc")
    List<SummaryView> findOwnedSummaryList(@Param("owner") Long owner,Pageable page);

    @Query(value=SUMMARY+" where s.patientId = :owner",countQuery="select count(s) from ScanUpload s where s.patientId = :owner")
    Page<SummaryView> findOwnedSummaries(@Param("owner") Long owner,Pageable page);

    @Query(value=SUMMARY+" where s.patientId = :owner and s.status = :status",countQuery="select count(s) from ScanUpload s where s.patientId = :owner and s.status = :status")
    Page<SummaryView> findOwnedSummariesByStatus(@Param("owner") Long owner,@Param("status") ScanUpload.ScanStatus status,Pageable page);

    @Query(SUMMARY+" where s.id = :id and s.patientId = :owner")
    Optional<SummaryView> findOwnedSummary(@Param("id") Long id,@Param("owner") Long owner);
    Optional<ScanUpload> findByIdAndPatientId(Long id, Long patientId);
    Optional<ScanUpload> findByPatientIdAndContentSha256AndScanType(Long patientId, String contentSha256, ScanUpload.ScanType scanType);
    long countByPatientIdAndStatusIn(Long patientId, List<ScanUpload.ScanStatus> statuses);
    List<ScanUpload> findByPatientIdAndIdIn(Long patientId, List<Long> ids);

    @Query("select coalesce(sum(s.fileSizeBytes),0) from ScanUpload s where s.patientId=:owner")
    Long totalStorage(@Param("owner") Long owner);

    @Query("""
        select s from ScanUpload s where s.status = :pending and
        (select count(a.id) from ScanUpload a where a.patientId = s.patientId and a.status = :active) < :perOwner
        order by s.uploadedAt,s.id
        """)
    List<ScanUpload> findClaimable(@Param("pending") ScanUpload.ScanStatus pending,
            @Param("active") ScanUpload.ScanStatus active,@Param("perOwner") int perOwner,Pageable page);

    @Query("select s from ScanUpload s where s.status = :status and (s.deletionRetryAt is null or s.deletionRetryAt <= :now) order by s.uploadedAt,s.id")
    List<ScanUpload> findDueDeletes(@Param("status") ScanUpload.ScanStatus status,@Param("now") LocalDateTime now,Pageable page);

    @Modifying
    @Query("""
        update ScanUpload s set s.status = :active, s.analysisStartedAt = :started,
            s.analysisToken = :token, s.analysisAttempts = coalesce(s.analysisAttempts, 0) + 1,
            s.failureCode = null
        where s.id = :id and s.status = :pending and coalesce(s.analysisAttempts, 0) < :maxAttempts
        """)
    int claim(@Param("id") Long id, @Param("pending") ScanUpload.ScanStatus pending,
              @Param("active") ScanUpload.ScanStatus active, @Param("started") LocalDateTime started,
              @Param("token") String token, @Param("maxAttempts") int maxAttempts);

    @Modifying
    @Query("update ScanUpload s set s.status = :failed, s.failureCode = :code, s.analysisToken = null where s.id = :id and s.status = :active and s.analysisToken = :token")
    int failClaim(@Param("id") Long id, @Param("active") ScanUpload.ScanStatus active,
                  @Param("failed") ScanUpload.ScanStatus failed, @Param("token") String token, @Param("code") String code);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from ScanUpload s where s.id = :id")
    Optional<ScanUpload> lockById(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from ScanUpload s where s.id = :id and s.patientId = :owner")
    Optional<ScanUpload> lockOwned(@Param("id") Long id, @Param("owner") Long owner);

    @Modifying
    @Query("update ScanUpload s set s.status = :failed, s.failureCode = 'LEASE_EXPIRED', s.analysisToken = null where s.status = :active and (s.analysisStartedAt is null or s.analysisStartedAt < :cutoff)")
    int failStale(@Param("active") ScanUpload.ScanStatus active, @Param("failed") ScanUpload.ScanStatus failed,
                  @Param("cutoff") LocalDateTime cutoff);
}