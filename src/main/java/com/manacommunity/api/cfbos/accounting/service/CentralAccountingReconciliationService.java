package com.manacommunity.api.cfbos.accounting.service;

import com.manacommunity.api.cfbos.accounting.dto.FinancialPostingCommand;
import com.manacommunity.api.cfbos.accounting.dto.FinancialPostingCommand.PostingType;
import com.manacommunity.api.cfbos.accounting.entity.JournalEntry;
import com.manacommunity.api.cfbos.accounting.enums.JournalEntryStatus;
import com.manacommunity.api.cfbos.accounting.engine.CanonicalLedgerPostingService;
import com.manacommunity.api.cfbos.accounting.repository.JournalEntryRepository;
import com.manacommunity.api.cfbos.shared.enums.SourceModule;
import com.manacommunity.api.finance.entity.GeneralLedgerEntry;
import com.manacommunity.api.finance.repository.GeneralLedgerEntryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class CentralAccountingReconciliationService {

    private final JournalEntryRepository journalEntryRepository;
    private final GeneralLedgerEntryRepository legacyGlRepo;
    private final CanonicalLedgerPostingService canonicalPostingService;
    private final LedgerBackfillService ledgerBackfillService;
    private final CfbosChartOfAccountsInitializer initializer;
    private final ObjectProvider<JdbcTemplate> jdbcTemplateProvider;

    public record LedgerIntegritySummary(
            int totalPostedEntries,
            BigDecimal totalDebits,
            BigDecimal totalCredits,
            BigDecimal debitCreditVariance,
            int unbalancedEntryCount,
            int missingSourceReferenceCount,
            int duplicateSourceReferenceCount,
            boolean balanced
    ) {}

    public record ModuleReconciliationLine(
            String moduleKey,
            String label,
            int sourceRecords,
            BigDecimal sourceAmount,
            int canonicalEntriesMatched,
            BigDecimal canonicalAmountMatched,
            int unpostedRecords,
            BigDecimal unpostedAmount,
            int issueCount,
            String status,
            List<String> sampleIssues
    ) {}

    public record ReconciliationReport(
            Long communityId,
            LocalDate generatedAt,
            String overallStatus,
            LedgerIntegritySummary ledgerIntegrity,
            List<ModuleReconciliationLine> modules,
            int totalUnpostedRecords,
            int totalIssues
    ) {}

    public record ReconcileActionResult(
            Long communityId,
            int entriesPosted,
            int skippedOrFailed,
            ReconciliationReport reportAfter
    ) {}

    @Transactional(readOnly = true)
    public ReconciliationReport generateReconciliationReport(Long communityId) {
        if (communityId == null) {
            throw new IllegalArgumentException("communityId is required");
        }
        List<JournalEntry> journalEntries = nonNullList(
                journalEntryRepository.findByFiscalYearCommunityIdOrderByEntryDateDesc(communityId));

        Map<String, JournalEntry> canonicalIndex = new LinkedHashMap<>();
        LedgerIntegritySummary integrity = evaluateLedgerIntegrity(journalEntries, canonicalIndex);

        List<ModuleReconciliationLine> modules = new ArrayList<>();
        modules.add(reconcileGeneralLedger(communityId, canonicalIndex));
        modules.add(reconcileTableModule(communityId, "MAINTENANCE_INVOICE", "Legacy Maintenance Invoices",
                "SELECT id, total_amount FROM invoice WHERE community_id = ?",
                SourceModule.BILLING, "MAINTENANCE_INVOICE_ISSUED", canonicalIndex));
        modules.add(reconcileTableModule(communityId, "PAYMENT_ORDER", "Unified Payment Orders",
                "SELECT id, amount FROM payment_order WHERE community_id = ? AND status = 'PAID'",
                SourceModule.PAYMENT, "PAYMENT_ORDER_CAPTURED", canonicalIndex));

        int totalUnposted = modules.stream().mapToInt(ModuleReconciliationLine::unpostedRecords).sum();
        int totalIssues = modules.stream().mapToInt(ModuleReconciliationLine::issueCount).sum()
                + integrity.unbalancedEntryCount()
                + integrity.missingSourceReferenceCount()
                + integrity.duplicateSourceReferenceCount();

        String overallStatus = (totalIssues > 0 || !integrity.balanced())
                ? "DISCREPANCY"
                : (totalUnposted > 0 ? "UNPOSTED_PENDING" : "RECONCILED");

        return new ReconciliationReport(
                communityId, LocalDate.now(), overallStatus, integrity, modules, totalUnposted, totalIssues);
    }

    @Transactional
    public ReconcileActionResult reconcileCommunity(Long communityId) {
        if (communityId == null) {
            throw new IllegalArgumentException("communityId is required");
        }
        initializer.ensureInitialized(communityId);
        LedgerBackfillService.BackfillResult glBackfill = ledgerBackfillService.backfillCommunityLegacyEntries(communityId);
        int posted = glBackfill.posted();
        int skipped = glBackfill.skipped();

        Map<String, JournalEntry> idx = new LinkedHashMap<>();
        for (JournalEntry je : nonNullList(journalEntryRepository.findByFiscalYearCommunityIdOrderByEntryDateDesc(communityId))) {
            if (je.getSourceModule() != null && je.getSourceDocumentType() != null && je.getSourceDocumentId() != null) {
                idx.putIfAbsent(key(je.getSourceModule(), je.getSourceDocumentType(), je.getSourceDocumentId()), je);
            }
        }

        JdbcTemplate jdbc = jdbcTemplateProvider.getIfAvailable();
        if (jdbc != null) {
            try {
                List<Map<String, Object>> invRows = jdbc.queryForList(
                        "SELECT id, total_amount, generated_at, invoice_number FROM invoice WHERE community_id = ?",
                        communityId);
                for (Map<String, Object> row : invRows) {
                    Long id = toLong(row.get("id"));
                    BigDecimal amt = toDecimal(row.get("total_amount"));
                    if (id == null || amt.signum() <= 0 || idx.containsKey(key(SourceModule.BILLING, "MAINTENANCE_INVOICE_ISSUED", id))) {
                        continue;
                    }
                    LocalDate dt = row.get("generated_at") instanceof Date d ? d.toLocalDate() : LocalDate.now();
                    String num = row.get("invoice_number") != null ? String.valueOf(row.get("invoice_number")) : ("INV-" + id);
                    canonicalPostingService.postOrSkipIfUninitialized(FinancialPostingCommand.builder()
                            .communityId(communityId)
                            .sourceModule(SourceModule.BILLING)
                            .sourceDocumentType("MAINTENANCE_INVOICE_ISSUED")
                            .sourceDocumentId(id)
                            .postingType(PostingType.RECEIVABLE_INVOICE_ISSUED)
                            .baseAmount(amt)
                            .entryDate(dt)
                            .narration("Maintenance invoice: " + num)
                            .build());
                    posted++;
                }
            } catch (DataAccessException ignored) {
                // External table absent in isolated environment
            }
        }

        return new ReconcileActionResult(communityId, posted, skipped, generateReconciliationReport(communityId));
    }

    private LedgerIntegritySummary evaluateLedgerIntegrity(
            List<JournalEntry> entries, Map<String, JournalEntry> canonicalIndex) {
        BigDecimal totalDr = BigDecimal.ZERO;
        BigDecimal totalCr = BigDecimal.ZERO;
        int unbalanced = 0;
        int missingRef = 0;
        int duplicateRef = 0;
        int postedCount = 0;

        for (JournalEntry je : entries) {
            if (je.getStatus() == JournalEntryStatus.DRAFT) continue;
            postedCount++;
            BigDecimal dr = nz(je.getTotalDebit());
            BigDecimal cr = nz(je.getTotalCredit());
            totalDr = totalDr.add(dr);
            totalCr = totalCr.add(cr);
            if (dr.compareTo(cr) != 0) unbalanced++;
            if (je.getSourceModule() == null || je.getSourceDocumentType() == null || je.getSourceDocumentId() == null) {
                missingRef++;
            } else {
                String k = key(je.getSourceModule(), je.getSourceDocumentType(), je.getSourceDocumentId());
                if (canonicalIndex.containsKey(k)) {
                    duplicateRef++;
                } else {
                    canonicalIndex.put(k, je);
                }
            }
        }
        BigDecimal variance = totalDr.subtract(totalCr).abs();
        boolean balanced = variance.compareTo(BigDecimal.ZERO) == 0 && unbalanced == 0;
        return new LedgerIntegritySummary(postedCount, totalDr, totalCr, variance, unbalanced, missingRef, duplicateRef, balanced);
    }

    private ModuleReconciliationLine reconcileGeneralLedger(Long communityId, Map<String, JournalEntry> canonicalIndex) {
        List<GeneralLedgerEntry> rows = nonNullList(legacyGlRepo.findByCommunityIdOrderByEntryDateDesc(communityId));
        Map<String, List<GeneralLedgerEntry>> grouped = new LinkedHashMap<>();
        for (GeneralLedgerEntry row : rows) {
            String refType = row.getReferenceType() != null ? row.getReferenceType() : "GENERAL";
            String refId = row.getReferenceId() != null ? row.getReferenceId() : String.valueOf(row.getId());
            grouped.computeIfAbsent(refType + "::" + refId, k -> new ArrayList<>()).add(row);
        }

        BigDecimal sourceAmt = BigDecimal.ZERO;
        BigDecimal matchedAmt = BigDecimal.ZERO;
        BigDecimal unpostedAmt = BigDecimal.ZERO;
        int matched = 0;
        int unposted = 0;
        for (Map.Entry<String, List<GeneralLedgerEntry>> e : grouped.entrySet()) {
            BigDecimal dr = e.getValue().stream().map(r -> nz(r.getDebit())).reduce(BigDecimal.ZERO, BigDecimal::add);
            sourceAmt = sourceAmt.add(dr);
            GeneralLedgerEntry first = e.getValue().get(0);
            String refType = first.getReferenceType() != null ? first.getReferenceType() : "GENERAL";
            String docType = ("LEGACY_GL_" + refType);
            if (docType.length() > 50) docType = docType.substring(0, 50);
            long docId = LedgerBackfillService.deterministicPositiveId(e.getKey());
            SourceModule module = LedgerBackfillService.mapLegacyModule(refType);
            if (canonicalIndex.containsKey(key(module, docType, docId))) {
                matched++;
                matchedAmt = matchedAmt.add(dr);
            } else {
                unposted++;
                unpostedAmt = unpostedAmt.add(dr);
            }
        }
        String status = unposted > 0 ? "UNPOSTED_PENDING" : "RECONCILED";
        return new ModuleReconciliationLine("GENERAL_LEDGER", "Society General Ledger",
                grouped.size(), sourceAmt, matched, matchedAmt, unposted, unpostedAmt, 0, status, List.of());
    }

    private ModuleReconciliationLine reconcileTableModule(
            Long communityId, String keyName, String label, String sql,
            SourceModule module, String docType, Map<String, JournalEntry> canonicalIndex) {
        JdbcTemplate jdbc = jdbcTemplateProvider.getIfAvailable();
        if (jdbc == null) {
            return new ModuleReconciliationLine(keyName, label, 0, BigDecimal.ZERO, 0, BigDecimal.ZERO, 0, BigDecimal.ZERO, 0, "RECONCILED", List.of());
        }
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(sql, communityId);
            BigDecimal sourceAmt = BigDecimal.ZERO;
            BigDecimal matchedAmt = BigDecimal.ZERO;
            BigDecimal unpostedAmt = BigDecimal.ZERO;
            int matched = 0;
            int unposted = 0;
            for (Map<String, Object> row : rows) {
                Long id = toLong(row.get("id"));
                BigDecimal amt = toDecimal(row.getOrDefault("total_amount", row.get("amount")));
                sourceAmt = sourceAmt.add(amt);
                if (id != null && canonicalIndex.containsKey(key(module, docType, id))) {
                    matched++;
                    matchedAmt = matchedAmt.add(amt);
                } else {
                    unposted++;
                    unpostedAmt = unpostedAmt.add(amt);
                }
            }
            return new ModuleReconciliationLine(keyName, label, rows.size(), sourceAmt, matched, matchedAmt,
                    unposted, unpostedAmt, 0, unposted > 0 ? "UNPOSTED_PENDING" : "RECONCILED", List.of());
        } catch (DataAccessException ex) {
            return new ModuleReconciliationLine(keyName, label, 0, BigDecimal.ZERO, 0, BigDecimal.ZERO, 0, BigDecimal.ZERO, 0, "RECONCILED", List.of());
        }
    }

    private static String key(SourceModule mod, String docType, Long id) {
        return mod.name() + "::" + docType + "::" + id;
    }

    private static <T> List<T> nonNullList(List<T> in) {
        return in == null ? List.of() : in;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v != null ? v : BigDecimal.ZERO;
    }

    private static Long toLong(Object v) {
        return v instanceof Number n ? n.longValue() : null;
    }

    private static BigDecimal toDecimal(Object v) {
        if (v instanceof BigDecimal b) return b;
        if (v instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        return BigDecimal.ZERO;
    }
}
