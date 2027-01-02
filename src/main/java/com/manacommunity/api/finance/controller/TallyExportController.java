package com.manacommunity.api.finance.controller;

import com.manacommunity.api.model.Invoice;
import com.manacommunity.api.repository.InvoiceRepository;
import com.manacommunity.common.user.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

@RestController
@RequestMapping("/api/finance/tally-export")
@RequiredArgsConstructor
public class TallyExportController {

    private static final DateTimeFormatter TALLY_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final InvoiceRepository invoiceRepo;

    @PostMapping("/sales-vouchers")
    @PreAuthorize("hasAuthority('View Admin')")
    public ResponseEntity<String> exportSalesVouchers(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam String fromDate,
            @RequestParam String toDate) {
        Long communityId = principal.getCommunityId();
        LocalDate from = LocalDate.parse(fromDate);
        LocalDate to = LocalDate.parse(toDate);

        List<Invoice> invoices = invoiceRepo.findByCommunityIdOrderByGeneratedAtDesc(
                communityId, PageRequest.of(0, 5000)).getContent()
                .stream()
                .filter(inv -> {
                    LocalDate genDate = inv.getGeneratedAt().toLocalDate();
                    return !genDate.isBefore(from) && !genDate.isAfter(to);
                })
                .toList();

        StringBuilder xml = buildSalesVoucherXml(invoices, communityId);
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=Sales_Vouchers_" + fromDate + "_" + toDate + ".xml");
        return ResponseEntity.ok().headers(headers).contentType(MediaType.APPLICATION_XML).body(xml.toString());
    }

    @PostMapping("/receipt-vouchers")
    @PreAuthorize("hasAuthority('View Admin')")
    public ResponseEntity<String> exportReceiptVouchers(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam String fromDate,
            @RequestParam String toDate) {
        Long communityId = principal.getCommunityId();
        LocalDate from = LocalDate.parse(fromDate);
        LocalDate to = LocalDate.parse(toDate);

        List<Invoice> paidInvoices = invoiceRepo.findByCommunityIdOrderByGeneratedAtDesc(
                communityId, PageRequest.of(0, 5000)).getContent()
                .stream()
                .filter(inv -> "PAID".equals(inv.getStatus()) && inv.getPaidAt() != null)
                .filter(inv -> {
                    LocalDate paidDate = inv.getPaidAt().toLocalDate();
                    return !paidDate.isBefore(from) && !paidDate.isAfter(to);
                })
                .toList();

        StringBuilder xml = buildReceiptVoucherXml(paidInvoices, communityId);
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=Receipt_Vouchers_" + fromDate + "_" + toDate + ".xml");
        return ResponseEntity.ok().headers(headers).contentType(MediaType.APPLICATION_XML).body(xml.toString());
    }

