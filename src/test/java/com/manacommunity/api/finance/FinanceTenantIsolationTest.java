package com.manacommunity.api.finance;

import com.manacommunity.api.billing.model.CommunityInvoice;
import com.manacommunity.api.billing.repository.CommunityInvoiceItemRepository;
import com.manacommunity.api.billing.repository.CommunityInvoiceRepository;
import com.manacommunity.api.cfbos.invoice.engine.InvoiceEngine;
import com.manacommunity.api.cfbos.invoice.entity.CfbosInvoice;
import com.manacommunity.api.cfbos.invoice.repository.CfbosInvoiceRepository;
import com.manacommunity.api.cfbos.invoice.service.InvoiceService;
import com.manacommunity.api.model.Invoice;
import com.manacommunity.api.repository.ExpenseRepository;
import com.manacommunity.api.repository.InvoiceRepository;
import com.manacommunity.api.service.BillingService;
import com.manacommunity.common.exception.UnauthorizedActionException;
import com.manacommunity.common.model.Community;
import com.manacommunity.common.user.repository.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FinanceTenantIsolationTest {

    @Mock InvoiceEngine invoiceEngine;
    @Mock CfbosInvoiceRepository cfbosInvoiceRepo;
    @Mock CommunityInvoiceRepository communityInvoiceRepo;
    @Mock CommunityInvoiceItemRepository communityInvoiceItemRepo;
    @Mock ExpenseRepository expenseRepo;
    @Mock InvoiceRepository invoiceRepo;
    @Mock AppUserRepository appUserRepo;

    @Test
    void cfbosAndCommunityAndBillingInvoicesRejectCrossCommunityAccess() {
        CfbosInvoice cfbosInv = CfbosInvoice.builder().id(1L).communityId(200L).build();
        when(cfbosInvoiceRepo.findById(1L)).thenReturn(Optional.of(cfbosInv));
        InvoiceService cfbosSvc = new InvoiceService(invoiceEngine, cfbosInvoiceRepo);
        assertThatThrownBy(() -> cfbosSvc.getInvoiceById(1L, 100L, false))
                .isInstanceOf(UnauthorizedActionException.class);

        CommunityInvoice commInv = CommunityInvoice.builder()
                .id(2L).communityId(200L).invoiceNumber("INV-2").responsiblePartyId(999L).build();
        when(communityInvoiceRepo.findByInvoiceNumber("INV-2")).thenReturn(Optional.of(commInv));
        when(communityInvoiceRepo.findById(2L)).thenReturn(Optional.of(commInv));
        var commSvc = new com.manacommunity.api.billing.service.InvoiceService(communityInvoiceRepo, communityInvoiceItemRepo);
        assertThatThrownBy(() -> commSvc.getInvoiceByNumber("INV-2", 100L, 50L, false))
                .isInstanceOf(UnauthorizedActionException.class);
        assertThatThrownBy(() -> commSvc.applyAdjustment(2L, BigDecimal.TEN, "adj", 100L, false))
                .isInstanceOf(UnauthorizedActionException.class);

        Invoice billInv = Invoice.builder()
                .id(3L)
                .community(Community.builder().id(200L).name("C2").type("APARTMENT").active(true).build())
                .build();
        when(invoiceRepo.findById(3L)).thenReturn(Optional.of(billInv));
        BillingService billingSvc = new BillingService(expenseRepo, invoiceRepo, appUserRepo);
        assertThatThrownBy(() -> billingSvc.markAsPaid(3L, 100L, false))
                .isInstanceOf(UnauthorizedActionException.class);
    }
}
