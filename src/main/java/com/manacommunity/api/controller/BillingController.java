package com.manacommunity.api.controller;

import com.manacommunity.api.cfbos.accounting.dto.FinancialPostingCommand;
import com.manacommunity.api.cfbos.accounting.event.FinancialPostingEvent;
import com.manacommunity.api.cfbos.shared.enums.SourceModule;
import com.manacommunity.api.finance.service.ErpPdfGeneratorService;
import com.manacommunity.api.rbac.service.ErpTenantGuard;
import com.manacommunity.common.dto.PagedResponse;
import com.manacommunity.common.model.Community;
import com.manacommunity.api.repository.CommunityRepository;
import com.manacommunity.common.user.model.AppUser;
import com.manacommunity.common.user.repository.AppUserRepository;
import com.manacommunity.api.model.Invoice;
import com.manacommunity.api.user.service.LoggedInUserService;
import com.manacommunity.api.repository.InvoiceRepository;
import com.manacommunity.common.user.security.UserPrincipal;
import com.manacommunity.api.service.BillingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import lombok.Builder;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Billing endpoints: resident invoices (generated from approved expenses) and the
 * GST preview. Expense CRUD/approval lives in its own {@code /api/expenses} module
 * ({@link ExpenseController} / {@code ExpenseService}); approving an expense there
 * triggers {@link BillingService#batchGenerateInvoices} to fan out these invoices.
 */
@RestController
@RequestMapping("/api/billing")
public class BillingController {

    private static final int MAX_PAGE_SIZE = 50;

    private final InvoiceRepository invoiceRepository;
    private final BillingService billingService;
    private final LoggedInUserService loggedInUserService;

    @Autowired(required = false)
    private AppUserRepository appUserRepository;

    @Autowired(required = false)
    private CommunityRepository communityRepository;

    @Autowired(required = false)
    private ErpPdfGeneratorService pdfGeneratorService;

    @Autowired(required = false)
    private ApplicationEventPublisher eventPublisher;

    public record BulkBillingRequest(
            @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal maintenancePerSqft,
            @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal sinkingFund,
            @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal waterChargesPerUnit,
            @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal dgCharges,
            Boolean applyGst,
            @Min(1) @Max(365) Integer dueInDays,
            @Pattern(regexp = "\\d{4}-(0[1-9]|1[0-2])") String billingMonth) {}

    public BillingController(InvoiceRepository invoiceRepository,
                             BillingService billingService,
                             LoggedInUserService loggedInUserService) {
        this.invoiceRepository = invoiceRepository;
        this.billingService = billingService;
        this.loggedInUserService = loggedInUserService;
    }

    @GetMapping(value = "/invoices/{id}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> downloadInvoicePdf(
            @PathVariable Long id,
            @AuthenticationPrincipal UserPrincipal principal) {
        AppUser caller = loggedInUserService.resolve(principal);
        Long communityId = caller.getCommunity() != null ? caller.getCommunity().getId() : null;
        Invoice invoice = invoiceRepository.findByIdAndCommunityId(id, communityId)
                .orElseThrow(() -> new IllegalArgumentException("Invoice not found: " + id));
        if (!ErpTenantGuard.isCommunityStaff(principal)
                && (invoice.getResident() == null || !caller.getId().equals(invoice.getResident().getId()))) {
            throw new AccessDeniedException("Access denied to invoice PDF.");
        }
        ErpPdfGeneratorService generator = pdfGeneratorService != null ? pdfGeneratorService : new ErpPdfGeneratorService();
        byte[] pdf = generator.generateMaintenanceInvoicePdf(invoice);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"invoice-" + invoice.getId() + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    // ── Invoices ──────────────────────────────────────────────────────────

    @GetMapping("/invoices")
    @PreAuthorize("hasAuthority('View Admin')")
    public ResponseEntity<PagedResponse<InvoiceResponse>> getInvoices(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status) {

        size = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        var pageable = PageRequest.of(page, size);
        AppUser user = loggedInUserService.resolve(principal);
        var communityId = user.getCommunity().getId();

        var invoicePage = status != null && !status.isBlank()
                ? invoiceRepository.findByCommunityIdAndStatusOrderByGeneratedAtDesc(communityId, status, pageable)
                : invoiceRepository.findByCommunityIdOrderByGeneratedAtDesc(communityId, pageable);

        return ResponseEntity.ok(PagedResponse.from(invoicePage, this::toInvoiceResponse));
    }

    @GetMapping("/invoices/my")
    public ResponseEntity<List<InvoiceResponse>> getMyInvoices(
            @AuthenticationPrincipal UserPrincipal principal) {
        var invoices = invoiceRepository.findByResidentIdOrderByGeneratedAtDesc(principal.getId());
        return ResponseEntity.ok(invoices.stream().map(this::toInvoiceResponse).toList());
    }

    @GetMapping("/my-bill")
    public ResponseEntity<InvoiceResponse> getMyCurrentBill(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(required = false) Long communityId,
            @RequestParam(required = false) String flatNumber) {
        AppUser caller = loggedInUserService.resolve(principal);
        List<Invoice> myInvoices = invoiceRepository.findByResidentIdOrderByGeneratedAtDesc(caller.getId());
        return myInvoices.stream()
                .filter(i -> i.getStatus() != null && Set.of("UNPAID", "OVERDUE", "PARTIAL").contains(i.getStatus().toUpperCase(java.util.Locale.ROOT)))
                .filter(i -> communityId == null || (i.getCommunity() != null && communityId.equals(i.getCommunity().getId())))
                .filter(i -> flatNumber == null || flatNumber.isBlank() || (caller.getFlatNo() != null && flatNumber.equalsIgnoreCase(caller.getFlatNo())))
                .findFirst()
                .map(i -> ResponseEntity.ok(toInvoiceResponse(i)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PostMapping("/invoices/{id}/pay")
    @PreAuthorize("hasAuthority('View Admin')")
    public ResponseEntity<InvoiceResponse> markAsPaid(
            @PathVariable Long id,
            @AuthenticationPrincipal UserPrincipal principal) {
        AppUser user = loggedInUserService.resolve(principal);
        boolean isSuperAdmin = "SUPER_ADMIN".equalsIgnoreCase(user.getRole());
        Long communityId = user.getCommunity() != null ? user.getCommunity().getId() : null;
        Invoice invoice = billingService.markAsPaid(id, communityId, isSuperAdmin);
        return ResponseEntity.ok(toInvoiceResponse(invoice));
    }

    @GetMapping("/gst-preview")
    public ResponseEntity<BillingService.GstBreakdown> previewGst(@RequestParam BigDecimal amount) {
        return ResponseEntity.ok(billingService.calculateGst(amount));
    }

    @PostMapping("/generate-bulk")
    @PreAuthorize("hasAuthority('View Admin')")
    public ResponseEntity<Map<String, Object>> generateBulk(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody BulkBillingRequest body) {
        AppUser adminUser = loggedInUserService.resolve(principal);
        Long communityId = adminUser.getCommunity().getId();
        Community community = communityRepository != null
                ? communityRepository.findById(communityId).orElseThrow(() -> new IllegalArgumentException("Community not found"))
                : adminUser.getCommunity();

        List<AppUser> residents = appUserRepository != null
                ? appUserRepository.findByCommunityIdAndIsActiveTrue(communityId)
                : List.of();
        if (residents.isEmpty()) {
            return ResponseEntity.ok(Map.of("generated", 0, "message", "No active residents found"));
        }

        BigDecimal maintenancePerSqft = body.maintenancePerSqft() != null ? body.maintenancePerSqft() : BigDecimal.ZERO;
        BigDecimal sinkingFund = body.sinkingFund() != null ? body.sinkingFund() : BigDecimal.ZERO;
        BigDecimal waterCharges = body.waterChargesPerUnit() != null ? body.waterChargesPerUnit() : BigDecimal.ZERO;
        BigDecimal dgCharges = body.dgCharges() != null ? body.dgCharges() : BigDecimal.ZERO;
        if (maintenancePerSqft.signum() == 0 && sinkingFund.signum() == 0
                && waterCharges.signum() == 0 && dgCharges.signum() == 0) {
            throw new IllegalArgumentException("At least one positive billing charge is required.");
        }
        boolean applyGst = body.applyGst() == null || body.applyGst();
        int dueInDays = body.dueInDays() != null ? body.dueInDays() : 15;
        String billingMonth = body.billingMonth() != null ? body.billingMonth() : "";

        String datePrefix = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMM"));
        LocalDate dueDate = LocalDate.now().plusDays(dueInDays);
        long baseSeq = invoiceRepository.countByCommunityId(communityId);

        int generated = 0;
        for (AppUser resident : residents) {
            BigDecimal areaCharge = maintenancePerSqft.multiply(new BigDecimal("1000.00"))
                    .setScale(2, java.math.RoundingMode.HALF_UP);
            BigDecimal gstSubjectCharges = areaCharge.add(sinkingFund).add(dgCharges);
            BigDecimal taxable = gstSubjectCharges.add(waterCharges);
            BigDecimal cgst = BigDecimal.ZERO;
            BigDecimal sgst = BigDecimal.ZERO;
            if (applyGst) {
                BillingService.GstBreakdown gst = billingService.calculateGst(gstSubjectCharges);
                cgst = gst.cgst();
                sgst = gst.sgst();
            }
            BigDecimal total = taxable.add(cgst).add(sgst);
            String invoiceNumber = String.format("INV-%s-%04d", datePrefix, baseSeq + generated + 1);

            Invoice saved = invoiceRepository.save(Invoice.builder()
                    .invoiceNumber(invoiceNumber)
                    .resident(resident)
                    .community(community)
                    .taxableAmount(taxable)
                    .cgst(cgst)
                    .sgst(sgst)
                    .totalAmount(total)
                    .dueDate(dueDate)
                    .status("UNPAID")
                    .build());
            if (eventPublisher != null && saved.getId() != null && total.signum() > 0) {
                eventPublisher.publishEvent(new FinancialPostingEvent(FinancialPostingCommand.builder()
                        .communityId(communityId)
                        .sourceModule(SourceModule.BILLING)
                        .sourceDocumentType("MAINTENANCE_INVOICE_ISSUED")
                        .sourceDocumentId(saved.getId())
                        .postingType(FinancialPostingCommand.PostingType.RECEIVABLE_INVOICE_ISSUED)
                        .baseAmount(taxable)
                        .taxAmount(cgst.add(sgst))
                        .entryDate(LocalDate.now())
                        .narration("Maintenance invoice issued: " + invoiceNumber)
                        .build()));
            }
            generated++;
        }

        return ResponseEntity.ok(Map.of("generated", generated, "billingMonth", billingMonth));
    }

    // ── Mappers ───────────────────────────────────────────────────────────

    private InvoiceResponse toInvoiceResponse(Invoice i) {
        return InvoiceResponse.builder()
                .id(i.getId())
                .invoiceNumber(i.getInvoiceNumber())
                .residentName(i.getResident() != null ? i.getResident().getFullName() : null)
                .residentId(i.getResident() != null ? i.getResident().getId() : null)
                .flatNo(i.getResident() != null ? i.getResident().getFlatNo() : null)
                .taxableAmount(i.getTaxableAmount())
                .cgst(i.getCgst())
                .sgst(i.getSgst())
                .totalAmount(i.getTotalAmount())
                .dueDate(i.getDueDate().toString())
                .status(i.getStatus())
                .pdfUrl(i.getPdfUrl())
                .eventTitle(i.getExpense() != null ? i.getExpense().getTitle() : null)
                .generatedAt(i.getGeneratedAt())
                .paidAt(i.getPaidAt())
                .build();
    }

    @Data
    @Builder
    public static class InvoiceResponse {
        private Long id;
        private String invoiceNumber;
        private String residentName;
        private Long residentId;
        private String flatNo;
        private BigDecimal taxableAmount;
        private BigDecimal cgst;
        private BigDecimal sgst;
        private BigDecimal totalAmount;
        private String dueDate;
        private String status;
        private String pdfUrl;
        private String eventTitle;
        private LocalDateTime generatedAt;
        private LocalDateTime paidAt;
    }
}

