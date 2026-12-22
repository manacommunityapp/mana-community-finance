package com.manacommunity.api.billing.ledger.controller;

import com.manacommunity.api.billing.ledger.dto.GeneralLedgerAccountDto;
import com.manacommunity.api.billing.ledger.dto.GeneralLedgerTransactionDto;
import com.manacommunity.api.billing.ledger.dto.TrialBalanceResponse;
import com.manacommunity.api.billing.ledger.service.GeneralLedgerService;
import com.manacommunity.common.exception.UnauthorizedActionException;
import com.manacommunity.common.user.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/finance/ledger")
@PreAuthorize("hasAnyRole('ADMIN','COMMUNITY_ADMIN','SUPER_ADMIN','FINANCE_ADMIN')")
@RequiredArgsConstructor
public class GeneralLedgerController {

    private final GeneralLedgerService ledgerService;

    private static Long resolveAuthorizedCommunity(UserPrincipal principal, Long requestedCommunityId) {
        if (principal == null) {
            throw new UnauthorizedActionException("Authentication required");
        }
        boolean isSuperAdmin = principal.getAuthorities() != null && principal.getAuthorities().stream()
                .anyMatch(a -> "ROLE_SUPER_ADMIN".equals(a.getAuthority()));
        if (isSuperAdmin) {
            return requestedCommunityId != null ? requestedCommunityId : principal.getCommunityId();
        }
        Long principalCommunityId = principal.getCommunityId();
        if (principalCommunityId == null) {
            throw new UnauthorizedActionException("Authenticated user has no community context");
        }
        if (requestedCommunityId != null && !requestedCommunityId.equals(principalCommunityId)) {
            throw new UnauthorizedActionException("Access denied: cross-community ledger query");
        }
        return principalCommunityId;
    }

    @GetMapping("/accounts")
    public ResponseEntity<List<GeneralLedgerAccountDto>> getAccounts(
            @RequestParam(required = false) Long communityId,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ledgerService.getAccounts(resolveAuthorizedCommunity(principal, communityId)));
    }

    @GetMapping("/transactions")
    public ResponseEntity<Page<GeneralLedgerTransactionDto>> getTransactions(
            @RequestParam(required = false) Long communityId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ledgerService.getTransactions(
                resolveAuthorizedCommunity(principal, communityId), PageRequest.of(page, size)));
    }

    @GetMapping("/trial-balance")
    public ResponseEntity<TrialBalanceResponse> getTrialBalance(
            @RequestParam(required = false) Long communityId,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ledgerService.getTrialBalance(resolveAuthorizedCommunity(principal, communityId)));
    }
}
