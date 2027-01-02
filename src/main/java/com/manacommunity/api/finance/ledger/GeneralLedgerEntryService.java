package com.manacommunity.api.finance.ledger;

import com.manacommunity.api.finance.entity.GeneralLedgerEntry;
import com.manacommunity.api.finance.repository.GeneralLedgerEntryRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

@Slf4j
@Service
public class GeneralLedgerEntryService {

    private static final Map<String, String> ACCOUNT_NAMES = Map.of(
            "1010", "Cash / Bank",
            "1100", "Accounts Receivable",
            "3100", "Maintenance Income"
    );

    private static final int MAX_REFERENCE_ID_LENGTH = 100;

    private final GeneralLedgerEntryRepository ledgerRepo;
    private final ObjectProvider<GeneralLedgerEntryService> self;

    public GeneralLedgerEntryService(GeneralLedgerEntryRepository ledgerRepo,
                                     ObjectProvider<GeneralLedgerEntryService> self) {
        this.ledgerRepo = ledgerRepo;
        this.self = self;
    }

    public void postDoubleEntry(Long communityId, String debitAccountCode, String creditAccountCode,
                                BigDecimal amount, String description, String referenceType,
                                String referenceId, LocalDate entryDate) {
        postDoubleEntry(communityId, "COMMUNITY", communityId, debitAccountCode, creditAccountCode,
                amount, description, referenceType, referenceId, entryDate);
    }

    public void postDoubleEntry(Long communityId, String fundOwnerType, Long fundOwnerId,
                                String debitAccountCode, String creditAccountCode,
                                BigDecimal amount, String description, String referenceType,
                                String referenceId, LocalDate entryDate) {
        if (communityId == null || fundOwnerType == null || fundOwnerType.isBlank() || fundOwnerId == null) {
            throw new IllegalStateException("Cannot post a ledger entry without a communityId (reference " + referenceType + "/" + referenceId + ")");
        }
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Ledger entry amount must be positive, got: " + amount);
        }
        if (debitAccountCode != null && debitAccountCode.equals(creditAccountCode)) {
            throw new IllegalArgumentException("Debit and credit account codes must differ, both were: " + debitAccountCode);
        }
        String safeRefId = referenceId != null && referenceId.length() > MAX_REFERENCE_ID_LENGTH
                ? referenceId.substring(0, MAX_REFERENCE_ID_LENGTH) : referenceId;
        if (ledgerRepo.existsByCommunityIdAndFundOwnerTypeAndFundOwnerIdAndReferenceTypeAndReferenceId(
                communityId, fundOwnerType, fundOwnerId, referenceType, safeRefId)) {
            return;
        }
        try {
            self.getObject().writeDoubleEntry(communityId, fundOwnerType, fundOwnerId, debitAccountCode, creditAccountCode,
                    amount, description, referenceType, safeRefId, entryDate);
        } catch (DataIntegrityViolationException alreadyPosted) {
            log.warn("Ledger entry for {}/{} in community {} was posted concurrently", referenceType, safeRefId, communityId);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void writeDoubleEntry(Long communityId, String fundOwnerType, Long fundOwnerId,
                                 String debitAccountCode, String creditAccountCode,
                                 BigDecimal amount, String description, String referenceType,
                                 String referenceId, LocalDate entryDate) {
        ledgerRepo.save(GeneralLedgerEntry.builder()
                .communityId(communityId).fundOwnerType(fundOwnerType).fundOwnerId(fundOwnerId)
                .entryDate(entryDate).accountCode(debitAccountCode)
                .accountName(ACCOUNT_NAMES.getOrDefault(debitAccountCode, debitAccountCode))
                .debit(amount).credit(BigDecimal.ZERO).description(description)
                .referenceType(referenceType).referenceId(referenceId).build());
        ledgerRepo.save(GeneralLedgerEntry.builder()
                .communityId(communityId).fundOwnerType(fundOwnerType).fundOwnerId(fundOwnerId)
                .entryDate(entryDate).accountCode(creditAccountCode)
                .accountName(ACCOUNT_NAMES.getOrDefault(creditAccountCode, creditAccountCode))
                .debit(BigDecimal.ZERO).credit(amount).description(description)
                .referenceType(referenceType).referenceId(referenceId).build());
        ledgerRepo.flush();
    }
}
