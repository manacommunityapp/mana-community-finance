package com.manacommunity.api.finance.service;

import com.manacommunity.api.model.Invoice;
import com.manacommunity.api.repository.InvoiceRepository;
import com.manacommunity.common.exception.UnauthorizedActionException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;

@Service
@RequiredArgsConstructor
public class DuesRestrictionService {

    private static final Set<String> OPEN = Set.of("UNPAID", "OVERDUE", "PARTIAL");

    public enum Restricted {
        AMENITY_BOOKING("Amenity booking", "amenity_block_overdue_days"),
        HELPDESK("Raising non-urgent requests", "helpdesk_block_overdue_days");

        private final String label;
        private final String column;

        Restricted(String label, String column) {
            this.label = label;
            this.column = column;
        }
    }

    private final ObjectProvider<JdbcTemplate> jdbcProvider;
    private final InvoiceRepository invoices;

    @Transactional(readOnly = true)
    public void requireNotBlocked(Long communityId, Long userId, Restricted service) {
        if (communityId == null || userId == null) {
            return;
        }
        int days = overdueLimitDays(communityId, service.column);
        if (days <= 0) {
            return;
        }
        LocalDate cutoff = LocalDate.now().minusDays(days);
        List<Invoice> overdue = payers(communityId, userId).stream()
                .flatMap(id -> invoices.findByResidentIdOrderByGeneratedAtDesc(id).stream())
                .filter(i -> i.getCommunity() != null && communityId.equals(i.getCommunity().getId()))
                .filter(i -> i.getStatus() != null && OPEN.contains(i.getStatus().toUpperCase()))
                .filter(i -> i.getDueDate() != null && i.getDueDate().isBefore(cutoff))
                .toList();
        if (overdue.isEmpty()) {
            return;
        }
        throw new UnauthorizedActionException(service.label + " is paused: " + overdue.size()
                + " maintenance invoice(s) are more than " + days
                + " days overdue.");
    }

    private int overdueLimitDays(Long communityId, String column) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null) {
            return 0;
        }
        try {
            List<Integer> rows = jdbc.query(
                    "SELECT COALESCE(" + column + ", 0) AS days FROM community_bylaw_config WHERE community_id = ?",
                    (rs, r) -> rs.getInt("days"),
                    communityId);
            return rows.isEmpty() ? 0 : rows.get(0);
        } catch (DataAccessException e) {
            return 0;
        }
    }

    private Set<Long> payers(Long communityId, Long userId) {
        Set<Long> payers = new LinkedHashSet<>();
        payers.add(userId);
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null) {
            return payers;
        }
        try {
            List<Long> otherOwners = jdbc.query(
                    "SELECT DISTINCT fm2.user_id FROM flat_membership fm1 " +
                    "JOIN flat_membership fm2 ON fm1.flat_id = fm2.flat_id " +
                    "JOIN community_flat cf ON fm1.flat_id = cf.id " +
                    "WHERE cf.community_id = ? AND fm1.user_id = ? " +
                    "AND COALESCE(fm1.app_access_status, '') <> 'REVOKED' " +
                    "AND COALESCE(fm2.app_access_status, '') <> 'REVOKED' " +
                    "AND UPPER(COALESCE(fm1.resident_type, '')) <> 'TENANT' " +
                    "AND UPPER(COALESCE(fm2.resident_type, '')) <> 'TENANT'",
                    (rs, r) -> rs.getLong("user_id"),
                    communityId, userId);
            payers.addAll(otherOwners);
        } catch (DataAccessException ignored) {
        }
        return payers;
    }
}
