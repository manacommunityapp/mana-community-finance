package com.manacommunity.api.cfbos.invoice.controller;

import com.manacommunity.api.cfbos.invoice.dto.InvoiceResponse;
import com.manacommunity.api.cfbos.invoice.service.InvoiceService;
import com.manacommunity.common.user.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController("cfbosInvoiceController")
@RequestMapping("/api/cfbos/invoices")
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('Manage Finance') or hasAuthority('Admin') or hasAuthority('Finance Admin') or hasAnyRole('ADMIN','COMMUNITY_ADMIN','SUPER_ADMIN','FINANCE_ADMIN')")
public class InvoiceController {

    private final InvoiceService invoiceService;

    private static boolean isSuperAdmin(UserPrincipal p) {
        return p != null && p.getAuthorities() != null && p.getAuthorities().stream()
                .anyMatch(a -> "ROLE_SUPER_ADMIN".equals(a.getAuthority()));
    }

    @PostMapping("/generate/run/{billingRunId}")
    public ResponseEntity<List<InvoiceResponse>> generateFromRun(@PathVariable Long billingRunId) {
        return ResponseEntity.ok(invoiceService.generateInvoicesFromRun(billingRunId));
    }

    @GetMapping("/{id}")
    public ResponseEntity<InvoiceResponse> getById(
            @PathVariable Long id,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(invoiceService.getInvoiceById(
                id, principal != null ? principal.getCommunityId() : null, isSuperAdmin(principal)));
    }

    @GetMapping("/resident/{residentId}")
    public ResponseEntity<List<InvoiceResponse>> getByResident(
            @PathVariable Long residentId,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(invoiceService.getInvoicesByResident(
                residentId, principal != null ? principal.getCommunityId() : null, isSuperAdmin(principal)));
    }

    @GetMapping
    public ResponseEntity<List<InvoiceResponse>> getAll(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(invoiceService.getAllInvoices(
                principal != null ? principal.getCommunityId() : null, isSuperAdmin(principal)));
    }
}
