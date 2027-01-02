package com.manacommunity.api.cfbos.accounting.dto;

import com.manacommunity.api.cfbos.shared.enums.SourceModule;
import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

import java.math.BigDecimal;
import java.time.LocalDate;

@Value
@Builder
@Jacksonized
public class FinancialPostingCommand {

    public enum PostingType {
        RECEIVABLE_INVOICE_ISSUED,
        PAYMENT_CAPTURED,
        PAYABLE_INVOICE_ISSUED,
        PAYABLE_INVOICE_PAID,
        EXPENSE_INCURRED,
        EXPENSE_PAID,
        PAYMENT_REVERSED,
        RECEIVABLE_CREDIT_NOTE,
        COD_REMITTED_TO_OFFICE,
        CASH_DEPOSITED_TO_BANK,
        PARTNER_COMMISSION_ACCRUED,
        VENDOR_SETTLEMENT_ACCRUED,
        KITTY_CONTRIBUTION_RECORDED,
        KITTY_PAYOUT_RECORDED,
        PAYROLL_ACCRUED,
        PAYROLL_PAID
    }

    public enum PaymentChannel {
        BANK,
        CASH,
        COD_RIDER,
        PARTNER_RECEIVABLE
    }

    Long communityId;
    SourceModule sourceModule;
    String sourceDocumentType;
    Long sourceDocumentId;
    PostingType postingType;
    @Builder.Default
    PaymentChannel paymentChannel = PaymentChannel.BANK;
    BigDecimal baseAmount;
    @Builder.Default
    BigDecimal taxAmount = BigDecimal.ZERO;
    @Builder.Default
    BigDecimal feeAmount = BigDecimal.ZERO;
    @Builder.Default
    BigDecimal withholdingTaxAmount = BigDecimal.ZERO;
    LocalDate entryDate;
    String narration;
    Long costCenterId;
    Long fundId;
    @Builder.Default
    boolean clearReceivable = false;
    PayrollAmounts payroll;
    @Builder.Default
    boolean creditWalletLiability = false;

    public record PayrollAmounts(BigDecimal gross, BigDecimal employerPf, BigDecimal employerEsi,
                                 BigDecimal pf, BigDecimal esi, BigDecimal professionalTax, BigDecimal tds,
                                 BigDecimal netPay, BigDecimal reimbursements) {
        public BigDecimal salaryPayable() {
            return nz(netPay).subtract(nz(reimbursements));
        }

        public BigDecimal salaryCost() {
            return nz(gross).add(nz(employerPf)).add(nz(employerEsi));
        }

        public static BigDecimal nz(BigDecimal v) {
            return v == null ? BigDecimal.ZERO : v;
        }
    }
}
