package com.manacommunity.api.finance.repository;

import com.manacommunity.api.finance.entity.GeneralLedgerEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Repository("societyGeneralLedgerEntryRepository")
public interface GeneralLedgerEntryRepository extends JpaRepository<GeneralLedgerEntry, Long> {

    @Query("SELECT e FROM SocietyGeneralLedgerEntry e WHERE e.communityId=:communityId AND e.fundOwnerType='COMMUNITY' AND e.fundOwnerId=:communityId ORDER BY e.entryDate DESC")
    List<GeneralLedgerEntry> findByCommunityIdOrderByEntryDateDesc(Long communityId);

    boolean existsByCommunityIdAndReferenceTypeAndReferenceId(Long communityId,
                                                              String referenceType,
                                                              String referenceId);

    boolean existsByCommunityIdAndFundOwnerTypeAndFundOwnerIdAndReferenceTypeAndReferenceId(
            Long communityId, String fundOwnerType, Long fundOwnerId, String referenceType, String referenceId);

    @Query("SELECT COALESCE(SUM(e.credit), 0) FROM SocietyGeneralLedgerEntry e " +
            "WHERE e.communityId = :communityId AND e.fundOwnerType = 'COMMUNITY' AND e.fundOwnerId = :communityId AND e.accountCode LIKE '3%' " +
            "AND e.entryDate BETWEEN :from AND :to")
    BigDecimal sumIncomeCredits(Long communityId, LocalDate from, LocalDate to);

    @Query("SELECT COALESCE(SUM(e.debit), 0) FROM SocietyGeneralLedgerEntry e " +
            "WHERE e.communityId = :communityId AND e.fundOwnerType = 'COMMUNITY' AND e.fundOwnerId = :communityId AND e.accountCode LIKE '4%' " +
            "AND e.entryDate BETWEEN :from AND :to")
    BigDecimal sumExpenseDebits(Long communityId, LocalDate from, LocalDate to);

    @Query("SELECT COALESCE(SUM(e.credit), 0) FROM SocietyGeneralLedgerEntry e " +
            "WHERE e.communityId = :communityId AND e.fundOwnerType = 'COMMUNITY' AND e.fundOwnerId = :communityId AND e.accountCode LIKE '3%' " +
            "AND e.entryDate BETWEEN :from AND :to")
    BigDecimal sumMonthlyCollections(Long communityId, LocalDate from, LocalDate to);
}
