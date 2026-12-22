package com.manacommunity.api.billing.controller;

import com.manacommunity.api.billing.dto.CommunityInvoiceDto;
import com.manacommunity.api.billing.service.InvoiceService;
import com.manacommunity.common.exception.UnauthorizedActionException;
import com.manacommunity.common.user.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;

@RestController
@RequestMapping("/api/finance/invoices")
@RequiredArgsConstructor
public class CommunityInvoiceController {

    private final InvoiceService invoiceService;

    private static boolean isSuperAdmin(UserPrincipal p) {
        return p != null && p.getAuthorities() != null && p.getAuthorities().stream()
                .anyMatch(a -> "ROLE_SUPER_ADMIN".equals(a.getAuthority()));
    }

    private static Long resolveAuthorizedCommunity(UserPrincipal principal, Long requestedCommunityId) {
        if (principal == null) {
            throw new UnauthorizedActionException("Authentication required");
        }
        if (isSuperAdmin(principal)) {
            return requestedCommunityId != null ? requestedCommunityId : principal.getCommunityId();
        }
        Long principalCommunityId = principal.getCommunityId();
        if (principalCommunityId == null) {
            throw new UnauthorizedActionException("Authenticated user has no community context");
        }
        if (requestedCommunityId != null && !requestedCommunityId.equals(principalCommunityId)) {
            throw new UnauthorizedActionException("Access denied: cross-community invoice query");
        }
        return principalCommunityId;
    }

    @GetMapping("/{invoiceNumber}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<CommunityInvoiceDto> getInvoice(
            @PathVariable String invoiceNumber,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(invoiceService.getInvoiceByNumber(
                invoiceNumber,
                principal != null ? principal.getCommunityId() : null,
                principal != null ? principal.getId() : null,
                isSuperAdmin(principal)));
    }

    @GetMapping("/period/{billingPeriod}")
    @PreAuthorize("hasAnyRole('ADMIN','COMMUNITY_ADMIN','SUPER_ADMIN','FINANCE_ADMIN')")
    public ResponseEntity<Page<CommunityInvoiceDto>> getInvoicesByPeriod(
            @PathVariable String billingPeriod,
            @RequestParam(required = false) Long communityId,
            @PageableDefault(size = 50) Pageable pageable,
            @AuthenticationPrincipal UserPrincipal principal) {
        Long cid = resolveAuthorizedCommunity(principal, communityId);
        return ResponseEntity.ok(invoiceService.getInvoicesForPeriod(cid, billingPeriod, pageable));
    }

    @GetMapping("/flat")
    @PreAuthorize("hasAnyRole('ADMIN','COMMUNITY_ADMIN','SUPER_ADMIN','FINANCE_ADMIN')")
    public ResponseEntity<Page<CommunityInvoiceDto>> getInvoicesByFlat(
            @RequestParam String flatNumber,
            @RequestParam String tower,
            @RequestParam(required = false) Long communityId,
            @PageableDefault(size = 20) Pageable pageable,
            @AuthenticationPrincipal UserPrincipal principal) {
        Long cid = resolveAuthorizedCommunity(principal, communityId);
        return ResponseEntity.ok(invoiceService.getInvoicesForFlat(cid, flatNumber, tower, pageable));
    }

    @PostMapping("/{invoiceId}/adjust")
    @PreAuthorize("hasAnyRole('ADMIN','COMMUNITY_ADMIN','SUPER_ADMIN','FINANCE_ADMIN')")
    public ResponseEntity<CommunityInvoiceDto> applyAdjustment(
            @PathVariable Long invoiceId,
            @RequestParam BigDecimal amount,
            @RequestParam(required = false, defaultValue = "Admin Adjustment") String reason,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(invoiceService.applyAdjustment(
                invoiceId, amount, reason,
                principal != null ? principal.getCommunityId() : null,
                isSuperAdmin(principal)));
    }
}
