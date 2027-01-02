package com.manacommunity.api.finance.reports;

import com.manacommunity.api.cfbos.accounting.entity.JournalLine;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

public interface NewLedgerTotalsRepository extends Repository<JournalLine, Long> {

    @Query("SELECT a.code, a.name, a.accountType, SUM(l.debitAmount), SUM(l.creditAmount), COUNT(l) "
            + "FROM JournalLine l JOIN l.account a JOIN l.journalEntry e JOIN e.fiscalYear f "
            + "WHERE (f.communityId = :communityId OR (f.communityId IS NULL AND a.communityId = :communityId)) "
            + "AND e.entryDate BETWEEN :from AND :to "
            + "AND e.status <> com.manacommunity.api.cfbos.accounting.enums.JournalEntryStatus.DRAFT "
            + "GROUP BY a.code, a.name, a.accountType")
    List<Object[]> totalsByAccount(@Param("communityId") Long communityId,
                                   @Param("from") LocalDate from,
                                   @Param("to") LocalDate to);

    @Query("SELECT COUNT(l) FROM JournalLine l JOIN l.account a JOIN l.journalEntry e JOIN e.fiscalYear f "
            + "WHERE f.communityId IS NULL AND a.communityId IS NULL AND e.entryDate BETWEEN :from AND :to "
            + "AND e.status <> com.manacommunity.api.cfbos.accounting.enums.JournalEntryStatus.DRAFT")
    long linesWithNoSociety(@Param("from") LocalDate from, @Param("to") LocalDate to);
}
