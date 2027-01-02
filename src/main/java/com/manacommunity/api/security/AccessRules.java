package com.manacommunity.api.security;

import com.manacommunity.api.constants.PermissionConstants;
import com.manacommunity.common.exception.InvalidInputException;
import com.manacommunity.common.exception.ResourceNotFoundException;
import com.manacommunity.common.exception.UnauthorizedActionException;
import com.manacommunity.common.tenant.TenantContext;
import com.manacommunity.common.user.model.AppUser;
import com.manacommunity.common.user.security.UserPrincipal;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Shared tenant & role access rules for finance services.
 */
public final class AccessRules {

    private static final String[] GATE_AND_OFFICE_ROLES = {"SUPER_ADMIN", "ADMIN", "SOCIETY_ADMIN", "COMMUNITY_ADMIN",
            "ESTATE_MANAGER", "FACILITY_MANAGER", "FACILITY_ADMIN", "VISITORS_ADMIN", "GUARD", "SECURITY",
            "SECURITY_GUARD", "SECURITY_STAFF", "SECURITY_HEAD", "STAFF"};

    private static final Set<String> OFFICE_AUTHORITIES = Set.of("ROLE_ADMIN", "ROLE_SOCIETY_ADMIN",
            "ROLE_COMMUNITY_ADMIN", "ROLE_ESTATE_MANAGER", "ROLE_FACILITY_MANAGER", "ROLE_FACILITY_ADMIN");

    private static final Set<String> EVENT_STAFF_AUTHORITIES = Set.of("ROLE_EVENT_ADMIN", "ROLE_EVENTS_ADMIN",
            "ROLE_GUARD", "ROLE_SECURITY", "ROLE_SECURITY_GUARD", "ROLE_STAFF",
            "Create Event", "Manage Event Registration", "Manage Event Dashboard", "View Event People");

    private AccessRules() {
    }

