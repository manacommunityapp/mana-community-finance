package com.manacommunity.api.finance.central.controller;

import com.manacommunity.api.finance.central.dto.CentralFinanceSummaryResponse;
import com.manacommunity.api.finance.central.service.CentralFinanceDashboardService;
import com.manacommunity.common.user.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/finance/central")
@RequiredArgsConstructor
public class CentralFinanceDashboardController {

    private final CentralFinanceDashboardService centralDashboardService;

    @GetMapping("/summary")
    public ResponseEntity<CentralFinanceSummaryResponse> getSummary(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(centralDashboardService.getSummary(principal.getCommunityId()));
    }
}
