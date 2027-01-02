package com.manacommunity.api.finance.repository;

import com.manacommunity.api.finance.entity.FinanceInvoice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

public interface FinanceInvoiceRepository extends JpaRepository<FinanceInvoice, Long> {
    List<FinanceInvoice> findAllByOrderByDocDateDesc();
    List<FinanceInvoice> findByStatusOrderByDocDateDesc(String status);

    @Query("SELECT i FROM FinanceInvoice i WHERE i.communityId=:communityId AND i.fundOwnerType='COMMUNITY' ORDER BY i.docDate DESC")
    List<FinanceInvoice> findByCommunityIdOrderByDocDateDesc(@Param("communityId") Long communityId);

    @Query("SELECT i FROM FinanceInvoice i WHERE i.id=:id AND (:communityId IS NULL OR i.communityId=:communityId OR i.communityId IS NULL)")
    Optional<FinanceInvoice> findByIdAndCommunityId(@Param("id") Long id, @Param("communityId") Long communityId);

    @Query("SELECT COALESCE(SUM(i.grandTotal - i.paidAmount), 0) FROM FinanceInvoice i " +
           "WHERE (i.status IS NULL OR UPPER(i.status) <> 'PAID') AND i.communityId = :communityId")
    BigDecimal sumOutstandingReceivables(@Param("communityId") Long communityId);
}
