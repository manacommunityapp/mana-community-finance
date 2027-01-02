package com.manacommunity.api.finance.office;

import com.manacommunity.api.finance.service.CommunityWalletBridge;
import com.manacommunity.api.user.service.LoggedInUserService;
import com.manacommunity.common.exception.InvalidInputException;
import com.manacommunity.common.exception.ResourceNotFoundException;
import com.manacommunity.common.user.model.AppUser;
import com.manacommunity.common.user.repository.AppUserRepository;
import com.manacommunity.common.user.security.UserPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;

@RestController
@RequestMapping("/api/finance/advances")
@PreAuthorize("isAuthenticated()")
@RequiredArgsConstructor
public class AdvanceTypeController {

    private final CommunityWalletBridge wallet;
    private final AppUserRepository users;
    private final LoggedInUserService loggedInUserService;

    public record Advance(Long residentId, String name, String flat, BigDecimal total, BigDecimal maintenance,
                          BigDecimal general) {
    }

    public record Mark(BigDecimal maintenanceAmount) {
    }

    @GetMapping("/mine")
    public Advance mine(@AuthenticationPrincipal UserPrincipal principal) {
        AppUser user = loggedInUserService.resolve(principal);
        return view(wallet.getOrCreateWallet(user.getId(), FinanceOffice.communityOf(user)), user);
    }

    @PostMapping("/mine/mark")
    public Advance markMine(@RequestBody Mark mark, @AuthenticationPrincipal UserPrincipal principal) {
        AppUser user = loggedInUserService.resolve(principal);
        return keep(user, FinanceOffice.communityOf(user), mark);
    }

    @GetMapping
    public List<Advance> all(@AuthenticationPrincipal UserPrincipal principal) {
        Long communityId = FinanceOffice.require(loggedInUserService.resolve(principal));
        return wallet.findPositiveWallets(communityId).stream()
                .map(w -> view(w, users.findById(w.residentId()).orElse(null)))
                .toList();
    }

    @PostMapping("/{residentId}/mark")
    public Advance mark(@PathVariable Long residentId, @RequestBody Mark mark,
                        @AuthenticationPrincipal UserPrincipal principal) {
        Long communityId = FinanceOffice.require(loggedInUserService.resolve(principal));
        AppUser resident = users.findById(residentId)
                .filter(u -> u.getCommunity() != null && communityId.equals(u.getCommunity().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Resident", residentId));
        return keep(resident, communityId, mark);
    }

    private Advance keep(AppUser resident, Long communityId, Mark mark) {
        try {
            return view(wallet.keepForMaintenance(resident.getId(), communityId, mark.maintenanceAmount()), resident);
        } catch (IllegalArgumentException e) {
            throw new InvalidInputException(e.getMessage());
        }
    }

    private static Advance view(CommunityWalletBridge.WalletView w, AppUser resident) {
        return new Advance(w.residentId(), resident == null ? null : resident.getFullName(),
                resident == null ? null : resident.getFlatNo(), w.balance(), w.maintenanceAdvance(),
                w.generalAdvance());
    }
}
