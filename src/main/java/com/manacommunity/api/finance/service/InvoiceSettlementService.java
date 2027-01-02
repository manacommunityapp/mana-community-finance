package com.manacommunity.api.finance.service;

import com.manacommunity.api.cfbos.accounting.dto.FinancialPostingCommand;
import com.manacommunity.api.cfbos.accounting.event.FinancialPostingEvent;
import com.manacommunity.api.cfbos.shared.enums.SourceModule;
import com.manacommunity.api.model.Invoice;
import com.manacommunity.api.payments.exception.PaymentVerificationException;
import com.manacommunity.api.repository.InvoiceRepository;
import com.manacommunity.common.exception.InvalidInputException;
import com.manacommunity.common.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class InvoiceSettlementService {

    private static final String TYPE = "MAINTENANCE_BILL";
    private static final String PAID = "PAID";
    private static final String PARTIAL = "PARTIAL";

    private final InvoiceRepository invoices;
    private final PaymentOrderBridge orders;

    @Autowired(required = false)
    private PaymentReceiptNotifier receipts;

    @Autowired(required = false)
    private ApplicationEventPublisher eventPublisher;

    public BigDecimal paid(Long invoiceId) {
        return orders.paidForInvoice(invoiceId);
    }

    public Map<Long, BigDecimal> paidFor(Collection<Invoice> list) {
        if (list == null || list.isEmpty()) {
            return Map.of();
        }
        return orders.sumPaidForInvoices(list.stream().map(Invoice::getId).toList());
    }

    public static BigDecimal received(Invoice invoice, BigDecimal ledger) {
        BigDecimal total = orZero(invoice.getTotalAmount());
        return PAID.equalsIgnoreCase(invoice.getStatus()) ? total : orZero(ledger).min(total);
    }

    public static BigDecimal owed(Invoice invoice, BigDecimal ledger) {
        return orZero(invoice.getTotalAmount()).subtract(received(invoice, ledger)).max(BigDecimal.ZERO);
    }

    public BigDecimal outstanding(Invoice invoice) {
        return owed(invoice, paid(invoice.getId()));
    }

    public BigDecimal payable(Invoice invoice, BigDecimal requested) {
        BigDecimal open = outstanding(invoice);
        if (open.signum() <= 0) {
            throw new IllegalStateException("This invoice has no amount left to pay.");
        }
        if (requested == null) {
            return open;
        }
        if (requested.signum() <= 0 || requested.stripTrailingZeros().scale() > 2) {
            throw new InvalidInputException("Enter a positive amount in rupees and paise.");
        }
        if (requested.compareTo(open) > 0) {
            throw new InvalidInputException("Only Rs " + open.toPlainString() + " is outstanding on this invoice.");
        }
        return requested;
    }

    @Transactional(readOnly = true)
    public BigDecimal priceOrder(Long invoiceId, Long communityId, Long payerId, boolean staff, BigDecimal requested) {
        Invoice invoice = invoices.findByIdAndCommunityId(invoiceId, communityId)
                .orElseThrow(() -> new ResourceNotFoundException("Invoice", invoiceId));
        if (!staff && (invoice.getResident() == null || !invoice.getResident().getId().equals(payerId))) {
            throw new AccessDeniedException("You do not have permission to pay this invoice.");
        }
        return payable(invoice, requested);
    }

    @Transactional
    public PaymentOrderBridge.PaymentOrderRow open(Invoice invoice, BigDecimal amount, String gatewayOrderId, Long payerId) {
        return orders.insertOrder(
                invoice.getCommunity().getId(),
                "mnt-" + invoice.getId() + "-" + UUID.randomUUID(),
                "RAZORPAY",
                TYPE,
                invoice.getId(),
                payerId != null ? payerId : invoice.getResident().getId(),
                amount,
                gatewayOrderId,
                "INITIATED");
    }

    public PaymentOrderBridge.PaymentOrderRow pendingOrder(Invoice invoice, String gatewayOrderId) {
        return orders.findByGatewayAndGatewayOrderId("RAZORPAY", gatewayOrderId)
                .filter(o -> TYPE.equals(o.referenceType()) && invoice.getId().equals(o.referenceId()))
                .orElseThrow(() -> new PaymentVerificationException(
                        "This payment order does not belong to the selected invoice."));
    }

    @Transactional
    public BigDecimal confirm(Invoice invoice, PaymentOrderBridge.PaymentOrderRow order, String gatewayPaymentId) {
        invoices.lockForSettlement(invoice.getId());
        if ("SUCCESS".equalsIgnoreCase(order.status())) {
            return BigDecimal.ZERO;
        }
        if (order.isTerminal() || orders.existsByGatewayPaymentIdAndStatus(gatewayPaymentId, "SUCCESS")) {
            throw new PaymentVerificationException("This payment cannot be used again.");
        }
        BigDecimal before = paid(invoice.getId());
        orders.markSuccess(order.id(), gatewayPaymentId);
        apply(invoice, before.add(order.amount()), false);
        announce(invoice, order.amount(), before.add(order.amount()), order.gateway());
        publishOrderPosting(invoice, order.id(), order.communityId(), order.gateway(), order.amount());
        return order.amount();
    }

    @Transactional
    public void record(Invoice invoice, BigDecimal amount, String gateway, Long payerId) {
        invoices.lockForSettlement(invoice.getId());
        BigDecimal before = paid(invoice.getId());
        if (amount.compareTo(owed(invoice, before)) > 0) {
            throw new IllegalStateException("The invoice balance changed. Reload and try again.");
        }
        PaymentOrderBridge.PaymentOrderRow savedOrder = orders.insertOrder(
                invoice.getCommunity().getId(),
                "mnt-" + invoice.getId() + "-" + UUID.randomUUID(),
                gateway,
                TYPE,
                invoice.getId(),
                payerId != null ? payerId : invoice.getResident().getId(),
                amount,
                null,
                "SUCCESS");
        apply(invoice, before.add(amount), false);
        announce(invoice, amount, before.add(amount), gateway);
        publishOrderPosting(invoice, savedOrder.id(), savedOrder.communityId(), gateway, amount);
    }

    private void publishOrderPosting(Invoice invoice, Long orderId, Long communityId, String gateway, BigDecimal amount) {
        if (eventPublisher == null || orderId == null || communityId == null || amount == null || amount.signum() <= 0) {
            return;
        }
        String gw = gateway != null ? gateway : "RAZORPAY";
        FinancialPostingCommand.PaymentChannel channel = "MANUAL".equalsIgnoreCase(gw)
                ? FinancialPostingCommand.PaymentChannel.CASH
                : FinancialPostingCommand.PaymentChannel.BANK;
        eventPublisher.publishEvent(new FinancialPostingEvent(
                FinancialPostingCommand.builder()
                        .communityId(communityId)
                        .sourceModule(SourceModule.MAINTENANCE)
                        .sourceDocumentType(gw + "_ORDER")
                        .sourceDocumentId(orderId)
                        .postingType(FinancialPostingCommand.PostingType.PAYMENT_CAPTURED)
                        .paymentChannel(channel)
                        .baseAmount(amount)
                        .entryDate(LocalDate.now())
                        .narration("Maintenance invoice settled (" + gw + "): "
                                + (invoice.getInvoiceNumber() != null ? invoice.getInvoiceNumber() : invoice.getId()))
                        .clearReceivable(true)
                        .build()));
    }

    private void announce(Invoice invoice, BigDecimal received, BigDecimal ledger, String mode) {
        if (receipts != null) {
            receipts.received(invoice, received, owed(invoice, ledger), ledger, mode);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void refresh(Long invoiceId) {
        invoices.lockForSettlement(invoiceId).ifPresent(invoice -> apply(invoice, paid(invoiceId), true));
    }

    private void apply(Invoice invoice, BigDecimal ledger, boolean announce) {
        if (PAID.equalsIgnoreCase(invoice.getStatus()) || ledger.signum() <= 0) {
            return;
        }
        String before = invoice.getStatus();
        if (ledger.compareTo(orZero(invoice.getTotalAmount())) >= 0) {
            invoice.setStatus(PAID);
            invoice.setPaidAt(LocalDateTime.now());
        } else {
            invoice.setStatus(PARTIAL);
        }
        invoices.save(invoice);
        if (announce && !invoice.getStatus().equalsIgnoreCase(before)) {
            announce(invoice, null, ledger, null);
        }
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }
}
