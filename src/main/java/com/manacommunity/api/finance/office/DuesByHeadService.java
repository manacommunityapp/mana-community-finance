package com.manacommunity.api.finance.office;

import com.manacommunity.api.finance.service.InvoiceSettlementService;
import com.manacommunity.api.finance.service.PaymentOrderBridge;
import com.manacommunity.api.model.BillingRunLineItem;
import com.manacommunity.api.model.Invoice;
import com.manacommunity.api.repository.BillingRunLineItemRepository;
import com.manacommunity.api.repository.InvoiceRepository;
import com.manacommunity.common.exception.InvalidInputException;
import com.manacommunity.common.user.model.AppUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DuesByHeadService {

    public static final List<String> HEADS = List.of("Maintenance", "Sinking fund", "Water", "Parking", "Late penalty", "GST", "No breakdown");
    private static final Set<String> OPEN = Set.of("UNPAID", "OVERDUE", "PARTIAL");
    private static final String NO_FLAT = "(no flat)";

    private final InvoiceRepository invoices;
    private final BillingRunLineItemRepository lines;
    private final InvoiceSettlementService settlement;
    private final PaymentOrderBridge orders;

    public record FlatHeads(String flat, Map<String, BigDecimal> heads, BigDecimal total) {
    }

    public record Report(Map<String, BigDecimal> byHead, BigDecimal total, List<FlatHeads> flats) {
    }

    @Transactional(readOnly = true)
    public Report report(AppUser office) {
        Long communityId = FinanceOffice.require(office);
        List<Invoice> open = invoices.findByCommunityId(communityId).stream()
                .filter(i -> i.getStatus() != null && OPEN.contains(i.getStatus()))
                .toList();
        Map<Long, BigDecimal> paid = settlement.paidFor(open);
        Map<Long, BillingRunLineItem> breakdown = open.isEmpty() ? Map.of()
                : lines.findByInvoiceIdIn(open.stream().map(Invoice::getId).collect(Collectors.toList())).stream()
                .filter(l -> l.getInvoice() != null)
                .collect(Collectors.toMap(l -> l.getInvoice().getId(), l -> l, (a, b) -> a));

        Map<String, BigDecimal> byHead = zeroed();
        Map<String, Map<String, BigDecimal>> byFlat = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Invoice invoice : open) {
            BigDecimal owed = InvoiceSettlementService.owed(invoice, paid.getOrDefault(invoice.getId(), BigDecimal.ZERO));
            if (owed.signum() <= 0) continue;
            Map<String, BigDecimal> share = split(owed, breakdown.get(invoice.getId()));
            String flat = flatOf(invoice.getResident());
            Map<String, BigDecimal> flatHeads = byFlat.computeIfAbsent(flat, k -> zeroed());
            share.forEach((head, amount) -> {
                byHead.merge(head, amount, BigDecimal::add);
                flatHeads.merge(head, amount, BigDecimal::add);
            });
        }
        List<FlatHeads> rows = new ArrayList<>();
        for (Map.Entry<String, Map<String, BigDecimal>> e : byFlat.entrySet()) {
            rows.add(new FlatHeads(e.getKey(), e.getValue(), sum(e.getValue())));
        }
        rows.sort(Comparator.comparing(FlatHeads::total).reversed());
        return new Report(byHead, sum(byHead), rows);
    }

    @Transactional(readOnly = true)
    public Report collections(AppUser office, LocalDate from, LocalDate to) {
        Long communityId = FinanceOffice.require(office);
        if (from == null || to == null || to.isBefore(from)) {
            throw new InvalidInputException("Give a start date and an end date after it.");
        }
        List<Invoice> all = invoices.findByCommunityId(communityId);
        Map<Long, BillingRunLineItem> breakdown = all.isEmpty() ? Map.of()
                : lines.findByInvoiceIdIn(all.stream().map(Invoice::getId).collect(Collectors.toList())).stream()
                .filter(l -> l.getInvoice() != null)
                .collect(Collectors.toMap(l -> l.getInvoice().getId(), l -> l, (a, b) -> a));
        Map<String, BigDecimal> byHead = zeroed();
        Map<String, Map<String, BigDecimal>> byFlat = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Invoice invoice : all) {
            for (PaymentOrderBridge.PaymentOrderRow paid : orders.findSuccessfulByReference("MAINTENANCE_BILL", invoice.getId())) {
                if (paid.createdAt() == null) continue;
                LocalDate on = paid.createdAt().toLocalDate();
                if (on.isBefore(from) || on.isAfter(to)) continue;
                Map<String, BigDecimal> share = split(paid.amount(), breakdown.get(invoice.getId()));
                Map<String, BigDecimal> flatHeads = byFlat.computeIfAbsent(flatOf(invoice.getResident()), k -> zeroed());
                share.forEach((head, amount) -> {
                    byHead.merge(head, amount, BigDecimal::add);
                    flatHeads.merge(head, amount, BigDecimal::add);
                });
            }
        }
        List<FlatHeads> rows = new ArrayList<>();
        for (Map.Entry<String, Map<String, BigDecimal>> e : byFlat.entrySet()) {
            rows.add(new FlatHeads(e.getKey(), e.getValue(), sum(e.getValue())));
        }
        rows.sort(Comparator.comparing(FlatHeads::total).reversed());
        return new Report(byHead, sum(byHead), rows);
    }

    static Map<String, BigDecimal> split(BigDecimal owed, BillingRunLineItem line) {
        Map<String, BigDecimal> out = zeroed();
        BigDecimal billTotal = line == null ? BigDecimal.ZERO : zero(line.getTotalAmount());
        if (line == null || billTotal.signum() <= 0) {
            out.put("No breakdown", owed);
            return out;
        }
        Map<String, BigDecimal> parts = new LinkedHashMap<>();
        parts.put("Maintenance", zero(line.getMaintenanceAmount()));
        parts.put("Sinking fund", zero(line.getSinkingFund()));
        parts.put("Water", zero(line.getWaterCharges()));
        parts.put("Parking", zero(line.getParkingCharges()));
        parts.put("Late penalty", zero(line.getPenaltyAmount()));
        parts.put("GST", zero(line.getCgst()).add(zero(line.getSgst())));
        BigDecimal given = BigDecimal.ZERO;
        String largest = "Maintenance";
        for (Map.Entry<String, BigDecimal> part : parts.entrySet()) {
            BigDecimal piece = owed.multiply(part.getValue()).divide(billTotal, 2, RoundingMode.HALF_UP);
            out.put(part.getKey(), piece);
            given = given.add(piece);
            if (part.getValue().compareTo(parts.get(largest)) > 0) largest = part.getKey();
        }
        BigDecimal rest = owed.subtract(given);
        if (rest.signum() != 0) {
            out.merge(largest, rest, BigDecimal::add);
        }
        return out;
    }

    private static Map<String, BigDecimal> zeroed() {
        Map<String, BigDecimal> map = new LinkedHashMap<>();
        HEADS.forEach(h -> map.put(h, BigDecimal.ZERO));
        return map;
    }

    private static BigDecimal sum(Map<String, BigDecimal> map) {
        return map.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal zero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static String flatOf(AppUser resident) {
        return resident == null || resident.getFlatNo() == null || resident.getFlatNo().isBlank()
                ? NO_FLAT : resident.getFlatNo().trim();
    }
}
