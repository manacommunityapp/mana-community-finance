package com.manacommunity.api.cfbos.treasury;

import com.manacommunity.api.billing.enums.PaymentMode;
import com.manacommunity.api.billing.model.CommunityPaymentTransaction;
import com.manacommunity.api.billing.repository.CommunityPaymentTransactionRepository;
import com.manacommunity.api.cfbos.treasury.dto.BankStatementUploadResponse;
import com.manacommunity.api.cfbos.treasury.entity.BankStatementTransaction;
import com.manacommunity.api.cfbos.treasury.enums.ReconciliationStatus;
import com.manacommunity.api.cfbos.treasury.parser.Camt053BankStatementParser;
import com.manacommunity.api.cfbos.treasury.parser.Mt940BankStatementParser;
import com.manacommunity.api.cfbos.treasury.repository.BankStatementTransactionRepository;
import com.manacommunity.api.cfbos.treasury.service.BankStatementReconciliationService;
import com.manacommunity.common.model.Community;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BankStatementReconciliationServiceTest {

    private final BankStatementTransactionRepository lines = mock(BankStatementTransactionRepository.class);
    private final CommunityPaymentTransactionRepository payments = mock(CommunityPaymentTransactionRepository.class);
    private final BankStatementReconciliationService service = new BankStatementReconciliationService(
            new Mt940BankStatementParser(), new Camt053BankStatementParser(), lines, payments);
    private final List<BankStatementTransaction> stored = new ArrayList<>();
    private Community community;

    @BeforeEach
    void setUp() {
        community = new Community();
        community.setId(1L);
        when(lines.findByCommunityId(1L)).thenAnswer(i -> new ArrayList<>(stored));
        when(lines.saveAll(anyList())).thenAnswer(i -> { stored.addAll(i.getArgument(0)); return i.getArgument(0); });
    }

    private static String line(String date, String type, String amount, String ref, String narration) {
        return ":61:" + date + type + amount + "NTRF//" + ref + "\n:86:" + narration + "\n";
    }

    private static CommunityPaymentTransaction payment(long id, String amount, String date, String utr) {
        return CommunityPaymentTransaction.builder().id(id).communityId(1L).invoiceId(id + 100).transactionRef("PAY-X-" + id)
                .flatNumber("101").tower("A").amount(new BigDecimal(amount)).paymentMode(PaymentMode.UPI)
                .status("SUCCESS").gatewayRef(utr).paymentDate(LocalDate.parse(date).atTime(10, 0)).build();
    }

    private BankStatementUploadResponse upload(String content) {
        return service.processStatement(content, "statement.sta", community);
    }

    @Test
    void aFlatNumberWithNoRecordedPaymentIsNotAMatch() {
        when(payments.findByCommunityId(1L)).thenReturn(List.of());
        assertThat(upload(line("261205", "C", "3500,00", "UTR900001", "MAINT A-101")).getAutoMatchedCount()).isZero();
        assertThat(stored).singleElement().satisfies(tx -> {
            assertThat(tx.getDetectedFlatNumber()).isEqualTo("A-101");
            assertThat(tx.getStatus()).isEqualTo(ReconciliationStatus.UNMATCHED);
        });
    }

    @Test
    void identicalMonthlyAmountsMatchThePaymentOfThatMonth() {
        when(payments.findByCommunityId(1L)).thenReturn(List.of(
                payment(1, "3500.00", "2026-11-05", null), payment(2, "3500.00", "2026-12-05", null)));
        upload(line("261206", "C", "3500,00", "UTR900001", "MAINT A-101"));
        assertThat(stored.get(0).getMatchedPaymentId()).isEqualTo(2L);
        assertThat(stored.get(0).getMatchedInvoiceId()).isEqualTo(102L);
    }

    @Test
    void twoPaymentsThatBothFitAreLeftForAPerson() {
        when(payments.findByCommunityId(1L)).thenReturn(List.of(
                payment(1, "3500.00", "2026-12-04", null), payment(2, "3500.00", "2026-12-05", null)));
        assertThat(upload(line("261206", "C", "3500,00", "UTR900001", "MAINT A-101")).getUnmatchedCount()).isEqualTo(1);
    }

    @Test
    void theBankReferenceDecidesBetweenThem() {
        when(payments.findByCommunityId(1L)).thenReturn(List.of(
                payment(1, "3500.00", "2026-12-04", "UTR900001"), payment(2, "3500.00", "2026-12-05", "UTR900002")));
        upload(line("261206", "C", "3500,00", "UTR900002", "MAINT A-101"));
        assertThat(stored.get(0).getMatchedPaymentId()).isEqualTo(2L);
    }

    @Test
    void onePaymentIsNeverUsedForTwoCredits() {
        when(payments.findByCommunityId(1L)).thenReturn(List.of(payment(1, "3500.00", "2026-12-05", null)));
        upload(line("261205", "C", "3500,00", "UTR900001", "MAINT A-101"));
        assertThat(upload(line("261206", "C", "3500,00", "UTR900002", "MAINT A-101")).getAutoMatchedCount()).isZero();
    }

    @Test
    void aDebitNamingAFlatAndAPartialPaymentAreNotMatched() {
        when(payments.findByCommunityId(1L)).thenReturn(List.of(payment(1, "3500.00", "2026-12-05", null)));
        BankStatementUploadResponse result = upload(line("261205", "D", "3500,00", "UTR900001", "REFUND A-101")
                + line("261205", "C", "2000,00", "UTR900002", "MAINT A-101"));
        assertThat(result.getAutoMatchedCount()).isZero();
        assertThat(result.getUnmatchedCount()).isEqualTo(2);
    }

    @Test
    void uploadingTheSameStatementAgainAddsNothingButTwinLinesAreBothKept() {
        when(payments.findByCommunityId(1L)).thenReturn(List.of());
        String twins = line("261205", "C", "500,00", "CASHDEP", "GUEST") + line("261205", "C", "500,00", "CASHDEP", "GUEST");
        assertThat(upload(twins).getTotalParsed()).isEqualTo(2);
        BankStatementUploadResponse again = upload(twins);
        assertThat(again.getTotalParsed()).isZero();
        assertThat(again.getTotalCreditAmount()).isEqualByComparingTo("0");
        assertThat(stored).hasSize(2);
    }
}