    private StringBuilder buildSalesVoucherXml(List<Invoice> invoices, Long communityId) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<ENVELOPE>\n  <HEADER><TALLYREQUEST>Import Data</TALLYREQUEST></HEADER>\n  <BODY><IMPORTDATA><REQUESTDESC><REPORTNAME>Vouchers</REPORTNAME></REQUESTDESC>\n    <REQUESTDATA>\n");
        for (Invoice inv : invoices) {
            String dateStr = inv.getGeneratedAt().toLocalDate().format(TALLY_DATE);
            String residentName = inv.getResident() != null ? inv.getResident().getFullName() : "Resident";
            String flatNo = inv.getResident() != null ? inv.getResident().getFlatNo() : "";
            String ledgerName = flatNo + " - " + residentName;
            String guid = inv.getId() + "-" + communityId;
            sb.append("      <TALLYMESSAGE xmlns:UDF=\"TallyUDF\">\n        <VOUCHER VCHTYPE=\"Sales\" ACTION=\"Create\">\n          <DATE>").append(dateStr).append("</DATE>\n          <GUID>").append(guid).append("</GUID>\n          <VOUCHERNUMBER>").append(inv.getInvoiceNumber()).append("</VOUCHERNUMBER>\n          <PARTYLEDGERNAME>").append(escapeXml(ledgerName)).append("</PARTYLEDGERNAME>\n          <ALLLEDGERENTRIES.LIST>\n            <LEDGERNAME>").append(escapeXml(ledgerName)).append("</LEDGERNAME>\n            <ISDEEMEDPOSITIVE>Yes</ISDEEMEDPOSITIVE>\n            <AMOUNT>-").append(inv.getTotalAmount()).append("</AMOUNT>\n            <BILLALLOCATIONS.LIST>\n              <NAME>").append(inv.getInvoiceNumber()).append("</NAME>\n              <BILLTYPE>New Ref</BILLTYPE>\n              <AMOUNT>-").append(inv.getTotalAmount()).append("</AMOUNT>\n            </BILLALLOCATIONS.LIST>\n          </ALLLEDGERENTRIES.LIST>\n          <ALLLEDGERENTRIES.LIST>\n            <LEDGERNAME>Society Maintenance Charges</LEDGERNAME>\n            <ISDEEMEDPOSITIVE>No</ISDEEMEDPOSITIVE>\n            <AMOUNT>").append(inv.getTaxableAmount()).append("</AMOUNT>\n          </ALLLEDGERENTRIES.LIST>\n          <ALLLEDGERENTRIES.LIST>\n            <LEDGERNAME>Output CGST (9%)</LEDGERNAME>\n            <ISDEEMEDPOSITIVE>No</ISDEEMEDPOSITIVE>\n            <AMOUNT>").append(inv.getCgst()).append("</AMOUNT>\n          </ALLLEDGERENTRIES.LIST>\n          <ALLLEDGERENTRIES.LIST>\n            <LEDGERNAME>Output SGST (9%)</LEDGERNAME>\n            <ISDEEMEDPOSITIVE>No</ISDEEMEDPOSITIVE>\n            <AMOUNT>").append(inv.getSgst()).append("</AMOUNT>\n          </ALLLEDGERENTRIES.LIST>\n        </VOUCHER>\n      </TALLYMESSAGE>\n");
        }
        sb.append("    </REQUESTDATA>\n  </IMPORTDATA></BODY>\n</ENVELOPE>");
        return sb;
    }

    private StringBuilder buildReceiptVoucherXml(List<Invoice> invoices, Long communityId) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<ENVELOPE>\n  <HEADER><TALLYREQUEST>Import Data</TALLYREQUEST></HEADER>\n  <BODY><IMPORTDATA><REQUESTDESC><REPORTNAME>Vouchers</REPORTNAME></REQUESTDESC>\n    <REQUESTDATA>\n");
        for (Invoice inv : invoices) {
            String dateStr = inv.getPaidAt().toLocalDate().format(TALLY_DATE);
            String residentName = inv.getResident() != null ? inv.getResident().getFullName() : "Resident";
            String flatNo = inv.getResident() != null ? inv.getResident().getFlatNo() : "";
            String ledgerName = flatNo + " - " + residentName;
            String guid = "REC-" + inv.getId() + "-" + communityId;
            sb.append("      <TALLYMESSAGE xmlns:UDF=\"TallyUDF\">\n        <VOUCHER VCHTYPE=\"Receipt\" ACTION=\"Create\">\n          <DATE>").append(dateStr).append("</DATE>\n          <GUID>").append(guid).append("</GUID>\n          <VOUCHERNUMBER>REC-").append(inv.getInvoiceNumber()).append("</VOUCHERNUMBER>\n          <PARTYLEDGERNAME>").append(escapeXml(ledgerName)).append("</PARTYLEDGERNAME>\n          <ALLLEDGERENTRIES.LIST>\n            <LEDGERNAME>MyGate Inward Clearing Account</LEDGERNAME>\n            <ISDEEMEDPOSITIVE>Yes</ISDEEMEDPOSITIVE>\n            <AMOUNT>-").append(inv.getTotalAmount()).append("</AMOUNT>\n          </ALLLEDGERENTRIES.LIST>\n          <ALLLEDGERENTRIES.LIST>\n            <LEDGERNAME>").append(escapeXml(ledgerName)).append("</LEDGERNAME>\n            <ISDEEMEDPOSITIVE>No</ISDEEMEDPOSITIVE>\n            <AMOUNT>").append(inv.getTotalAmount()).append("</AMOUNT>\n            <BILLALLOCATIONS.LIST>\n              <NAME>").append(inv.getInvoiceNumber()).append("</NAME>\n              <BILLTYPE>Agst Ref</BILLTYPE>\n              <AMOUNT>").append(inv.getTotalAmount()).append("</AMOUNT>\n            </BILLALLOCATIONS.LIST>\n          </ALLLEDGERENTRIES.LIST>\n        </VOUCHER>\n      </TALLYMESSAGE>\n");
        }
        sb.append("    </REQUESTDATA>\n  </IMPORTDATA></BODY>\n</ENVELOPE>");
        return sb;
    }

    private String escapeXml(String input) {
        if (input == null) return "";
        return input.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}
