package com.manacommunity.api.finance.compliance.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.manacommunity.api.finance.compliance.dto.GenerateReportRequest;
import com.manacommunity.api.finance.compliance.dto.ReportData;
import com.manacommunity.api.finance.compliance.dto.UpsertConfigRequest;
import com.manacommunity.api.finance.compliance.entity.ComplianceReportConfig;
import com.manacommunity.api.finance.compliance.entity.GeneratedReport;
import com.manacommunity.api.finance.compliance.repository.ComplianceReportConfigRepository;
import com.manacommunity.api.finance.compliance.repository.GeneratedReportRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class ComplianceReportService {

    private final ComplianceReportConfigRepository configRepo;
    private final GeneratedReportRepository reportRepo;
    private final EntityManager em;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public ReportData generateAgmFinancialSummary(Long communityId, String period) {
        List<Map<String, Object>> rowMaps = List.of();
        try {
            List<?> rows = em.createNativeQuery("""
                SELECT entity_type, action, COUNT(*) AS count,
                       COALESCE(SUM((payload->>'amount')::numeric), 0) AS total
                FROM audit_journal
                WHERE community_id = :cid AND category = 'FINANCIAL'
                  AND created_at >= :start AND created_at < :end
                GROUP BY entity_type, action ORDER BY entity_type, action
            """)
                    .setParameter("cid", communityId).setParameter("start", periodStart(period)).setParameter("end", periodEnd(period))
                    .getResultList();
            rowMaps = toMaps(rows, "entity_type", "action", "count", "total");
        } catch (Exception ignored) {}
        BigDecimal totalAmount = rowMaps.stream().map(r -> toBd(r.get("total"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new ReportData("AGM Financial Summary", period, rowMaps,
                Map.of("communityId", communityId, "period", period != null ? period : "", "totalAmount", totalAmount),
                totalAmount, rowMaps.size());
    }

    @Transactional(readOnly = true)
    public ReportData generateGstSummary(Long communityId, String monthYear) {
        List<Map<String, Object>> rowMaps = List.of();
        try {
            List<?> rows = em.createNativeQuery("""
                SELECT fi.customer_name, fi.doc_date, fi.grand_total,
                       CASE WHEN fi.grand_total > 7500 THEN fi.grand_total * 0.18 ELSE 0 END AS gst_amount
                FROM finance_invoice fi
                WHERE fi.community_id = :cid AND fi.created_at >= :start AND fi.created_at < :end AND fi.grand_total > 7500
                ORDER BY fi.doc_date
            """)
                    .setParameter("cid", communityId).setParameter("start", monthStart(monthYear)).setParameter("end", monthEnd(monthYear))
                    .getResultList();
            rowMaps = toMaps(rows, "customer_name", "doc_date", "total_amount", "gst_amount");
        } catch (Exception ignored) {}
        BigDecimal gstTotal = rowMaps.stream().map(r -> toBd(r.get("gst_amount"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new ReportData("GST Summary", monthYear, rowMaps,
                Map.of("gstTotal", gstTotal, "taxableUnits", rowMaps.size()), gstTotal, rowMaps.size());
    }

    @Transactional(readOnly = true)
    public ReportData generateTdsSummary(Long communityId, String quarterYear) {
        List<Map<String, Object>> rowMaps = List.of();
        try {
            List<?> rows = em.createNativeQuery("""
                SELECT tc.bank_name, tc.deposited_date, tc.total_tds_amount, tc.challan_number
                FROM tds_challan tc
                WHERE tc.community_id = :cid AND tc.created_at >= :start AND tc.created_at < :end
                ORDER BY tc.deposited_date
            """)
                    .setParameter("cid", communityId).setParameter("start", quarterStart(quarterYear)).setParameter("end", quarterEnd(quarterYear))
                    .getResultList();
            rowMaps = toMaps(rows, "bank_name", "deposited_date", "total_tds_amount", "challan_number");
        } catch (Exception ignored) {}
        BigDecimal tdsTotal = rowMaps.stream().map(r -> toBd(r.get("total_tds_amount"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new ReportData("TDS Summary", quarterYear, rowMaps,
                Map.of("tdsTotal", tdsTotal, "entries", rowMaps.size()), tdsTotal, rowMaps.size());
    }

    @Transactional(readOnly = true)
    public ReportData generateMaintenanceFundReport(Long communityId, String period) {
        BigDecimal totalCollections = BigDecimal.ZERO;
        BigDecimal totalExpenses = BigDecimal.ZERO;
        try {
            List<?> collections = em.createNativeQuery("""
                SELECT COALESCE(SUM((payload->>'amount')::numeric), 0)
                FROM audit_journal WHERE community_id = :cid AND category = 'FINANCIAL'
                  AND action LIKE 'COLLECTION%' AND created_at >= :start AND created_at < :end
            """).setParameter("cid", communityId).setParameter("start", periodStart(period)).setParameter("end", periodEnd(period)).getResultList();
            List<?> expenses = em.createNativeQuery("""
                SELECT COALESCE(SUM((payload->>'amount')::numeric), 0)
                FROM audit_journal WHERE community_id = :cid AND category = 'FINANCIAL'
                  AND action LIKE 'EXPENSE%' AND created_at >= :start AND created_at < :end
            """).setParameter("cid", communityId).setParameter("start", periodStart(period)).setParameter("end", periodEnd(period)).getResultList();
            if (!collections.isEmpty()) totalCollections = toBd(collections.get(0));
            if (!expenses.isEmpty()) totalExpenses = toBd(expenses.get(0));
        } catch (Exception ignored) {}
        BigDecimal closingBalance = totalCollections.subtract(totalExpenses);
        List<Map<String, Object>> rows = List.of(
                Map.of("line", "Total Collections", "amount", totalCollections),
                Map.of("line", "Total Expenses", "amount", totalExpenses),
                Map.of("line", "Closing Balance", "amount", closingBalance));
        return new ReportData("Maintenance Fund Report", period, rows,
                Map.of("collections", totalCollections, "expenses", totalExpenses, "balance", closingBalance),
                closingBalance, 3);
    }

    @Transactional(readOnly = true)
    public ReportData generateAuditExport(Long communityId, String fromDate, String toDate) {
        List<Map<String, Object>> rowMaps = List.of();
        try {
            List<?> rows = em.createNativeQuery("""
                SELECT audit_id, category, action, entity_type, entity_id, actor_id, actor_type, created_at
                FROM audit_journal
                WHERE community_id = :cid AND created_at >= CAST(:from AS timestamptz) AND created_at < CAST(:to AS timestamptz)
                ORDER BY created_at
            """).setParameter("cid", communityId).setParameter("from", fromDate).setParameter("to", toDate).getResultList();
            rowMaps = toMaps(rows, "audit_id", "category", "action", "entity_type", "entity_id", "actor_id", "actor_type", "created_at");
        } catch (Exception ignored) {}
        return new ReportData("Full Audit Export", fromDate + " to " + toDate, rowMaps,
                Map.of("communityId", communityId, "entries", rowMaps.size()), null, rowMaps.size());
    }

    @Scheduled(cron = "0 0 2 1 * *")
    public void generateScheduledReports() {
        String period = YearMonth.now().minusMonths(1).format(DateTimeFormatter.ofPattern("yyyy-MM"));
        for (ComplianceReportConfig cfg : configRepo.findByIsActiveTrue()) {
            try {
                ReportData data = switch (cfg.getReportType()) {
                    case "AGM_FINANCIAL" -> generateAgmFinancialSummary(cfg.getCommunityId(), period);
                    case "GST_SUMMARY" -> generateGstSummary(cfg.getCommunityId(), period);
                    case "TDS_SUMMARY" -> generateTdsSummary(cfg.getCommunityId(), period + "-Q");
                    case "MAINTENANCE_FUND" -> generateMaintenanceFundReport(cfg.getCommunityId(), period);
                    default -> null;
                };
                if (data != null) storeReport(cfg.getCommunityId(), cfg.getReportType(), period, data, null);
            } catch (Exception e) {
                log.error("Scheduled report failed communityId={} type={}", cfg.getCommunityId(), cfg.getReportType(), e);
            }
        }
    }

    @Transactional
    public GeneratedReport generateOnDemand(GenerateReportRequest req, Long requestedBy) {
        ReportData data = switch (req.getReportType()) {
            case "AGM_FINANCIAL" -> generateAgmFinancialSummary(req.getCommunityId(), req.getPeriod());
            case "GST_SUMMARY" -> generateGstSummary(req.getCommunityId(), req.getPeriod());
            case "TDS_SUMMARY" -> generateTdsSummary(req.getCommunityId(), req.getPeriod());
            case "MAINTENANCE_FUND" -> generateMaintenanceFundReport(req.getCommunityId(), req.getPeriod());
            case "AUDIT_EXPORT" -> generateAuditExport(req.getCommunityId(), req.getFromDate(), req.getToDate());
            default -> throw new IllegalArgumentException("Unknown report type: " + req.getReportType());
        };
        return storeReport(req.getCommunityId(), req.getReportType(), req.getPeriod(), data, requestedBy);
    }

    @Transactional
    public ComplianceReportConfig upsertConfig(UpsertConfigRequest req) {
        ComplianceReportConfig cfg = configRepo.findByCommunityIdAndReportType(req.getCommunityId(), req.getReportType())
                .orElseGet(() -> ComplianceReportConfig.builder()
                        .communityId(req.getCommunityId()).reportType(req.getReportType()).build());
        cfg.setFrequency(req.getFrequency());
        cfg.setScheduleCron(req.getScheduleCron());
        cfg.setRecipients(req.getRecipients());
        cfg.setActive(req.isActive());
        return configRepo.save(cfg);
    }

    private GeneratedReport storeReport(Long communityId, String type, String period, ReportData data, Long generatedBy) {
        String meta = null;
        try { meta = objectMapper.writeValueAsString(data.summary()); } catch (Exception ignored) {}
        return reportRepo.save(GeneratedReport.builder()
                .communityId(communityId).reportType(type).reportPeriod(period != null ? period : "")
                .totalAmount(data.totalAmount()).rowCount(data.rowCount()).generatedBy(generatedBy).metadata(meta).build());
    }

    private Instant periodStart(String period) { return YearMonth.parse(period).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC); }
    private Instant periodEnd(String period) { return YearMonth.parse(period).atEndOfMonth().plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC); }
    private Instant monthStart(String monthYear) { return periodStart(monthYear); }
    private Instant monthEnd(String monthYear) { return periodEnd(monthYear); }
    private Instant quarterStart(String qy) {
        int year = Integer.parseInt(qy.substring(0, 4)), q = Integer.parseInt(qy.substring(6));
        return YearMonth.of(year, (q - 1) * 3 + 1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
    }
    private Instant quarterEnd(String qy) {
        int year = Integer.parseInt(qy.substring(0, 4)), q = Integer.parseInt(qy.substring(6));
        return YearMonth.of(year, q * 3).atEndOfMonth().plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
    }
    private BigDecimal toBd(Object v) {
        if (v == null) return BigDecimal.ZERO;
        if (v instanceof BigDecimal bd) return bd;
        if (v instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        try { return new BigDecimal(v.toString()); } catch (Exception e) { return BigDecimal.ZERO; }
    }
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> toMaps(List<?> rows, String... cols) {
        return rows.stream().map(row -> {
            Object[] arr = row instanceof Object[] ? (Object[]) row : new Object[]{row};
            java.util.LinkedHashMap<String, Object> map = new java.util.LinkedHashMap<>();
            for (int i = 0; i < cols.length && i < arr.length; i++) map.put(cols[i], arr[i]);
            return (Map<String, Object>) map;
        }).toList();
    }
}
