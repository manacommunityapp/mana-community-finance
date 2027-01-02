package com.manacommunity.api.finance.central.dto;

import lombok.*;

import java.math.BigDecimal;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class CentralFinanceSummaryResponse {
    private Long communityId;
    private BigDecimal totalCollected;
    private BigDecimal totalOutstanding;
    private BigDecimal totalExpenses;
    private BigDecimal totalEscrowHeld;
    private BigDecimal netPosition;
    private BigDecimal maintenanceTotalBilled;
    private BigDecimal maintenanceTotalCollected;
    private BigDecimal maintenanceTotalOutstanding;
    private BigDecimal maintenanceTotalOverdue;
    private long maintenancePendingInvoices;
    private long maintenanceOverdueInvoices;
    private BigDecimal sportsTotalCollected;
    private BigDecimal sportsEscrowHeld;
    private long sportsEscrowPendingCount;
    private BigDecimal eventsTotalCollected;
    private BigDecimal eventsEscrowHeld;
    private BigDecimal marketplaceTotalCollected;
    private BigDecimal resourceBookingTotalCollected;
    private BigDecimal societyApprovedExpenses;
    private long societyPendingApprovals;
    private BigDecimal financeInvoicesOutstanding;
    private long financeInvoiceCount;
    private BigDecimal manaFreshTotalCollected;
    private BigDecimal homeServicesTotalCollected;
    private BigDecimal moduleLedgerExpenses;
    private long ledgerPostedEntriesCount;
}
