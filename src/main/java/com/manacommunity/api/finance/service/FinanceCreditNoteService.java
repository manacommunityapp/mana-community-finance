package com.manacommunity.api.finance.service;

import com.manacommunity.api.cfbos.accounting.dto.FinancialPostingCommand;
import com.manacommunity.api.cfbos.accounting.event.FinancialPostingEvent;
import com.manacommunity.api.cfbos.shared.enums.SourceModule;
import com.manacommunity.api.finance.entity.FinanceInvoice;
import com.manacommunity.api.finance.repository.FinanceInvoiceRepository;
import com.manacommunity.api.model.Invoice;
import com.manacommunity.api.repository.InvoiceRepository;
import com.manacommunity.common.exception.ResourceNotFoundException;
import com.manacommunity.api.finance.dto.FinanceCreditNoteDto;
import com.manacommunity.api.finance.entity.FinanceCreditNote;
import com.manacommunity.api.finance.entity.FinanceLineItem;
import com.manacommunity.api.finance.repository.FinanceCreditNoteRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** Business logic for customer credit notes (Income → Credit Notes menu). */
@Service
@RequiredArgsConstructor
public class FinanceCreditNoteService {

    private static final String CODE_PREFIX = "CN";

    private final FinanceCreditNoteRepository repo;

    @Autowired(required = false)
    private FinanceInvoiceRepository financeInvoiceRepository;

    @Autowired(required = false)
    private InvoiceRepository invoiceRepository;

    @Autowired(required = false)
    private AccountingFreezeChecker accountingFreezeChecker;

    @Autowired(required = false)
    private ApplicationEventPublisher eventPublisher;

    @Transactional(readOnly = true)
    public List<FinanceCreditNoteDto> getAll(String status) {
        List<FinanceCreditNote> docs = (status != null && !status.isBlank())
                ? repo.findByStatusOrderByDocDateDesc(status)
                : repo.findAllByOrderByDocDateDesc();
        return docs.stream().map(this::toDto).toList();
    }

    @Transactional(readOnly = true)
    public FinanceCreditNoteDto get(Long id) {
        return toDto(require(id));
    }

    @Transactional
    public FinanceCreditNoteDto create(FinanceCreditNoteDto dto) {
        FinanceCreditNote doc = FinanceCreditNote.builder()
                .code(dto.getCode())
                .status(dto.getStatus())
                .customerId(dto.getCustomerId())
                .customerName(dto.getCustomerName())
                .docDate(dto.getDocDate() != null ? dto.getDocDate() : LocalDate.now())
                .dueDate(dto.getDueDate())
                .notes(dto.getNotes())
                .terms(dto.getTerms())
                .taxInclusive(dto.isTaxInclusive())
                .currency(dto.getCurrency())
                .subtotal(dto.getSubtotal())
                .discount(dto.getDiscount())
                .tax(dto.getTax())
                .otherCharges(dto.getOtherCharges())
                .grandTotal(dto.getGrandTotal())
                .lines(new ArrayList<>())
                .build();
        applyLines(doc, dto);

        FinanceCreditNote saved = repo.save(doc);
        if (saved.getCode() == null || saved.getCode().isBlank()) {
            saved.setCode(CODE_PREFIX + "/" + String.format("%03d", saved.getId()));
            saved = repo.save(saved);
        }
        return toDto(saved);
    }

    @Transactional
    public FinanceCreditNoteDto update(Long id, FinanceCreditNoteDto dto) {
        FinanceCreditNote doc = require(id);
        doc.setStatus(dto.getStatus());
        doc.setCustomerId(dto.getCustomerId());
        doc.setCustomerName(dto.getCustomerName());
        if (dto.getDocDate() != null) doc.setDocDate(dto.getDocDate());
        doc.setDueDate(dto.getDueDate());
        doc.setNotes(dto.getNotes());
        doc.setTerms(dto.getTerms());
        doc.setTaxInclusive(dto.isTaxInclusive());
        doc.setCurrency(dto.getCurrency());
        doc.setSubtotal(dto.getSubtotal());
        doc.setDiscount(dto.getDiscount());
        doc.setTax(dto.getTax());
        doc.setOtherCharges(dto.getOtherCharges());
        doc.setGrandTotal(dto.getGrandTotal());
        if (dto.getCode() != null && !dto.getCode().isBlank()) doc.setCode(dto.getCode());
        doc.getLines().clear();
        applyLines(doc, dto);
        return toDto(repo.save(doc));
    }

    @Transactional
    public void delete(Long id) {
        if (!repo.existsById(id)) throw new ResourceNotFoundException("FinanceCreditNote", id);
        repo.deleteById(id);
    }

