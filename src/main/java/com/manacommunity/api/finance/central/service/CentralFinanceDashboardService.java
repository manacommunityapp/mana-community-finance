package com.manacommunity.api.finance.central.service;

import com.manacommunity.api.cfbos.accounting.engine.CanonicalLedgerPostingService;
import com.manacommunity.api.cfbos.accounting.enums.JournalEntryStatus;
import com.manacommunity.api.cfbos.accounting.repository.JournalEntryRepository;
import com.manacommunity.api.cfbos.dashboard.dto.CommunityFinanceSummaryResponse;
import com.manacommunity.api.cfbos.dashboard.service.CommunityFinanceDashboardService;
import com.manacommunity.api.cfbos.shared.enums.SourceModule;
import com.manacommunity.api.finance.central.dto.CentralFinanceSummaryResponse;
import com.manacommunity.api.finance.entity.SocietyExpense;
import com.manacommunity.api.finance.repository.FinanceInvoiceRepository;
import com.manacommunity.api.finance.repository.SocietyExpenseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class CentralFinanceDashboardService {

    private final CommunityFinanceDashboardService cfbosDashboardService;
    private final SocietyExpenseRepository societyExpenseRepository;
    private final FinanceInvoiceRepository financeInvoiceRepository;
    private final ObjectProvider<JdbcTemplate> jdbcTemplateProvider;

    @Autowired(required = false)
    private JournalEntryRepository journalEntryRepository;

    @Transactional(readOnly = true)
    public CentralFinanceSummaryResponse getSummary(Long communityId) {
        CommunityFinanceSummaryResponse cfbos = cfbosDashboardService.getSummary(communityId);

        Map<SourceModule, BigDecimal> ledgerIncome = loadLedgerGrouped(
                journalEntryRepository != null ? journalEntryRepository.sumPostedIncomeCreditsByCommunityGroupedByModule(communityId) : List.of());
        Map<SourceModule, BigDecimal> ledgerExpenses = loadLedgerGrouped(
                journalEntryRepository != null ? journalEntryRepository.sumPostedExpenseDebitsByCommunityGroupedByModule(communityId) : List.of());
        long ledgerPostedCount = journalEntryRepository != null
                ? journalEntryRepository.countByFiscalYearCommunityIdAndStatus(communityId, JournalEntryStatus.POSTED) : 0L;
        Map<SourceModule, BigDecimal> paymentOrdersByModule = loadPaymentOrdersByModule(communityId);

        BigDecimal sportsCollected = resolveModuleCollected(SourceModule.SPORTS, ledgerIncome, paymentOrdersByModule, queryTxcSum(communityId, "SPORTS"));
        BigDecimal sportsEscrow = queryTxcEscrow(communityId);
        long sportsEscrowCount = queryTxcEscrowCount(communityId);

        BigDecimal eventsCollected = resolveModuleCollected(SourceModule.EVENTS, ledgerIncome, paymentOrdersByModule, queryTxcSum(communityId, "EVENTS"));
        BigDecimal eventsEscrow = queryTxcDomainEscrow(communityId, "EVENTS");

        BigDecimal marketplaceCollected = resolveModuleCollected(SourceModule.MARKETPLACE, ledgerIncome, paymentOrdersByModule, queryTxcSum(communityId, "MARKETPLACE"));
        BigDecimal resourceBookingCollected = resolveModuleCollected(SourceModule.RESOURCE_BOOKING, ledgerIncome, paymentOrdersByModule, queryTxcSum(communityId, "RESOURCE_BOOKING"));
        BigDecimal manaFreshCollected = resolveModuleCollected(SourceModule.MANA_FRESH, ledgerIncome, paymentOrdersByModule, BigDecimal.ZERO);
        BigDecimal homeServicesCollected = resolveModuleCollected(SourceModule.HOME_SERVICES, ledgerIncome, paymentOrdersByModule, BigDecimal.ZERO);

        BigDecimal societyApproved = safeSum(societyExpenseRepository.sumAmountByCommunityIdAndStatus(communityId, SocietyExpense.ApprovalStatus.PAID));
        long societyPending = societyExpenseRepository.countByCommunityIdAndStatusIn(communityId,
                List.of(SocietyExpense.ApprovalStatus.PENDING_MAKER, SocietyExpense.ApprovalStatus.PENDING_CHECKER, SocietyExpense.ApprovalStatus.PENDING_APPROVER));

        BigDecimal financeOutstanding = safeSum(financeInvoiceRepository.sumOutstandingReceivables(communityId));
        long financeInvoiceCount = financeInvoiceRepository.count();

        BigDecimal maintenanceCollected = safeSum(cfbos.getTotalCollected());
        BigDecimal modulesCollected = sportsCollected.add(eventsCollected).add(marketplaceCollected)
                .add(resourceBookingCollected).add(manaFreshCollected).add(homeServicesCollected);
        BigDecimal totalCollected = maintenanceCollected.add(modulesCollected);

        BigDecimal maintenanceOutstanding = safeSum(cfbos.getTotalOutstanding());
        BigDecimal totalOutstanding = maintenanceOutstanding.add(financeOutstanding);
        BigDecimal cfbosExpenses = safeSum(cfbos.getTotalExpenses());
        BigDecimal moduleLedgerExpenses = ledgerExpenses.entrySet().stream()
                .filter(e -> e.getKey() != SourceModule.EXPENSE).map(Map.Entry::getValue).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalExpenses = cfbosExpenses.add(societyApproved).add(moduleLedgerExpenses);
        BigDecimal totalEscrowHeld = sportsEscrow.add(eventsEscrow);

        return CentralFinanceSummaryResponse.builder()
                .communityId(communityId)
                .totalCollected(scale2(totalCollected)).totalOutstanding(scale2(totalOutstanding))
                .totalExpenses(scale2(totalExpenses)).totalEscrowHeld(scale2(totalEscrowHeld))
                .netPosition(scale2(totalCollected.subtract(totalExpenses)))
                .maintenanceTotalBilled(scale2(safeSum(cfbos.getTotalBilled())))
                .maintenanceTotalCollected(scale2(maintenanceCollected))
                .maintenanceTotalOutstanding(scale2(maintenanceOutstanding))
                .maintenanceTotalOverdue(scale2(safeSum(cfbos.getTotalOverdue())))
                .maintenancePendingInvoices(cfbos.getPendingInvoices()).maintenanceOverdueInvoices(cfbos.getOverdueInvoices())
                .sportsTotalCollected(scale2(sportsCollected)).sportsEscrowHeld(scale2(sportsEscrow)).sportsEscrowPendingCount(sportsEscrowCount)
                .eventsTotalCollected(scale2(eventsCollected)).eventsEscrowHeld(scale2(eventsEscrow))
                .marketplaceTotalCollected(scale2(marketplaceCollected))
                .resourceBookingTotalCollected(scale2(resourceBookingCollected))
                .societyApprovedExpenses(scale2(societyApproved)).societyPendingApprovals(societyPending)
                .financeInvoicesOutstanding(scale2(financeOutstanding)).financeInvoiceCount(financeInvoiceCount)
                .manaFreshTotalCollected(scale2(manaFreshCollected)).homeServicesTotalCollected(scale2(homeServicesCollected))
                .moduleLedgerExpenses(scale2(moduleLedgerExpenses)).ledgerPostedEntriesCount(ledgerPostedCount)
                .build();
    }

    private BigDecimal resolveModuleCollected(SourceModule module, Map<SourceModule, BigDecimal> ledgerIncome,
                                              Map<SourceModule, BigDecimal> ordersByModule, BigDecimal txcCollected) {
        BigDecimal ledger = safeSum(ledgerIncome.get(module));
        if (ledger.signum() > 0) return ledger;
        return safeSum(ordersByModule.get(module)).max(safeSum(txcCollected));
    }

    private Map<SourceModule, BigDecimal> loadLedgerGrouped(List<Object[]> rows) {
        Map<SourceModule, BigDecimal> map = new EnumMap<>(SourceModule.class);
        if (rows == null) return map;
        for (Object[] row : rows) {
            if (row != null && row.length >= 2 && row[0] instanceof SourceModule module) {
                map.merge(module, safeSum((BigDecimal) row[1]), BigDecimal::add);
            }
        }
        return map;
    }

    private Map<SourceModule, BigDecimal> loadPaymentOrdersByModule(Long communityId) {
        Map<SourceModule, BigDecimal> map = new EnumMap<>(SourceModule.class);
        JdbcTemplate jdbc = jdbcTemplateProvider.getIfAvailable();
        if (jdbc == null) return map;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT reference_type, COALESCE(SUM(amount), 0) AS total FROM payment_order " +
                    "WHERE community_id = ? AND status = 'SUCCESS' GROUP BY reference_type", communityId);
            for (Map<String, Object> row : rows) {
                SourceModule mod = CanonicalLedgerPostingService.toSourceModule(String.valueOf(row.get("reference_type")));
                map.merge(mod, dec(row.get("total")), BigDecimal::add);
            }
        } catch (DataAccessException ignored) {}
        return map;
    }

    private BigDecimal queryTxcSum(Long communityId, String domain) {
        return queryDecimal("SELECT COALESCE(SUM(amount), 0) FROM transaction_intent WHERE community_id = ? AND domain = ? AND status IN ('CAPTURED','SETTLED')", communityId, domain);
    }

    private BigDecimal queryTxcEscrow(Long communityId) {
        return queryDecimal("SELECT COALESCE(SUM(amount), 0) FROM transaction_intent WHERE community_id = ? AND status = 'ESCROW_HELD'", communityId);
    }

    private long queryTxcEscrowCount(Long communityId) {
        JdbcTemplate jdbc = jdbcTemplateProvider.getIfAvailable();
        if (jdbc == null) return 0L;
        try {
            Long c = jdbc.queryForObject("SELECT COUNT(*) FROM transaction_intent WHERE community_id = ? AND status = 'ESCROW_HELD'", Long.class, communityId);
            return c != null ? c : 0L;
        } catch (DataAccessException ignored) { return 0L; }
    }

    private BigDecimal queryTxcDomainEscrow(Long communityId, String domain) {
        return queryDecimal("SELECT COALESCE(SUM(amount), 0) FROM transaction_intent WHERE community_id = ? AND domain = ? AND status = 'ESCROW_HELD'", communityId, domain);
    }

    private BigDecimal queryDecimal(String sql, Object... args) {
        JdbcTemplate jdbc = jdbcTemplateProvider.getIfAvailable();
        if (jdbc == null) return BigDecimal.ZERO;
        try {
            BigDecimal val = jdbc.queryForObject(sql, BigDecimal.class, args);
            return safeSum(val);
        } catch (DataAccessException ignored) { return BigDecimal.ZERO; }
    }

    private static BigDecimal dec(Object o) {
        if (o instanceof BigDecimal b) return b;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        return BigDecimal.ZERO;
    }

    private BigDecimal safeSum(BigDecimal value) { return value != null ? value : BigDecimal.ZERO; }
    private BigDecimal scale2(BigDecimal value) { return value.setScale(2, RoundingMode.HALF_UP); }
}
