package com.manacommunity.api.finance.office;

import com.manacommunity.api.finance.service.CommunityWalletBridge;
import com.manacommunity.api.finance.service.InvoiceSettlementService;
import com.manacommunity.api.model.Invoice;
import com.manacommunity.api.repository.InvoiceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;

/** Money a resident has paid in advance is set against their unpaid invoices, oldest first. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdvanceSetOffService {

    private final CommunityWalletBridge walletService;
    private final InvoiceRepository invoices;
    private final InvoiceSettlementService settlement;
    private final CommunityBillingSettingsRepository settings;

    public record Result(int residents, int invoices, BigDecimal applied) {
    }

    @Scheduled(cron = "${app.finance.advance-set-off-cron:0 45 7 * * *}")
    public void applyWhereSwitchedOn() {
        for (CommunityBillingSettings s : settings.findByAutoUseAdvanceTrue()) {
            try {
                apply(s.getCommunityId());
            } catch (RuntimeException e) {
                log.warn("Advances for community {} could not be set off", s.getCommunityId(), e);
            }
        }
    }

    @Transactional
    public Result apply(Long communityId) {
        int residents = 0;
        int touched = 0;
        BigDecimal applied = BigDecimal.ZERO;
        for (CommunityWalletBridge.WalletView wallet : walletService.findPositiveWallets(communityId)) {
            Long residentId = wallet.residentId();
            List<Invoice> open = invoices.findUnpaidByResident(communityId, residentId).stream()
                    .sorted(Comparator.comparing(Invoice::getDueDate))
                    .toList();
            BigDecimal balance = walletService.getBalance(residentId, communityId);
            boolean any = false;
            for (Invoice invoice : open) {
                if (balance.signum() <= 0) {
                    break;
                }
                BigDecimal owed = settlement.outstanding(invoice);
                BigDecimal amount = owed.min(balance);
                if (amount.signum() <= 0) {
                    continue;
                }
                walletService.payInvoicePortion(residentId, communityId, invoice.getId(), amount);
                settlement.record(invoice, amount, "WALLET", residentId);
                balance = balance.subtract(amount);
                applied = applied.add(amount);
                touched++;
                any = true;
            }
            if (any) {
                residents++;
            }
        }
        return new Result(residents, touched, applied);
    }
}