    private static UserPrincipal signedIn() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof UserPrincipal user ? user : null;
    }

    private static boolean isPlatformAdmin(UserPrincipal caller) {
        return caller.getAuthorities().stream().anyMatch(a -> "ROLE_SUPER_ADMIN".equals(a.getAuthority()));
    }

    public static boolean isGateOrOffice(AppUser user) {
        return user != null && Arrays.stream(GATE_AND_OFFICE_ROLES).anyMatch(user::hasRole);
    }

    public static boolean isOffice(AppUser user) {
        return user != null && (isPlatformAdmin(user)
                || OFFICE_AUTHORITIES.stream().anyMatch(role -> user.hasRole(role.substring("ROLE_".length()))));
    }

    public static boolean isPlatformAdmin(AppUser user) {
        return user != null && (user.hasRole("SUPER_ADMIN") || user.hasRole("ROLE_SUPER_ADMIN"));
    }

    public static boolean inSociety(AppUser caller, Long communityId) {
        if (isPlatformAdmin(caller)) {
            return true;
        }
        return caller != null && caller.getCommunity() != null && communityId != null
                && communityId.equals(caller.getCommunity().getId());
    }

    public static void requireSociety(AppUser caller, Long communityId, String record) {
        if (!inSociety(caller, communityId)) {
            throw new ResourceNotFoundException(record + " not found");
        }
    }

    public static void requireCallersSociety(Long communityId, String record) {
        if (!isCallersSociety(communityId)) {
            throw new ResourceNotFoundException(record + " not found");
        }
    }

    public static boolean isCallersSociety(Long communityId) {
        UserPrincipal caller = signedIn();
        if (caller == null || isPlatformAdmin(caller)) {
            return true;
        }
        Long active = TenantContext.getCommunityId();
        return communityId != null && (communityId.equals(caller.getCommunityId()) || communityId.equals(active));
    }

    public static Long callersSociety(Long requested) {
        if (requested != null) {
            requireCallersSociety(requested, "Society");
            return requested;
        }
        UserPrincipal caller = signedIn();
        Long own = caller != null && caller.getCommunityId() != null ? caller.getCommunityId() : TenantContext.getCommunityId();
        if (own == null) {
            throw new InvalidInputException("Choose a society.");
        }
        return own;
    }

    public static void requirePlatformAdminWithoutSociety(String record) {
        UserPrincipal caller = signedIn();
        if (caller != null && !isPlatformAdmin(caller)) {
            throw new AccessDeniedException(record + " belongs to another community");
        }
    }

    public static boolean isCaller(Long userId) {
        UserPrincipal caller = signedIn();
        return caller != null && userId != null && userId.equals(caller.getId());
    }

    public static void requireOwnerOrOffice(Long ownerId, Long communityId, String record) {
        UserPrincipal caller = signedIn();
        if (caller == null || isPlatformAdmin(caller) || Objects.equals(caller.getId(), ownerId)) {
            return;
        }
        boolean office = caller.getAuthorities().stream().anyMatch(a -> OFFICE_AUTHORITIES.contains(a.getAuthority()));
        if (!office || !isCallersSociety(communityId)) {
            throw new ResourceNotFoundException(record + " not found");
        }
    }

    public static void requireOwnerOrEventStaff(Long ownerId, Long communityId, String record) {
        UserPrincipal caller = signedIn();
        if (caller == null || isPlatformAdmin(caller) || (ownerId != null && ownerId.equals(caller.getId()))) {
            return;
        }
        if (!isEventStaffOf(communityId)) {
            throw new ResourceNotFoundException(record + " not found");
        }
    }

    public static boolean isEventStaffOf(Long communityId) {
        UserPrincipal caller = signedIn();
        if (caller == null || isPlatformAdmin(caller)) {
            return true;
        }
        return isCallersSociety(communityId) && caller.getAuthorities().stream()
                .anyMatch(a -> OFFICE_AUTHORITIES.contains(a.getAuthority())
                        || EVENT_STAFF_AUTHORITIES.contains(a.getAuthority()));
    }

    public static void requireMayManage(AppUser caller, AppUser target) {
        if (isPlatformAdmin(caller)) {
            return;
        }
        Long communityId = target == null || target.getCommunity() == null ? null : target.getCommunity().getId();
        if (isPlatformAdmin(target) || !inSociety(caller, communityId)) {
            throw new ResourceNotFoundException("User not found");
        }
    }

    public static void requireMayGrant(AppUser caller, Collection<String> roles) {
        if (isPlatformAdmin(caller) || roles == null) {
            return;
        }
        boolean platformRole = roles.stream()
                .filter(Objects::nonNull)
                .flatMap(value -> Arrays.stream(value.split(",")))
                .map(role -> role.toUpperCase().replaceAll("[^A-Z]", "").replaceFirst("^ROLE", ""))
                .anyMatch(role -> role.equals("SUPERADMIN") || role.equals("SUPERADMINISTRATOR"));
        if (platformRole) {
            throw new UnauthorizedActionException("Only a platform administrator can give that role.");
        }
    }

    public static Long societyWhoseRolesAreManagedBy(AppUser caller) {
        if (isPlatformAdmin(caller)) {
            return null;
        }
        if (caller == null || caller.getCommunity() == null || caller.getCommunity().getId() == null) {
            throw new AccessDeniedException("Join a community before managing its roles.");
        }
        return caller.getCommunity().getId();
    }

    public static boolean namesARole(String permissionKey) {
        if (permissionKey == null) {
            return false;
        }
        String key = permissionKey.trim();
        String upper = key.toUpperCase(Locale.ROOT);
        return upper.startsWith("ROLE_")
                || (key.equals(upper) && Set.of(
                        PermissionConstants.ROLE_SUPER_ADMIN,
                        PermissionConstants.ROLE_ADMIN,
                        PermissionConstants.ROLE_COMMUNITY_ADMIN,
                        PermissionConstants.ROLE_SPORTS_ADMIN,
                        PermissionConstants.ROLE_MEMBER,
                        PermissionConstants.ROLE_VENDOR,
                        PermissionConstants.ROLE_CASHIER,
                        PermissionConstants.ROLE_STAFF
                ).contains(upper));
    }

    public static void requirePermissionNames(Collection<String> permissionKeys) {
        if (permissionKeys != null && permissionKeys.stream().anyMatch(AccessRules::namesARole)) {
            throw new InvalidInputException("A role cannot be given as a permission. Assign the role instead.");
        }
    }
}
