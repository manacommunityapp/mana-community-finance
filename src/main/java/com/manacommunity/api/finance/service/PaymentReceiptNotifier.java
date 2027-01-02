package com.manacommunity.api.finance.service;

import com.manacommunity.api.model.Invoice;
import com.manacommunity.common.email.EmailMessage;
import com.manacommunity.common.email.EmailService;
import com.manacommunity.common.user.model.AppUser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/** Tells a resident when a payment against their invoice is booked. */
@Slf4j
@Component
public class PaymentReceiptNotifier {

    @Autowired(required = false)
    private EmailService emails;

    public void received(Invoice invoice, BigDecimal received, BigDecimal balance, BigDecimal totalPaid, String mode) {
        received(invoice, received, balance);
        emailReceipt(invoice, received != null ? received : totalPaid, balance, mode);
    }

    private void emailReceipt(Invoice invoice, BigDecimal amount, BigDecimal balance, String mode) {
        AppUser resident = invoice.getResident();
        if (emails == null || resident == null || resident.getEmail() == null || resident.getEmail().isBlank()
                || amount == null || amount.signum() <= 0) {
            return;
        }
        try {
            String number = invoice.getInvoiceNumber() != null ? invoice.getInvoiceNumber() : "#" + invoice.getId();
            String body = "<p>Hello " + escape(resident.getFullName()) + ",</p><p>We received <b>&#8377;"
                    + amount.stripTrailingZeros().toPlainString()
                    + "</b> against invoice " + escape(number) + " (" + escape(mode == null ? "ONLINE" : mode) + "). "
                    + (balance.signum() <= 0 ? "The invoice is now fully paid."
                    : "&#8377;" + balance.stripTrailingZeros().toPlainString() + " is still due.")
                    + "</p><p>You can download your PDF receipt from the maintenance portal.</p>";
            emails.send(new EmailMessage(resident.getEmail(), resident.getFullName(),
                    "Payment receipt for invoice " + number, body));
        } catch (RuntimeException e) {
            log.debug("Receipt email for invoice {} skipped: {}", invoice.getId(), e.getMessage());
        }
    }

    private static String escape(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    public void received(Invoice invoice, BigDecimal received, BigDecimal balance) {
        if (invoice.getResident() == null) {
            return;
        }
        boolean settled = balance.signum() <= 0;
        String number = invoice.getInvoiceNumber() != null ? invoice.getInvoiceNumber() : "#" + invoice.getId();
        log.info("Payment receipt event for resident={} invoice={} settled={} balance={}",
                invoice.getResident().getId(), number, settled, balance);
    }
}
