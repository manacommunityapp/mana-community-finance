package com.manacommunity.api.finance.compliance.dto;

import lombok.Data;

@Data
public class GenerateReportRequest {
    private Long communityId;
    private String reportType;
    private String period;
    private String fromDate;
    private String toDate;
}
