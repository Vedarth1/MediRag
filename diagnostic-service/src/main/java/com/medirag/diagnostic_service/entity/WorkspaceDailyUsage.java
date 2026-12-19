package com.medirag.diagnostic_service.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name="workspace_daily_usage", schema="diagnostic")
@Getter @Setter @NoArgsConstructor
public class WorkspaceDailyUsage {
    @Id @Column(length=48)
    private String id;
    private int documentUploads;
    private int imageUploads;
    private int ocrJobs;
    private int textRequests;
    private int visionRequests;
    private long reservedUnits;
    private Long reportedTokens;
    private Integer usageReports;
}