    @Transactional
    public FinanceCreditNoteDto applyToInvoice(Long creditNoteId, Long invoiceId, Long communityId) {
        FinanceCreditNote cn = require(creditNoteId);
        if (accountingFreezeChecker != null && communityId != null) {
            accountingFreezeChecker.assertNotFrozen(communityId, LocalDate.now());
        }
        BigDecimal creditAmount = cn.getGrandTotal() != null ? cn.getGrandTotal() : BigDecimal.ZERO;
        if (creditAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Credit note grandTotal must be positive.");
        }

        boolean adjusted = false;
        if (financeInvoiceRepository != null && invoiceId != null) {
            var optFi = financeInvoiceRepository.findById(invoiceId);
            if (optFi.isPresent()) {
                FinanceInvoice fi = optFi.get();
                BigDecimal current = fi.getGrandTotal() != null ? fi.getGrandTotal() : BigDecimal.ZERO;
                BigDecimal updatedTotal = current.subtract(creditAmount).max(BigDecimal.ZERO);
                fi.setGrandTotal(updatedTotal);
                if (updatedTotal.compareTo(BigDecimal.ZERO) == 0) {
                    fi.setStatus("Paid");
                }
                financeInvoiceRepository.save(fi);
                adjusted = true;
            }
        }
        if (!adjusted && invoiceRepository != null && invoiceId != null) {
            Invoice inv = communityId != null
                    ? invoiceRepository.findByIdAndCommunityId(invoiceId, communityId)
                            .orElseThrow(() -> new ResourceNotFoundException("Invoice", invoiceId))
                    : invoiceRepository.findById(invoiceId)
                            .orElseThrow(() -> new ResourceNotFoundException("Invoice", invoiceId));
            BigDecimal current = inv.getTotalAmount() != null ? inv.getTotalAmount() : BigDecimal.ZERO;
            BigDecimal updatedTotal = current.subtract(creditAmount).max(BigDecimal.ZERO);
            inv.setTotalAmount(updatedTotal);
            if (updatedTotal.compareTo(BigDecimal.ZERO) == 0) {
                inv.setStatus("PAID");
                inv.setPaidAt(LocalDateTime.now());
            }
            invoiceRepository.save(inv);
            adjusted = true;
        }
        if (!adjusted && invoiceId != null) {
            throw new ResourceNotFoundException("Invoice", invoiceId);
        }

        cn.setStatus("Applied");
        FinanceCreditNote saved = repo.save(cn);
        if (eventPublisher != null && saved.getId() != null && communityId != null) {
            LocalDate entryDate = saved.getDocDate() != null ? saved.getDocDate() : LocalDate.now();
            eventPublisher.publishEvent(new FinancialPostingEvent(FinancialPostingCommand.builder()
                    .communityId(communityId)
                    .sourceModule(SourceModule.BILLING)
                    .sourceDocumentType("FINANCE_CREDIT_NOTE")
                    .sourceDocumentId(saved.getId())
                    .postingType(FinancialPostingCommand.PostingType.RECEIVABLE_CREDIT_NOTE)
                    .baseAmount(saved.getGrandTotal())
                    .entryDate(entryDate)
                    .narration("Credit Note " + saved.getCode() + " adjustment")
                    .build()));
        }
        return toDto(saved);
    }

    // ── Mapping ──────────────────────────────────────────────────────────────

    private FinanceCreditNote require(Long id) {
        return repo.findById(id).orElseThrow(() -> new ResourceNotFoundException("FinanceCreditNote", id));
    }

    private void applyLines(FinanceCreditNote doc, FinanceCreditNoteDto dto) {
        if (dto.getItems() == null) return;
        for (FinanceCreditNoteDto.Line l : dto.getItems()) {
            boolean empty = (l.getItem() == null || l.getItem().isBlank())
                    && (l.getQty() == null || l.getQty() == 0);
            if (empty) continue;
            doc.getLines().add(FinanceLineItem.builder()
                    .item(l.getItem())
                    .description(l.getDescription())
                    .qty(l.getQty() != null ? l.getQty() : 0)
                    .cost(l.getCost() != null ? l.getCost() : BigDecimal.ZERO)
                    .disc(l.getDisc() != null ? l.getDisc() : BigDecimal.ZERO)
                    .tax(l.getTax() != null ? l.getTax() : BigDecimal.ZERO)
                    .lineTotal(l.getLineTotal() != null ? l.getLineTotal() : BigDecimal.ZERO)
                    .build());
        }
    }

    private FinanceCreditNoteDto toDto(FinanceCreditNote d) {
        return FinanceCreditNoteDto.builder()
                .id(d.getId())
                .code(d.getCode())
                .status(d.getStatus())
                .customerId(d.getCustomerId())
                .customerName(d.getCustomerName())
                .docDate(d.getDocDate())
                .dueDate(d.getDueDate())
                .notes(d.getNotes())
                .terms(d.getTerms())
                .taxInclusive(d.isTaxInclusive())
                .currency(d.getCurrency())
                .subtotal(d.getSubtotal())
                .discount(d.getDiscount())
                .tax(d.getTax())
                .otherCharges(d.getOtherCharges())
                .grandTotal(d.getGrandTotal())
                .items(d.getLines().stream().map(l -> FinanceCreditNoteDto.Line.builder()
                        .item(l.getItem())
                        .description(l.getDescription())
                        .qty(l.getQty())
                        .cost(l.getCost())
                        .disc(l.getDisc())
                        .tax(l.getTax())
                        .lineTotal(l.getLineTotal())
                        .build()).toList())
                .build();
    }
}

