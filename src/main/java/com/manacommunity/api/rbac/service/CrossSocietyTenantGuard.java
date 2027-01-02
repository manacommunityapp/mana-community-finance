package com.manacommunity.api.rbac.service;

import com.manacommunity.common.tenant.TenantContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

@Component
public class CrossSocietyTenantGuard {

    public void assertMatchesActiveTenant(Long targetCommunityId) {
        Long activeTenant = TenantContext.getCommunityId();
        if (activeTenant != null && targetCommunityId != null && !activeTenant.equals(targetCommunityId)) {
            throw new AccessDeniedException(
                    "Cross-society data access denied: active community " + activeTenant
                            + " cannot access community " + targetCommunityId);
        }
    }
}
