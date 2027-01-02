package com.manacommunity.api.finance.controller;

import com.manacommunity.api.rbac.service.ErpTenantGuard;
import com.manacommunity.common.user.security.UserPrincipal;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.sql.Date;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/finance/accounting-periods")
public class AccountingPeriodController {

    private final ObjectProvider<JdbcTemplate> jdbcTemplateProvider;

    public AccountingPeriodController(ObjectProvider<JdbcTemplate> jdbcTemplateProvider) {
        this.jdbcTemplateProvider = jdbcTemplateProvider;
    }

    @GetMapping("/freeze")
    @PreAuthorize("hasAuthority('View Admin')")
    public ResponseEntity<Map<String, Object>> getFreeze(
            @AuthenticationPrincipal UserPrincipal principal) {
        Long communityId = ErpTenantGuard.requireCommunityId(principal);
        Map<String, Object> result = new HashMap<>();
        result.put("freezeDate", null);
        result.put("freezeNote", null);
        JdbcTemplate jdbc = jdbcTemplateProvider.getIfAvailable();
        if (jdbc != null) {
            try {
                jdbc.query("SELECT accounting_freeze_date, accounting_freeze_note FROM community_settings WHERE community_id = ? LIMIT 1",
                        rs -> {
                            Date d = rs.getDate("accounting_freeze_date");
                            result.put("freezeDate", d != null ? d.toLocalDate() : null);
                            result.put("freezeNote", rs.getString("accounting_freeze_note"));
                        }, communityId);
            } catch (DataAccessException ignored) {
            }
        }
        return ResponseEntity.ok(result);
    }

    @PostMapping("/freeze")
    @PreAuthorize("hasAuthority('View Admin')")
    public ResponseEntity<Map<String, Object>> setFreeze(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestBody Map<String, String> body) {
        Long communityId = ErpTenantGuard.requireCommunityId(principal);
        LocalDate freezeDate = LocalDate.parse(body.get("freezeDate"));
        String freezeNote = body.get("freezeNote");
        JdbcTemplate jdbc = jdbcTemplateProvider.getIfAvailable();
        if (jdbc != null) {
            try {
                int updated = jdbc.update(
                        "UPDATE community_settings SET accounting_freeze_date = ?, accounting_freeze_note = ? WHERE community_id = ?",
                        Date.valueOf(freezeDate), freezeNote, communityId);
                if (updated == 0) {
                    jdbc.update(
                            "INSERT INTO community_settings (community_id, accounting_freeze_date, accounting_freeze_note) VALUES (?, ?, ?)",
                            communityId, Date.valueOf(freezeDate), freezeNote);
                }
            } catch (DataAccessException ignored) {
            }
        }
        Map<String, Object> result = new HashMap<>();
        result.put("freezeDate", freezeDate);
        result.put("freezeNote", freezeNote);
        return ResponseEntity.ok(result);
    }

    @DeleteMapping("/freeze")
    @PreAuthorize("hasAuthority('SUPER_ADMIN')")
    public ResponseEntity<Void> clearFreeze(
            @AuthenticationPrincipal UserPrincipal principal) {
        Long communityId = ErpTenantGuard.requireCommunityId(principal);
        JdbcTemplate jdbc = jdbcTemplateProvider.getIfAvailable();
        if (jdbc != null) {
            try {
                jdbc.update("UPDATE community_settings SET accounting_freeze_date = NULL, accounting_freeze_note = NULL WHERE community_id = ?",
                        communityId);
            } catch (DataAccessException ignored) {
            }
        }
        return ResponseEntity.noContent().build();
    }
}
