package com.manacommunity.api.cfbos.treasury.service;

import com.manacommunity.api.billing.enums.PaymentMode;
import com.manacommunity.api.billing.model.CommunityPaymentTransaction;
import com.manacommunity.api.billing.repository.CommunityPaymentTransactionRepository;
import com.manacommunity.api.cfbos.treasury.dto.BankStatementUploadResponse;
import com.manacommunity.api.cfbos.treasury.entity.BankStatementTransaction;
import com.manacommunity.api.cfbos.treasury.enums.ReconciliationStatus;
import com.manacommunity.api.cfbos.treasury.parser.Camt053BankStatementParser;
import com.manacommunity.api.cfbos.treasury.parser.CsvBankStatementParser;
import com.manacommunity.api.cfbos.treasury.parser.Mt940BankStatementParser;
import com.manacommunity.api.cfbos.treasury.repository.BankStatementTransactionRepository;
import com.manacommunity.common.model.Community;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class BankStatementReconciliationService {

    /** A flat pays the same amount every month, so flat and amount only identify a payment near its own date. */
    private static final int FLAT_MATCH_DAYS = 7;
    /** Shorter references turn up inside unrelated numbers. */
    private static final int MIN_REFERENCE_LENGTH = 6;
    /** Modes that reach the bank as their own credit. Card and gateway money arrives as one bulk settlement. */
    private static final Set<PaymentMode> DIRECT_CREDITS =
            EnumSet.of(PaymentMode.UPI, PaymentMode.NET_BANKING, PaymentMode.BANK_TRANSFER, PaymentMode.CHEQUE);

    private final Mt940BankStatementParser mt940Parser;
    private final Camt053BankStatementParser camt053Parser;
    private final BankStatementTransactionRepository transactionRepository;
    private final CommunityPaymentTransactionRepository paymentRepository;

    @Autowired(required = false)
    private CsvBankStatementParser csvParser;

    @Transactional
    public BankStatementUploadResponse processStatement(String content, String filename, Community community) {
        List<BankStatementTransaction> parsed;
        if (filename.toLowerCase().endsWith(".xml")) {
            parsed = camt053Parser.parse(content, community);
        } else {
            parsed = mt940Parser.parse(content, community);
        }
        return processParsedTransactions(parsed, community);
    }

    @Transactional
    public BankStatementUploadResponse processCsv(String content, CsvBankStatementParser.Mapping mapping,
                                                  Community community) {
        CsvBankStatementParser parser = csvParser != null ? csvParser : new CsvBankStatementParser();
        return processParsedTransactions(parser.parse(content, mapping, community), community);
    }

    private BankStatementUploadResponse processParsedTransactions(List<BankStatementTransaction> parsed,
                                                               Community community) {

        Long communityId = community != null ? community.getId() : null;
        List<BankStatementTransaction> earlier = communityId != null
                ? transactionRepository.findByCommunityId(communityId) : List.of();
        List<BankStatementTransaction> fresh = notImportedBefore(parsed, earlier);

        Set<Long> usedPayments = new HashSet<>();
        for (BankStatementTransaction old : earlier) {
            boolean matched = old.getStatus() == ReconciliationStatus.MATCHED_AUTO
                    || old.getStatus() == ReconciliationStatus.MATCHED_MANUAL;
            if (matched && old.getMatchedPaymentId() != null) usedPayments.add(old.getMatchedPaymentId());
        }
        List<CommunityPaymentTransaction> payments = communityId == null ? List.of()
                : paymentRepository.findByCommunityId(communityId).stream()
                        .filter(p -> "SUCCESS".equalsIgnoreCase(p.getStatus())).toList();

        BigDecimal totalCr = BigDecimal.ZERO;
        BigDecimal totalDr = BigDecimal.ZERO;
        int autoMatched = 0;

        for (BankStatementTransaction tx : fresh) {
            if ("CR".equalsIgnoreCase(tx.getEntryType())) {
                totalCr = totalCr.add(tx.getAmount());
            } else {
                totalDr = totalDr.add(tx.getAmount());
            }

            CommunityPaymentTransaction payment = onlyPaymentFor(tx, payments, usedPayments);
            if (payment != null) {
                usedPayments.add(payment.getId());
                tx.setMatchedPaymentId(payment.getId());
                tx.setMatchedInvoiceId(payment.getInvoiceId());
                tx.setStatus(ReconciliationStatus.MATCHED_AUTO);
                tx.setConfidenceScore(0.95);
                autoMatched++;
            } else {
                tx.setStatus(ReconciliationStatus.UNMATCHED);
            }
        }

        transactionRepository.saveAll(fresh);

        List<String> notes = new ArrayList<>();
        notes.add("Successfully parsed " + fresh.size() + " statement lines.");
        if (autoMatched > 0) {
            notes.add("Auto-matched " + autoMatched + " transactions to a recorded payment.");
        }
        int skipped = parsed.size() - fresh.size();
        if (skipped > 0) {
            notes.add(skipped + " lines were already imported earlier and were skipped.");
        }

        return BankStatementUploadResponse.builder()
                .totalParsed(fresh.size())
                .autoMatchedCount(autoMatched)
                .unmatchedCount(fresh.size() - autoMatched)
                .totalCreditAmount(totalCr)
                .totalDebitAmount(totalDr)
                .parsingNotes(notes)
                .build();
    }

    /**
     * The one unused payment this credit can be, or null. A flat number alone says who may have paid, not
     * that a payment was recorded, and when two payments fit a person has to choose.
     */
    private static CommunityPaymentTransaction onlyPaymentFor(BankStatementTransaction tx,
                                                              List<CommunityPaymentTransaction> payments, Set<Long> used) {
        if (!"CR".equalsIgnoreCase(tx.getEntryType()) || tx.getAmount() == null || tx.getAmount().signum() <= 0) return null;
        List<CommunityPaymentTransaction> sameAmount = payments.stream()
                .filter(p -> !used.contains(p.getId()))
                .filter(p -> p.getAmount() != null && p.getAmount().compareTo(tx.getAmount()) == 0)
                .toList();

        String text = upper(tx.getReferenceNumber()) + " " + upper(tx.getNarration());
        List<CommunityPaymentTransaction> found = sameAmount.stream()
                .filter(p -> names(text, p.getGatewayRef()) || names(text, p.getTransactionRef()))
                .toList();
        if (found.isEmpty()) {
            String flat = flatKey(tx.getDetectedFlatNumber());
            found = flat.isEmpty() ? List.of() : sameAmount.stream()
                    .filter(p -> p.getPaymentMode() != null && DIRECT_CREDITS.contains(p.getPaymentMode()))
                    .filter(p -> flat.equals(flatKey(p.getFlatNumber()))
                            || flat.equals(flatKey(upper(p.getTower()) + upper(p.getFlatNumber()))))
                    .filter(p -> p.getPaymentDate() != null && near(p.getPaymentDate().toLocalDate(), tx.getTransactionDate()))
                    .toList();
        }
        return found.size() == 1 ? found.get(0) : null;
    }

    /** Lines are counted, not just looked up: two identical credits in one statement are both real money. */
    private static List<BankStatementTransaction> notImportedBefore(List<BankStatementTransaction> parsed,
                                                                    List<BankStatementTransaction> earlier) {
        Map<String, Integer> imported = new HashMap<>();
        for (BankStatementTransaction old : earlier) imported.merge(fingerprint(old), 1, Integer::sum);
        List<BankStatementTransaction> fresh = new ArrayList<>();
        for (BankStatementTransaction tx : parsed) {
            String key = fingerprint(tx);
            int left = imported.getOrDefault(key, 0);
            if (left > 0) imported.put(key, left - 1);
            else fresh.add(tx);
        }
        return fresh;
    }

    private static String fingerprint(BankStatementTransaction tx) {
        return tx.getTransactionDate() + "|" + tx.getEntryType()
                + "|" + (tx.getAmount() == null ? "" : tx.getAmount().stripTrailingZeros().toPlainString())
                + "|" + upper(tx.getReferenceNumber()) + "|" + upper(tx.getNarration());
    }

    private static boolean names(String text, String reference) {
        String ref = upper(reference);
        return ref.length() >= MIN_REFERENCE_LENGTH && text.contains(ref);
    }

    private static boolean near(LocalDate paid, LocalDate credited) {
        return credited != null && Math.abs(ChronoUnit.DAYS.between(paid, credited)) <= FLAT_MATCH_DAYS;
    }

    private static String flatKey(String flat) {
        return upper(flat).replaceAll("[^A-Z0-9]", "");
    }

    private static String upper(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    public List<BankStatementTransaction> getUnmatchedTransactions(Long communityId) {
        return transactionRepository.findByCommunityIdAndStatus(communityId, ReconciliationStatus.UNMATCHED);
    }
}
