package com.medirag.diagnostic_service.service;

import com.medirag.diagnostic_service.entity.WorkspaceDailyUsage;
import com.medirag.diagnostic_service.repository.WorkspaceDailyUsageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZoneOffset;

/** Reservations are committed under the existing per-owner PostgreSQL advisory lock. */
@Service
@RequiredArgsConstructor
public class WorkspaceQuota {
    private final WorkspaceDailyUsageRepository repository;
    @Value("${workspace.daily-documents:25}") private int documents;
    @Value("${workspace.daily-images:15}") private int images;
    @Value("${workspace.daily-ocr-jobs:20}") private int ocr;
    @Value("${workspace.daily-text:100}") private int text;
    @Value("${workspace.daily-vision:15}") private int vision;
    @Value("${workspace.daily-reserved-units:2000000}") private long units;
    @Value("${workspace.daily-provider-tokens:2000000}") private long providerTokenLimit;

    public record Usage(int documentUploads,int documentLimit,int imageUploads,int imageLimit,int ocrJobs,int ocrLimit,
                        int textRequests,int textLimit,int visionRequests,int visionLimit,long reservedUnits,
                        long reservedUnitLimit,long reportedTokens,long providerTokenLimit,int usageReports,long storageBytes,long storageLimitBytes,String dayUtc) {}

    private WorkspaceDailyUsage row(long owner) {
        String id=owner+":"+LocalDate.now(ZoneOffset.UTC);
        return repository.findById(id).orElseGet(()->{
            WorkspaceDailyUsage usage=new WorkspaceDailyUsage(); usage.setId(id); return usage;
        });
    }

    public Usage usage(long owner,long storage,long storageLimit) {
        var u=row(owner);
        return new Usage(u.getDocumentUploads(),documents,u.getImageUploads(),images,u.getOcrJobs(),ocr,
                u.getTextRequests(),text,u.getVisionRequests(),vision,u.getReservedUnits(),units,reported(u),providerTokenLimit,u.getUsageReports()==null?0:u.getUsageReports(),
                storage,storageLimit,LocalDate.now(ZoneOffset.UTC).toString());
    }

    public void upload(long owner,boolean image,boolean needsOcr) {
        var u=row(owner);
        if(image) { check(u.getImageUploads()<images); u.setImageUploads(u.getImageUploads()+1); }
        else { check(u.getDocumentUploads()<documents); u.setDocumentUploads(u.getDocumentUploads()+1); }
        if(needsOcr) reserveOcr(u);
        repository.save(u);
    }

    public void retry(long owner,boolean needsOcr) {
        if (!needsOcr) return;
        var u=row(owner); reserveOcr(u); repository.save(u);
    }

    private void reserveOcr(WorkspaceDailyUsage u) {
        check(u.getOcrJobs()<ocr); u.setOcrJobs(u.getOcrJobs()+1);
    }

    public void query(long owner,boolean visual) {
        var u=row(owner);
        // Conservative weighted admission units. These are not billed or provider-reported token counts.
        long reserve=visual ? 32000 : 16000;
        check(u.getReservedUnits() <= units-reserve && reported(u)<providerTokenLimit);
        if(visual) { check(u.getVisionRequests()<vision); u.setVisionRequests(u.getVisionRequests()+1); }
        else { check(u.getTextRequests()<text); u.setTextRequests(u.getTextRequests()+1); }
        u.setReservedUnits(u.getReservedUnits()+reserve);
        repository.save(u);
    }

    public void recordProviderUsage(long owner, long tokens) {
        var u = row(owner);
        long prior = reported(u);
        u.setReportedTokens(tokens > Long.MAX_VALUE-prior ? Long.MAX_VALUE : prior+tokens);
        u.setUsageReports(u.getUsageReports()==null ? 1 : u.getUsageReports()+1);
        repository.save(u);
    }

    private long reported(WorkspaceDailyUsage u) { return u.getReportedTokens()==null ? 0 : u.getReportedTokens(); }

    private void check(boolean allowed) {
        if(!allowed) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Daily workspace quota exhausted");
    }
}
