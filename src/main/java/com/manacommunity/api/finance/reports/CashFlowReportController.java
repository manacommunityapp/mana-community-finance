package com.manacommunity.api.finance.reports;

import com.manacommunity.api.rbac.service.ErpTenantGuard;
import com.manacommunity.api.service.PermissionCheckService;
import com.manacommunity.common.user.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

import static com.manacommunity.api.constants.PermissionConstants.VIEW_ADMIN;

@RestController
@RequestMapping("/api/finance/reports/cash-flow")
@PreAuthorize("isAuthenticated()")
@RequiredArgsConstructor
public class CashFlowReportController {

    private final CashFlowReportService service;
    private final PermissionCheckService permissionCheckService;

    @GetMapping
    public CashFlowReportService.Report report(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @AuthenticationPrincipal UserPrincipal principal) {
        permissionCheckService.requireAnyPermission(principal, VIEW_ADMIN);
        return service.report(ErpTenantGuard.requireCommunityId(principal), from, to);
    }
}
