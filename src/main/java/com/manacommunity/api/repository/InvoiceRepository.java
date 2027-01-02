package com.manacommunity.api.repository;

import com.manacommunity.api.model.Invoice;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface InvoiceRepository extends JpaRepository<Invoice, Long> {

    Optional<Invoice> findByIdAndCommunityId(Long id, Long communityId);

    List<Invoice> findByCommunityId(Long communityId);

    @EntityGraph(attributePaths = {"resident", "expense"})
    Page<Invoice> findByCommunityIdOrderByGeneratedAtDesc(Long communityId, Pageable pageable);

    @EntityGraph(attributePaths = {"resident", "expense"})
    Page<Invoice> findByCommunityIdAndStatusOrderByGeneratedAtDesc(Long communityId, String status, Pageable pageable);

    @EntityGraph(attributePaths = {"resident", "expense"})
    List<Invoice> findByResidentIdOrderByGeneratedAtDesc(Long residentId);

    @EntityGraph(attributePaths = {"resident", "expense"})
    Page<Invoice> findByResidentIdOrderByGeneratedAtDesc(Long residentId, Pageable pageable);

    List<Invoice> findByExpenseId(Long expenseId);

    List<Invoice> findByCommunityIdAndStatusInAndDueDateLessThanEqual(
            Long communityId, Collection<String> statuses, LocalDate date);

    List<Invoice> findByCommunityIdAndGeneratedAtBetween(
            Long communityId, LocalDateTime from, LocalDateTime to);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Invoice i WHERE i.id = :id")
    Optional<Invoice> lockForSettlement(@Param("id") Long id);

    @Query("SELECT i FROM Invoice i WHERE i.community.id = :communityId AND i.resident.id = :residentId "
            + "AND UPPER(i.status) NOT IN ('PAID', 'CANCELLED')")
    List<Invoice> findUnpaidByResident(@Param("communityId") Long communityId, @Param("residentId") Long residentId);

    long countByCommunityId(Long communityId);

    long countByCommunityIdAndStatus(Long communityId, String status);

    long countByResidentIdAndStatus(Long residentId, String status);

    @Query("SELECT COUNT(i) FROM Invoice i WHERE i.community.id = :cid " +
           "AND i.status IN ('UNPAID','OVERDUE','PARTIAL') AND i.dueDate < :today")
    long countOverdue(@Param("cid") Long communityId, @Param("today") LocalDate today);

    @Query("SELECT COALESCE(SUM(i.totalAmount), 0) FROM Invoice i WHERE i.community.id = :cid " +
           "AND i.status IN ('UNPAID','OVERDUE') AND i.dueDate < :today")
    BigDecimal sumOverdueAmount(@Param("cid") Long communityId, @Param("today") LocalDate today);

    @Query("SELECT COALESCE(SUM(i.totalAmount), 0) FROM Invoice i " +
           "WHERE i.community.id = :cid AND i.status IN ('UNPAID','OVERDUE','PARTIAL')")
    BigDecimal sumOutstandingAmount(@Param("cid") Long communityId);

    @Query("SELECT COUNT(i) FROM Invoice i WHERE i.community.id = :cid " +
           "AND i.status IN ('UNPAID','OVERDUE','PARTIAL')")
    long countOutstanding(@Param("cid") Long communityId);

    @Query("SELECT COALESCE(SUM(i.totalAmount), 0) FROM Invoice i WHERE i.community.id = :cid " +
           "AND i.expense IS NULL AND i.status = 'PAID' AND i.paidAt BETWEEN :from AND :to")
    BigDecimal sumCollectedBetween(@Param("cid") Long communityId,
                                   @Param("from") LocalDateTime from,
                                   @Param("to") LocalDateTime to);
}
