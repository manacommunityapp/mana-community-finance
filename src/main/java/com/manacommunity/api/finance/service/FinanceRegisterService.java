package com.manacommunity.api.finance.service;

import com.manacommunity.api.finance.entity.GeneralLedgerEntry;
import com.manacommunity.api.finance.repository.GeneralLedgerEntryRepository;
import com.manacommunity.api.model.Invoice;
import com.manacommunity.api.repository.InvoiceRepository;
import com.manacommunity.common.exception.InvalidInputException;
import com.manacommunity.common.user.model.AppUser;
import com.manacommunity.common.user.repository.AppUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class FinanceRegisterService {

    private static final int LONGEST_RANGE_DAYS = 731;

    private final GeneralLedgerEntryRepository ledger;
    private final InvoiceRepository invoices;
    private final AppUserRepository users;
    private final ObjectProvider<JdbcTemplate> jdbcTemplateProvider;

    public record DayBookRow(LocalDate date, String voucherNumber, String accountCode, String accountName,
                             String description, BigDecimal debit, BigDecimal credit) {}

    public record DayBook(LocalDate from, LocalDate to, BigDecimal totalDebit, BigDecimal totalCredit,
                          List<DayBookRow> entries) {}

    public record Receipt(LocalDate date, String flatNumber, String residentName, String invoiceNumber,
                          String method, BigDecimal amount) {}

    public record Collections(LocalDate from, LocalDate to, BigDecimal total, List<Receipt> receipts) {}

    public record Advance(Long residentId, String residentName, String flatNumber, BigDecimal balance) {}

    public record Advances(BigDecimal total, List<Advance> accounts) {}

    @Transactional(readOnly = true)
    public DayBook dayBook(Long communityId, LocalDate from, LocalDate to) {
        Range range = Range.of(from, to);
        List<DayBookRow> rows = ledger.findByCommunityIdOrderByEntryDateDesc(communityId).stream()
                .filter(e -> range.holds(e.getEntryDate()))
                .sorted(Comparator.comparing(GeneralLedgerEntry::getEntryDate)
                        .thenComparing(e -> e.getId() == null ? 0L : e.getId()))
                .map(e -> new DayBookRow(e.getEntryDate(), e.getVoucherNumber(), e.getAccountCode(), e.getAccountName(),
                        e.getDescription(), orZero(e.getDebit()), orZero(e.getCredit())))
                .toList();
        return new DayBook(range.from, range.to,
                rows.stream().map(DayBookRow::debit).reduce(BigDecimal.ZERO, BigDecimal::add),
                rows.stream().map(DayBookRow::credit).reduce(BigDecimal.ZERO, BigDecimal::add), rows);
    }

    @Transactional(readOnly = true)
    public Collections collections(Long communityId, LocalDate from, LocalDate to) {
        Range range = Range.of(from, to);
        List<Invoice> all = invoices.findByCommunityId(communityId);
        Map<Long, Invoice> byId = all.stream().collect(Collectors.toMap(Invoice::getId, Function.identity()));
        List<Receipt> receipts = new ArrayList<>();
        Set<Long> inLedger = new HashSet<>();

        JdbcTemplate jdbc = jdbcTemplateProvider.getIfAvailable();
        if (jdbc != null) {
            try {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT reference_id, gateway, amount, COALESCE(refunded_amount, 0) AS refunded_amount, status, COALESCE(updated_at, created_at) AS paid_ts " +
                        "FROM payment_order WHERE community_id = ? AND reference_type = 'MAINTENANCE_BILL' " +
                        "AND status IN ('SUCCESS', 'PARTIALLY_REFUNDED')",
                        communityId);
                for (Map<String, Object> r : rows) {
                    Long refId = r.get("reference_id") instanceof Number n ? n.longValue() : null;
                    if (refId == null) continue;
                    inLedger.add(refId);
                    Invoice invoice = byId.get(refId);
                    LocalDate paidDate = r.get("paid_ts") instanceof Timestamp ts ? ts.toLocalDateTime().toLocalDate() : null;
                    if (invoice != null && range.holds(paidDate)) {
                        BigDecimal amt = dec(r.get("amount")).subtract(dec(r.get("refunded_amount")));
                        receipts.add(receipt(paidDate, invoice, String.valueOf(r.getOrDefault("gateway", "ONLINE")), amt));
                    }
                }
            } catch (DataAccessException ignored) {
            }
        }
        for (Invoice invoice : all) {
            if ("PAID".equalsIgnoreCase(invoice.getStatus()) && !inLedger.contains(invoice.getId())
                    && invoice.getPaidAt() != null && range.holds(invoice.getPaidAt().toLocalDate())) {
                receipts.add(receipt(invoice.getPaidAt().toLocalDate(), invoice, "RECORDED", orZero(invoice.getTotalAmount())));
            }
        }
        receipts.sort(Comparator.comparing(Receipt::date).thenComparing(r -> String.valueOf(r.invoiceNumber())));
        return new Collections(range.from, range.to,
                receipts.stream().map(Receipt::amount).reduce(BigDecimal.ZERO, BigDecimal::add), receipts);
    }

    @Transactional(readOnly = true)
    public Advances advances(Long communityId) {
        List<Advance> accounts = new ArrayList<>();
        JdbcTemplate jdbc = jdbcTemplateProvider.getIfAvailable();
        if (jdbc != null) {
            try {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT resident_id, balance FROM community_resident_wallet WHERE community_id = ? AND balance > 0 ORDER BY balance DESC",
                        communityId);
                List<Long> ids = rows.stream()
                        .map(r -> r.get("resident_id") instanceof Number n ? n.longValue() : null)
                        .filter(Objects::nonNull).toList();
                Map<Long, AppUser> members = users.findAllById(ids).stream()
                        .collect(Collectors.toMap(AppUser::getId, Function.identity()));
                for (Map<String, Object> r : rows) {
                    Long rid = r.get("resident_id") instanceof Number n ? n.longValue() : null;
                    if (rid == null) continue;
                    AppUser m = members.get(rid);
                    accounts.add(new Advance(rid, m == null ? null : m.getFullName(),
                            m == null ? null : m.getFlatNo(), dec(r.get("balance"))));
                }
            } catch (DataAccessException ignored) {
            }
        }
        return new Advances(accounts.stream().map(Advance::balance).reduce(BigDecimal.ZERO, BigDecimal::add), accounts);
    }

    private static Receipt receipt(LocalDate date, Invoice invoice, String method, BigDecimal amount) {
        AppUser resident = invoice.getResident();
        return new Receipt(date, resident == null ? null : resident.getFlatNo(),
                resident == null ? null : resident.getFullName(), invoice.getInvoiceNumber(), method, amount);
    }

    private static BigDecimal dec(Object o) {
        if (o instanceof BigDecimal b) return b;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        return BigDecimal.ZERO;
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private record Range(LocalDate from, LocalDate to) {
        static Range of(LocalDate from, LocalDate to) {
            LocalDate end = to != null ? to : LocalDate.now();
            LocalDate start = from != null ? from : end.withDayOfMonth(1);
            if (start.isAfter(end) || start.plusDays(LONGEST_RANGE_DAYS).isBefore(end)) {
                throw new InvalidInputException("Choose a date range of up to two years, start before end.");
            }
            return new Range(start, end);
        }

        boolean holds(LocalDate date) {
            return date != null && !date.isBefore(from) && !date.isAfter(to);
        }
    }
}
