package com.manacommunity.api.finance.office;

import com.manacommunity.api.finance.dto.FinanceCreditNoteDto;
import com.manacommunity.api.finance.service.CanonicalBillingHelper;
import com.manacommunity.api.finance.service.FinanceCreditNoteService;
import com.manacommunity.common.exception.InvalidInputException;
import com.manacommunity.common.user.model.AppUser;
import com.manacommunity.common.user.repository.AppUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.*;

@Service
@RequiredArgsConstructor
public class BulkCreditService {

    static final int MOST_ROWS = 500;
    private static final BigDecimal MOST_PER_ROW = new BigDecimal("1000000");

    private final CanonicalBillingHelper billing;
    private final AppUserRepository users;
    private final FinanceCreditNoteService creditNotes;

    public record Row(int line, String flat, Long residentId, String name, BigDecimal amount, String reason,
                      String error) {
    }

    public record Preview(List<Row> rows, int valid, int invalid, BigDecimal total, boolean alreadyUploaded) {
    }

    @Transactional(readOnly = true)
    public Preview preview(AppUser office, String csv) {
        Long communityId = FinanceOffice.require(office);
        List<Row> rows = read(communityId, csv);
        int invalid = (int) rows.stream().filter(r -> r.error() != null).count();
        BigDecimal total = rows.stream().filter(r -> r.error() == null).map(Row::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Preview(rows, rows.size() - invalid, invalid, total, uploadedBefore(communityId, csv));
    }

    @Transactional
    public Preview upload(AppUser office, String csv) {
        Preview checked = preview(office, csv);
        if (checked.invalid() > 0) {
            throw new InvalidInputException(checked.invalid() + " row(s) have problems. Fix them and upload again.");
        }
        if (checked.alreadyUploaded()) {
            throw new InvalidInputException("This exact file has already been uploaded.");
        }
        Long communityId = FinanceOffice.require(office);
        String batch = batchCode(csv);
        for (Row row : checked.rows()) {
            creditNotes.create(FinanceCreditNoteDto.builder()
                    .code(batch + "-" + row.line())
                    .status("Open")
                    .customerId(row.residentId())
                    .customerName(row.name())
                    .docDate(LocalDate.now())
                    .notes("Flat " + row.flat() + ": " + row.reason())
                    .currency("INR")
                    .subtotal(row.amount())
                    .grandTotal(row.amount())
                    .build());
        }
        return checked;
    }

    private boolean uploadedBefore(Long communityId, String csv) {
        String prefix = batchCode(csv) + "-";
        return creditNotes.getAll(null).stream()
                .anyMatch(n -> n.getCode() != null && n.getCode().startsWith(prefix));
    }

    private List<Row> read(Long communityId, String csv) {
        if (csv == null || csv.isBlank()) {
            throw new InvalidInputException("The file is empty.");
        }
        List<CanonicalBillingHelper.BillableUnit> units =
                billing.resolveBillableUnits(communityId, users.findByCommunityIdAndIsActiveTrue(communityId));
        List<Row> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String[] lines = csv.replace("\uFEFF", "").split("\r?\n");
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            List<String> cells = cells(lines[i]);
            if (rows.isEmpty() && cells.get(0).equalsIgnoreCase("flat")) continue;
            if (rows.size() == MOST_ROWS) {
                throw new InvalidInputException("One file can hold up to " + MOST_ROWS + " rows.");
            }
            rows.add(row(i + 1, cells, units, seen));
        }
        if (rows.isEmpty()) {
            throw new InvalidInputException("The file has no rows.");
        }
        return rows;
    }

    private static Row row(int line, List<String> cells, List<CanonicalBillingHelper.BillableUnit> units,
                           Set<String> seen) {
        String flat = cells.get(0);
        String amountText = cells.size() > 1 ? cells.get(1) : "";
        String reason = cells.size() > 2 ? String.join(", ", cells.subList(2, cells.size())).trim() : "";
        BigDecimal amount = null;
        try {
            amount = new BigDecimal(amountText.replace("₹", "").trim());
        } catch (NumberFormatException ignored) {
        }
        String wanted = compact(flat);
        List<CanonicalBillingHelper.BillableUnit> matches = units.stream()
                .filter(u -> compact(u.flatLabel()).equals(wanted)).toList();
        if (matches.isEmpty()) {
            matches = units.stream().filter(u -> compact(u.billedTo().getFlatNo()).equals(wanted)).toList();
        }
        String error = null;
        if (wanted.isEmpty()) error = "No flat given.";
        else if (matches.isEmpty()) error = "No flat called " + flat + " has a resident.";
        else if (matches.size() > 1) error = "More than one flat is numbered " + flat + ". Add the block, such as A-101.";
        else if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2) {
            error = "The amount must be above zero, in rupees and paise.";
        } else if (amount.compareTo(MOST_PER_ROW) > 0) error = "The amount is more than ₹10,00,000.";
        else if (reason.isEmpty()) error = "No reason given.";
        else if (reason.length() > 300) error = "The reason is longer than 300 characters.";
        else if (!seen.add(wanted + "|" + amount.stripTrailingZeros() + "|" + reason.toLowerCase(Locale.ROOT))) {
            error = "The same credit is listed twice.";
        }
        AppUser resident = matches.size() == 1 ? matches.get(0).billedTo() : null;
        return new Row(line, flat, resident == null ? null : resident.getId(),
                resident == null ? null : resident.getFullName(), amount, reason, error);
    }

    static List<String> cells(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (c == ',' && !quoted) {
                out.add(cell.toString().trim());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        out.add(cell.toString().trim());
        return out;
    }

    private static String compact(String flat) {
        return flat == null ? "" : flat.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
    }

    static String batchCode(String csv) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(csv.replace("\r", "").strip().getBytes(StandardCharsets.UTF_8));
            return "CNB-" + HexFormat.of().formatHex(hash, 0, 5);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
