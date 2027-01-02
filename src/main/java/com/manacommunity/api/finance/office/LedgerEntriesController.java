package com.manacommunity.api.finance.office;

import com.manacommunity.api.cfbos.accounting.entity.JournalEntry;
import com.manacommunity.api.user.service.LoggedInUserService;
import com.manacommunity.common.user.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/finance/ledger")
@PreAuthorize("isAuthenticated()")
@RequiredArgsConstructor
public class LedgerEntriesController {

    private final LedgerEntriesService service;
    private final CashCountService cashCounts;
    private final LoggedInUserService loggedInUserService;

    public record CountRequest(BigDecimal counted, String note) {
    }

    public record BulkRequest(List<LedgerEntriesService.Row> rows, boolean commit) {
    }

    @GetMapping("/cash-and-bank")
    public List<LedgerEntriesService.AccountView> cashAndBank(@AuthenticationPrincipal UserPrincipal principal) {
        return service.cashAndBank(loggedInUserService.resolve(principal));
    }

    @PostMapping("/contra")
    public ResponseEntity<Map<String, Object>> contra(@RequestBody LedgerEntriesService.Transfer request,
                                                      @AuthenticationPrincipal UserPrincipal principal) {
        JournalEntry entry = service.transfer(loggedInUserService.resolve(principal), request, LocalDate.now());
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("entryId", entry.getId(), "entryNumber", entry.getEntryNumber()));
    }

    @GetMapping("/cash-count")
    public CashCountService.Overview cashCount(@AuthenticationPrincipal UserPrincipal principal) {
        return cashCounts.overview(loggedInUserService.resolve(principal));
    }

    @PostMapping("/cash-count")
    public ResponseEntity<CashCount> recordCashCount(@RequestBody CountRequest request, @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.status(HttpStatus.CREATED).body(
                cashCounts.record(loggedInUserService.resolve(principal), request.counted(), request.note(), LocalDateTime.now()));
    }

    @PostMapping("/bulk")
    public LedgerEntriesService.BulkResult bulk(@RequestBody BulkRequest request, @AuthenticationPrincipal UserPrincipal principal) {
        return service.bulk(loggedInUserService.resolve(principal), request.rows(), request.commit(), LocalDate.now());
    }
}
