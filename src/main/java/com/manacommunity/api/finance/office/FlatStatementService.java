package com.manacommunity.api.finance.office;

import com.manacommunity.api.finance.service.CommunityWalletBridge;
import com.manacommunity.api.finance.service.PaymentOrderBridge;
import com.manacommunity.api.model.Invoice;
import com.manacommunity.api.repository.InvoiceRepository;
import com.manacommunity.common.exception.InvalidInputException;
import com.manacommunity.common.user.model.AppUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@Service
@RequiredArgsConstructor
public class FlatStatementService {

    private final InvoiceRepository invoices;
    private final PaymentOrderBridge orders;
    private final SocietyDepositRepository deposits;
    private final CommunityWalletBridge wallets;

    public record Line(LocalDate date, String kind, String description, BigDecimal charged, BigDecimal paid,
                       BigDecimal balance) {
    }

    public record Statement(String flat, List<Line> lines, BigDecimal billed, BigDecimal received, BigDecimal owed,
                            BigDecimal advance, BigDecimal depositsHeld) {
    }

    @Transactional(readOnly = true)
    public Statement forFlat(AppUser office, String flat, LocalDate from, LocalDate to) {
        Long communityId = FinanceOffice.require(office);
        String wanted = flat == null ? "" : flat.trim();
        if (wanted.isEmpty()) {
            throw new InvalidInputException("Say which flat.");
        }

        List<Invoice> bills = invoices.findByCommunityId(communityId).stream()
                .filter(i -> i.getResident() != null && i.getResident().getFlatNo() != null
                        && i.getResident().getFlatNo().trim().equalsIgnoreCase(wanted))
                .toList();

        List<Entry> entries = new ArrayList<>();
        Set<Long> residents = new HashSet<>();
        for (Invoice bill : bills) {
            residents.add(bill.getResident().getId());
            LocalDate raised = bill.getGeneratedAt() != null ? bill.getGeneratedAt().toLocalDate()
                    : bill.getDueDate() != null ? bill.getDueDate() : LocalDate.now();
            String label = bill.getInvoiceNumber() != null ? bill.getInvoiceNumber() : "#" + bill.getId();
            entries.add(new Entry(raised, 0, "BILL", "Invoice " + label, orZero(bill.getTotalAmount()), BigDecimal.ZERO));
            for (PaymentOrderBridge.PaymentOrderRow paid : orders.findSuccessfulByReference("MAINTENANCE_BILL", bill.getId())) {
                LocalDate on = paid.createdAt() != null ? paid.createdAt().toLocalDate() : raised;
                entries.add(new Entry(on, 1, "PAYMENT", "Payment for " + label + " (" + paid.gateway() + ")",
                        BigDecimal.ZERO, orZero(paid.amount())));
            }
        }
        BigDecimal held = BigDecimal.ZERO;
        for (SocietyDeposit d : deposits.findByCommunityIdOrderByReceivedOnDescIdDesc(communityId)) {
            if (!d.getFlatNumber().trim().equalsIgnoreCase(wanted)) continue;
            entries.add(new Entry(d.getReceivedOn(), 2, "DEPOSIT", d.getKind().toLowerCase().replace('_', ' ') + " deposit received", BigDecimal.ZERO, BigDecimal.ZERO));
            if (d.getStatus() == SocietyDeposit.Status.REFUNDED && d.getRefundedOn() != null) {
                entries.add(new Entry(d.getRefundedOn(), 3, "DEPOSIT", "Deposit refunded " + d.getRefundedAmount()
                        + (d.getDeductions().signum() > 0 ? ", kept back " + d.getDeductions() : ""), BigDecimal.ZERO, BigDecimal.ZERO));
            } else {
                held = held.add(d.getAmount());
            }
            if (d.getResidentId() != null) residents.add(d.getResidentId());
        }

        entries.sort(Comparator.comparing(Entry::date).thenComparingInt(Entry::order));
        BigDecimal running = BigDecimal.ZERO;
        BigDecimal billed = BigDecimal.ZERO;
        BigDecimal received = BigDecimal.ZERO;
        List<Line> lines = new ArrayList<>();
        for (Entry e : entries) {
            running = running.add(e.charged()).subtract(e.paid());
            billed = billed.add(e.charged());
            received = received.add(e.paid());
            boolean inRange = (from == null || !e.date().isBefore(from)) && (to == null || !e.date().isAfter(to));
            if (inRange) {
                lines.add(new Line(e.date(), e.kind(), e.description(), e.charged(), e.paid(), running));
            }
        }

        BigDecimal advance = BigDecimal.ZERO;
        for (CommunityWalletBridge.WalletView wallet : wallets.findPositiveWallets(communityId)) {
            if (residents.contains(wallet.residentId())) advance = advance.add(wallet.balance());
        }
        return new Statement(wanted, lines, billed, received, running.max(BigDecimal.ZERO), advance, held);
    }

    private record Entry(LocalDate date, int order, String kind, String description, BigDecimal charged, BigDecimal paid) {
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
