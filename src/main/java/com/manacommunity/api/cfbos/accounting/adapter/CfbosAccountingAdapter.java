package com.manacommunity.api.cfbos.accounting.adapter;

import com.manacommunity.api.cfbos.accounting.dto.JournalEntryRequest;
import com.manacommunity.api.cfbos.accounting.engine.AccountingEngine;
import com.manacommunity.api.cfbos.expense.entity.CfbosExpense;
import com.manacommunity.api.cfbos.invoice.entity.CfbosInvoice;
import com.manacommunity.api.cfbos.payment.entity.CfbosPayment;
import com.manacommunity.api.cfbos.payment.entity.CfbosRefund;
import com.manacommunity.api.cfbos.shared.enums.SourceModule;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Deprecated(forRemoval = false)
@Slf4j
@Service
@RequiredArgsConstructor
public class CfbosAccountingAdapter {

    private static final String ACC_RECEIVABLE = "1200";
    private static final String ACC_REVENUE = "4000";
    private static final String ACC_PAYABLE = "2100";
    private static final String ACC_EXPENSE = "6000";
    private static final String ACC_CASH = "1100";
    private static final String ACC_WALLET_LIABILITY = "2500";

    private final AccountingEngine accountingEngine;

    @Transactional(propagation = Propagation.MANDATORY)
    public void onInvoiceRaised(CfbosInvoice invoice) {
        post(JournalEntryRequest.builder()
                .communityId(invoice.getCommunityId())
                .entryDate(invoice.getInvoiceDate())
                .narration("Invoice raised: " + invoice.getInvoiceNumber())
                .sourceModule(SourceModule.BILLING)
                .sourceDocumentType("CfbosInvoice")
                .sourceDocumentId(invoice.getId())
                .lines(List.of(
                        debit(ACC_RECEIVABLE, invoice.getTotalAmount()),
                        credit(ACC_REVENUE, invoice.getTotalAmount())))
                .build());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void onPaymentReceived(CfbosPayment payment) {
        post(JournalEntryRequest.builder()
                .entryDate(payment.getPaymentDate())
                .narration("Payment received: " + payment.getPaymentNumber())
                .sourceModule(SourceModule.PAYMENT)
                .sourceDocumentType("CfbosPayment")
                .sourceDocumentId(payment.getId())
                .lines(List.of(
                        debit(ACC_CASH, payment.getAmount()),
                        credit(ACC_RECEIVABLE, payment.getAmount())))
                .build());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void onAdvanceReceived(CfbosPayment payment) {
        post(JournalEntryRequest.builder()
                .entryDate(payment.getPaymentDate())
                .narration("Advance received: " + payment.getPaymentNumber())
                .sourceModule(SourceModule.PAYMENT)
                .sourceDocumentType("CfbosPaymentAdvance")
                .sourceDocumentId(payment.getId())
                .lines(List.of(
                        debit(ACC_CASH, payment.getAmount()),
                        credit(ACC_WALLET_LIABILITY, payment.getAmount())))
                .build());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void onExpenseApproved(CfbosExpense expense) {
        post(JournalEntryRequest.builder()
                .communityId(expense.getCommunityId())
                .entryDate(expense.getExpenseDate())
                .narration("Expense approved: " + expense.getExpenseNumber())
                .sourceModule(SourceModule.EXPENSE)
                .sourceDocumentType("CfbosExpense")
                .sourceDocumentId(expense.getId())
                .lines(List.of(
                        debit(ACC_EXPENSE, expense.getTotalAmount()),
                        credit(ACC_PAYABLE, expense.getTotalAmount())))
                .build());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void onRefundIssued(CfbosRefund refund, LocalDate refundDate) {
        post(JournalEntryRequest.builder()
                .entryDate(refundDate)
                .narration("Refund issued: " + refund.getId())
                .sourceModule(SourceModule.PAYMENT)
                .sourceDocumentType("CfbosRefund")
                .sourceDocumentId(refund.getId())
                .lines(List.of(
                        debit(ACC_RECEIVABLE, refund.getAmount()),
                        credit(ACC_CASH, refund.getAmount())))
                .build());
    }

    private void post(JournalEntryRequest req) {
        try {
            accountingEngine.createAndPostJournalEntry(req);
        } catch (Exception ex) {
            log.error("AccountingAdapter failed to post journal entry for {} {}: {}",
                    req.getSourceDocumentType(), req.getSourceDocumentId(), ex.getMessage(), ex);
            throw ex;
        }
    }

    private static JournalEntryRequest.LineRequest debit(String accountCode, BigDecimal amount) {
        return JournalEntryRequest.LineRequest.builder()
                .accountCode(accountCode).debitAmount(amount).creditAmount(BigDecimal.ZERO).build();
    }

    private static JournalEntryRequest.LineRequest credit(String accountCode, BigDecimal amount) {
        return JournalEntryRequest.LineRequest.builder()
                .accountCode(accountCode).debitAmount(BigDecimal.ZERO).creditAmount(amount).build();
    }
}
