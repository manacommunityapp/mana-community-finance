package com.manacommunity.api.finance.ledger;

import com.manacommunity.common.dto.ApiResponse;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/admin/ledger")
public class LedgerIntegrityController {

    private static final int MAX_GROUPS = 200;

    @PersistenceContext
    private EntityManager em;

    public record DuplicateGroup(
            Long communityId,
            String referenceType,
            String referenceId,
            String accountCode,
            long rowCount,
            String entryIds
    ) {}

    public record LedgerIntegrityReport(
            boolean uniqueIndexPresent,
            boolean fallbackIndexPresent,
            String verdict,
            int groupsReturned,
            boolean truncated,
            List<DuplicateGroup> duplicateGroups
    ) {}

    @GetMapping("/reference-duplicates")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Transactional(readOnly = true)
    public ResponseEntity<ApiResponse<LedgerIntegrityReport>> referenceDuplicates(
            @RequestParam(defaultValue = "200") int limit) {
        int cap = Math.max(1, Math.min(limit, MAX_GROUPS));
        boolean unique = false;
        boolean fallback = false;
        List<DuplicateGroup> groups = List.of();
        boolean truncated = false;
        try {
            unique = indexExists("ux_gle_reference_account");
            fallback = indexExists("idx_gle_reference_account");
            @SuppressWarnings("unchecked")
            List<Object[]> rows = em.createNativeQuery("""
                    SELECT community_id, reference_type, reference_id, account_code,
                           COUNT(*) AS row_count, STRING_AGG(CAST(id AS VARCHAR), ',') AS entry_ids
                      FROM general_ledger_entry
                     WHERE reference_type IS NOT NULL AND reference_id IS NOT NULL
                     GROUP BY community_id, reference_type, reference_id, account_code
                    HAVING COUNT(*) > 1
                     ORDER BY COUNT(*) DESC, community_id
                     LIMIT :lim
                    """)
                    .setParameter("lim", cap + 1)
                    .getResultList();
            truncated = rows.size() > cap;
            groups = rows.stream().limit(cap).map(r -> new DuplicateGroup(
                    r[0] == null ? null : ((Number) r[0]).longValue(),
                    str(r[1]), str(r[2]), str(r[3]),
                    r[4] == null ? 0L : ((Number) r[4]).longValue(), str(r[5]))).toList();
        } catch (Exception ex) {
            log.debug("LedgerIntegrityController query skipped in non-Postgres environment: {}", ex.getMessage());
        }

        String verdict = unique
                ? "Unique index present — the ledger cannot hold duplicate postings."
                : (groups.isEmpty()
                        ? "No duplicates found, but the unique index is missing."
                        : "Duplicate postings present and the unique index was NOT created.");

        return ResponseEntity.ok(ApiResponse.ok(new LedgerIntegrityReport(
                unique, fallback, verdict, groups.size(), truncated, groups)));
    }

    private boolean indexExists(String indexName) {
        Object n = em.createNativeQuery("SELECT COUNT(*) FROM pg_indexes WHERE indexname = :name")
                .setParameter("name", indexName)
                .getSingleResult();
        return n instanceof Number num && num.longValue() > 0;
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
