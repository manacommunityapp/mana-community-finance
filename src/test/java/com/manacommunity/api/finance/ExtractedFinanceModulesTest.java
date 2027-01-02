package com.manacommunity.api.finance;

import com.manacommunity.api.finance.controller.FDController;
import com.manacommunity.api.finance.controller.GoldController;
import com.manacommunity.api.finance.controller.LoanController;
import com.manacommunity.api.finance.controller.MutualFundController;
import com.manacommunity.api.finance.office.BillingSettingsService;
import com.manacommunity.api.finance.office.CommunityBillingSettings;
import com.manacommunity.api.finance.office.CommunityBillingSettingsRepository;
import com.manacommunity.api.finance.repository.RechargeTransactionRepository;
import com.manacommunity.api.finance.service.*;
import com.manacommunity.api.model.Invoice;
import com.manacommunity.api.payments.config.RazorpayProperties;
import com.manacommunity.api.payments.exception.PaymentVerificationException;
import com.manacommunity.api.repository.InvoiceRepository;
import com.manacommunity.common.exception.InvalidInputException;
import com.manacommunity.common.model.Community;
import com.manacommunity.common.user.model.AppUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ExtractedFinanceModulesTest {

    @Mock private InvoiceRepository invoiceRepository;
    @Mock private PaymentOrderBridge paymentOrderBridge;
    @Mock private CommunityBillingSettingsRepository billingSettingsRepository;
    @Mock private RechargeTransactionRepository rechargeTransactionRepository;
    @Mock private ObjectProvider<org.springframework.jdbc.core.JdbcTemplate> jdbcProvider;

    @Test
    void invoiceSettlementCalculatesReceivedOwedAndPayable() {
        Invoice invoice = Invoice.builder()
                .id(10L)
                .totalAmount(new BigDecimal("2500.00"))
                .status("PARTIAL")
                .build();
        when(paymentOrderBridge.paidForInvoice(10L)).thenReturn(new BigDecimal("1000.00"));

        InvoiceSettlementService service = new InvoiceSettlementService(invoiceRepository, paymentOrderBridge);
        assertEquals(new BigDecimal("1500.00"), service.outstanding(invoice));
        assertEquals(new BigDecimal("500.00"), service.payable(invoice, new BigDecimal("500.00")));
        assertThrows(InvalidInputException.class, () -> service.payable(invoice, new BigDecimal("2000.00")));
    }

    @Test
    void arrearsReportGroupsOpenBalancesIntoAgingBuckets() {
        Community community = Community.builder().id(1L).name("Emperia").build();
        AppUser resident = AppUser.builder().id(42L).fullName("Priya").flatNo("A-101").community(community).build();
        Invoice overdue = Invoice.builder()
                .id(101L)
                .resident(resident)
                .community(community)
                .totalAmount(new BigDecimal("3000.00"))
                .dueDate(LocalDate.of(2026, 10, 1))
                .generatedAt(LocalDateTime.of(2026, 9, 15, 10, 0))
                .status("OVERDUE")
                .build();

        ArrearsReport.Report report = ArrearsReport.of(List.of(overdue), java.util.Map.of(101L, new BigDecimal("500.00")),
                LocalDate.of(2026, 11, 15));
        assertEquals(new BigDecimal("2500.00"), report.totalOutstanding());
        assertEquals(new BigDecimal("2500.00"), report.totalOverdue());
        assertEquals(1, report.rows().size());
        assertEquals(new BigDecimal("2500.00"), report.rows().get(0).days31To60());
    }

    @Test
    void billingSettingsValidatesUpiAndLateFee() {
        Community community = Community.builder().id(7L).name("Emperia").build();
        AppUser admin = AppUser.builder().id(1L).fullName("Admin").role("COMMUNITY_ADMIN").community(community).build();
        BillingSettingsService service = new BillingSettingsService(billingSettingsRepository);

        BillingSettingsService.Input badUpi = new BillingSettingsService.Input(
                "Emperia", "Road 1", null, null, "not-a-upi",
                false, false, "FIXED", new BigDecimal("100.00"), 5, null, 15);
        assertThrows(InvalidInputException.class, () -> service.save(admin, badUpi));

        when(billingSettingsRepository.findById(7L)).thenReturn(Optional.empty());
        when(billingSettingsRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        BillingSettingsService.Input valid = new BillingSettingsService.Input(
                "Emperia", "Road 1", null, "Pay online", "society@okaxis",
                true, true, "FIXED", new BigDecimal("100.00"), 5, null, 15);
        CommunityBillingSettings saved = service.save(admin, valid);
        assertEquals("society@okaxis", saved.getUpiId());
        assertTrue(saved.isAutoUseAdvance());
    }

    @Test
    void walletBridgeVerifiesRazorpaySignatureFailClosed() throws Exception {
        RazorpayProperties props = new RazorpayProperties();
        props.setKeySecret("");
        CommunityWalletBridge unconfigured = new CommunityWalletBridge(jdbcProvider, props);
        assertThrows(PaymentVerificationException.class,
                () -> unconfigured.requireVerifiedGatewaySignature("order_1", "pay_1", "sig"));

        props.setKeySecret("super_secret_key");
        CommunityWalletBridge configured = new CommunityWalletBridge(jdbcProvider, props);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("super_secret_key".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal("order_1|pay_1".getBytes(StandardCharsets.UTF_8)));

        assertDoesNotThrow(() -> configured.requireVerifiedGatewaySignature("order_1", "pay_1", sig));
        assertThrows(PaymentVerificationException.class,
                () -> configured.requireVerifiedGatewaySignature("order_1", "pay_1", "tampered"));
    }

    @Test
    void consumerFinanceStubsAndRechargeCatalogRespond() {
        FDController fd = new FDController();
        assertFalse(fd.getProducts().getBody().isEmpty());
        GoldController gold = new GoldController();
        assertTrue(gold.getPrice().getBody() != null);
        LoanController loans = new LoanController();
        assertFalse(loans.getOffers().getBody().isEmpty());
        MutualFundController mf = new MutualFundController();
        assertFalse(mf.getFunds(null).getBody().isEmpty());

        RechargeService recharge = new RechargeService(rechargeTransactionRepository);
        assertEquals(5, recharge.getOperators().size());
        assertFalse(recharge.getPlans("JIO").isEmpty());
    }
}
