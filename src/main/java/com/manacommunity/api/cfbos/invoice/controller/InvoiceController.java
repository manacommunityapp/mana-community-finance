package com.manacommunity.api.cfbos.invoice.controller;

import com.manacommunity.api.cfbos.invoice.dto.InvoiceResponse;
import com.manacommunity.api.cfbos.invoice.entity.CfbosInvoice;
import com.manacommunity.api.cfbos.invoice.repository.CfbosInvoiceRepository;
import com.manacommunity.api.cfbos.invoice.service.InvoiceService;
import com.manacommunity.api.cfbos.shared.exception.CfbosResourceNotFoundException;
import com.manacommunity.api.finance.service.ErpPdfGeneratorService;
import com.manacommunity.common.exception.UnauthorizedActionException;
import com.manacommunity.common.user.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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

    @Autowired(required = false)
    private CfbosInvoiceRepository invoiceRepository;

    @Autowired(required = false)
    private ErpPdfGeneratorService pdfGeneratorService;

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

    @GetMapping(value = "/{id}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> downloadPdf(
            @PathVariable Long id,
            @AuthenticationPrincipal UserPrincipal principal) {
        if (invoiceRepository == null) {
            throw new CfbosResourceNotFoundException("Invoice", id);
        }
        CfbosInvoice invoice = invoiceRepository.findById(id)
                .orElseThrow(() -> new CfbosResourceNotFoundException("Invoice", id));
        Long communityId = principal != null ? principal.getCommunityId() : null;
        if (!isSuperAdmin(principal) && (communityId == null || !communityId.equals(invoice.getCommunityId()))) {
            throw new UnauthorizedActionException("Access denied: invoice belongs to another community");
        }
        ErpPdfGeneratorService generator = pdfGeneratorService != null ? pdfGeneratorService : new ErpPdfGeneratorService();
        byte[] pdf = generator.generateCfbosInvoicePdf(invoice);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + invoice.getInvoiceNumber() + ".pdf")
                .body(pdf);
    }
}
