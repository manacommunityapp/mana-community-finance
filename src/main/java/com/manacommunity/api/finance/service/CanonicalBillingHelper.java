package com.manacommunity.api.finance.service;

import com.manacommunity.common.model.Community;
import com.manacommunity.common.user.model.AppUser;
import com.manacommunity.common.user.repository.AppUserRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

@Component
public class CanonicalBillingHelper {

    public static final BigDecimal RWA_GST_CLIFF_LIMIT = new BigDecimal("7500.00");
    public static final BigDecimal CGST_RATE_PERCENT = new BigDecimal("9.00");
    public static final BigDecimal SGST_RATE_PERCENT = new BigDecimal("9.00");
    public static final BigDecimal DEFAULT_GST_TURNOVER_THRESHOLD = new BigDecimal("2000000.00");
    private static final BigDecimal DEFAULT_AREA_SQFT = new BigDecimal("1000.00");
    private static final java.util.regex.Pattern GSTIN_PATTERN = java.util.regex.Pattern.compile("[0-9A-Z]{15}");

    @Autowired(required = false)
    private ObjectProvider<JdbcTemplate> jdbcProvider;

    @Autowired(required = false)
    private AppUserRepository userRepository;

    @Autowired(required = false)
    private com.manacommunity.api.finance.office.CommunityBillingSettingsRepository billingSettingsRepository;

    @Autowired(required = false)
    private com.manacommunity.api.cfbos.tax.repository.TaxConfigRepository taxConfigRepository;

    public BigDecimal resolveResidentFlatSqft(AppUser resident, Long communityId) {
        if (resident == null || resident.getId() == null) {
            return DEFAULT_AREA_SQFT;
        }
        JdbcTemplate jdbc = jdbcProvider != null ? jdbcProvider.getIfAvailable() : null;
        if (jdbc == null) {
            return DEFAULT_AREA_SQFT;
        }
        try {
            List<BigDecimal> vals = jdbc.query(
                    "SELECT cf.uds_sqft FROM flat_membership fm " +
                    "JOIN community_flat cf ON fm.flat_id = cf.id " +
                    "WHERE fm.user_id = ? AND COALESCE(fm.app_access_status, '') <> 'REVOKED' " +
                    "AND (? IS NULL OR cf.community_id = ?) AND cf.uds_sqft IS NOT NULL AND cf.uds_sqft > 0 " +
                    "ORDER BY CASE WHEN fm.is_primary_resident THEN 0 ELSE 1 END, " +
                    "CASE WHEN UPPER(cf.verification_status) = 'VERIFIED' THEN 0 ELSE 1 END",
                    (rs, r) -> rs.getBigDecimal("uds_sqft"),
                    resident.getId(), communityId, communityId);
            return vals.isEmpty() ? DEFAULT_AREA_SQFT : vals.get(0);
        } catch (DataAccessException e) {
            return DEFAULT_AREA_SQFT;
        }
    }

    public record BillableUnit(AppUser billedTo, String flatLabel, BigDecimal areaSqft) {
    }

    public record VacantUnits(List<BillableUnit> billable, List<String> unbilled) {
    }

    private record MembershipRow(Long flatId, String flatNumber, String towerBlock, BigDecimal udsSqft,
                                 Long userId, String residentType, boolean isPrimary) {}

    public List<BillableUnit> resolveBillableUnits(Long communityId, List<AppUser> activeUsers) {
        Map<Long, AppUser> active = new LinkedHashMap<>();
        if (activeUsers != null) {
            activeUsers.stream()
                    .filter(u -> u.getId() != null)
                    .sorted(Comparator.comparing(AppUser::getId))
                    .forEach(u -> active.put(u.getId(), u));
        }

        List<MembershipRow> memberships = loadMemberships(communityId);
        Map<Long, List<MembershipRow>> byFlat = new TreeMap<>();
        Set<Long> membersOfAFlat = new HashSet<>();
        for (MembershipRow m : memberships) {
            membersOfAFlat.add(m.userId());
            if (active.containsKey(m.userId())) {
                byFlat.computeIfAbsent(m.flatId(), id -> new ArrayList<>()).add(m);
            }
        }

        List<BillableUnit> units = new ArrayList<>();
        Set<String> billedKeys = new HashSet<>();
        Set<String> billedNumbers = new HashSet<>();
        for (List<MembershipRow> members : byFlat.values()) {
            MembershipRow payer = members.stream()
                    .min(Comparator.comparingInt(CanonicalBillingHelper::payerRank)
                            .thenComparing(MembershipRow::userId))
                    .orElseThrow();
            BigDecimal area = payer.udsSqft() != null && payer.udsSqft().signum() > 0
                    ? payer.udsSqft() : DEFAULT_AREA_SQFT;
            units.add(new BillableUnit(active.get(payer.userId()),
                    label(payer.towerBlock(), payer.flatNumber()), area));
            billedKeys.add(key(payer.towerBlock(), payer.flatNumber()));
            billedNumbers.add(key(null, payer.flatNumber()));
        }

        for (AppUser user : active.values()) {
            if (membersOfAFlat.contains(user.getId()) || user.getFlatNo() == null || user.getFlatNo().isBlank()) {
                continue;
            }
            String block = user.getBlock() != null && !user.getBlock().isBlank() ? user.getBlock() : user.getTower();
            boolean alreadyBilled = block == null || block.isBlank()
                    ? billedNumbers.contains(key(null, user.getFlatNo()))
                    : billedKeys.contains(key(block, user.getFlatNo()));
            if (alreadyBilled) {
                continue;
            }
            units.add(new BillableUnit(user, label(block, user.getFlatNo()), DEFAULT_AREA_SQFT));
            billedKeys.add(key(block, user.getFlatNo()));
            billedNumbers.add(key(null, user.getFlatNo()));
        }
        return units;
    }

    public VacantUnits resolveVacantUnits(Long communityId, List<BillableUnit> occupied, AppUser payerForUnowned) {
        JdbcTemplate jdbc = jdbcProvider != null ? jdbcProvider.getIfAvailable() : null;
        if (jdbc == null) {
            return new VacantUnits(List.of(), List.of());
        }
        Set<String> billedKeys = new HashSet<>();
        occupied.forEach(unit -> billedKeys.add(compact(unit.flatLabel())));

        Map<Long, List<MembershipRow>> owners = new LinkedHashMap<>();
        for (MembershipRow m : loadMemberships(communityId)) {
            if ("OWNER".equalsIgnoreCase(m.residentType())) {
                owners.computeIfAbsent(m.flatId(), id -> new ArrayList<>()).add(m);
            }
        }

        List<BillableUnit> billable = new ArrayList<>();
        List<String> unbilled = new ArrayList<>();
        try {
            List<Map<String, Object>> flats = jdbc.queryForList(
                    "SELECT id, tower_block, flat_number, uds_sqft, verification_status FROM community_flat WHERE community_id = ? ORDER BY id",
                    communityId);
            for (Map<String, Object> flat : flats) {
                Long flatId = ((Number) flat.get("id")).longValue();
                String label = label((String) flat.get("tower_block"), (String) flat.get("flat_number"));
                String status = (String) flat.get("verification_status");
                if ("REJECTED".equalsIgnoreCase(status) || !billedKeys.add(compact(label))) {
                    continue;
                }
                Long ownerId = owners.getOrDefault(flatId, List.of()).stream()
                        .min(Comparator.comparingInt(CanonicalBillingHelper::payerRank)
                                .thenComparing(MembershipRow::userId))
                        .map(MembershipRow::userId)
                        .orElse(null);
                AppUser payer = ownerId != null && userRepository != null
                        ? userRepository.findById(ownerId).orElse(payerForUnowned)
                        : payerForUnowned;
                if (payer == null) {
                    unbilled.add(label);
                    continue;
                }
                BigDecimal uds = flat.get("uds_sqft") instanceof BigDecimal b ? b
                        : flat.get("uds_sqft") instanceof Number n ? BigDecimal.valueOf(n.doubleValue()) : null;
                BigDecimal area = uds != null && uds.signum() > 0 ? uds : DEFAULT_AREA_SQFT;
                billable.add(new BillableUnit(payer, label, area));
            }
        } catch (DataAccessException ignored) {
        }
        return new VacantUnits(billable, unbilled);
    }

    private List<MembershipRow> loadMemberships(Long communityId) {
        JdbcTemplate jdbc = jdbcProvider != null ? jdbcProvider.getIfAvailable() : null;
        if (jdbc == null || communityId == null) {
            return List.of();
        }
        try {
            return jdbc.query(
                    "SELECT cf.id AS flat_id, cf.flat_number, cf.tower_block, cf.uds_sqft, " +
                    "fm.user_id, fm.resident_type, fm.is_primary_resident " +
                    "FROM flat_membership fm JOIN community_flat cf ON fm.flat_id = cf.id " +
                    "WHERE cf.community_id = ? AND COALESCE(fm.app_access_status, '') <> 'REVOKED'",
                    (rs, rowNum) -> new MembershipRow(
                            rs.getLong("flat_id"),
                            rs.getString("flat_number"),
                            rs.getString("tower_block"),
                            rs.getBigDecimal("uds_sqft"),
                            rs.getLong("user_id"),
                            rs.getString("resident_type"),
                            rs.getBoolean("is_primary_resident")),
                    communityId);
        } catch (DataAccessException e) {
            return List.of();
        }
    }

    private static String compact(String label) {
        return label.replaceAll("[^A-Za-z0-9]", "").toUpperCase();
    }

    private static int payerRank(MembershipRow m) {
        boolean owner = "OWNER".equalsIgnoreCase(m.residentType());
        boolean primary = m.isPrimary();
        if (owner && primary) return 0;
        if (owner) return 1;
        if (primary) return 2;
        return "TENANT".equalsIgnoreCase(m.residentType()) ? 3 : 4;
    }

    private static String label(String block, String number) {
        String flat = number == null ? "" : number.trim();
        String b = block == null ? "" : block.trim();
        String label = b.isEmpty() || flat.toUpperCase().startsWith(b.toUpperCase() + "-") ? flat : b + "-" + flat;
        return label.length() > 20 ? label.substring(label.length() - 20) : label;
    }

    private static String key(String block, String number) {
        String flat = number == null ? "" : number.replaceAll("[^A-Za-z0-9]", "").toUpperCase();
        String b = block == null ? "" : block.replaceAll("[^A-Za-z0-9]", "").toUpperCase();
        return b + "|" + (!b.isEmpty() && flat.startsWith(b) && flat.length() > b.length()
                ? flat.substring(b.length()) : flat);
    }

    public GstSplit computeRwaMaintenanceGst(BigDecimal maintenanceAndSinkingCharges,
                                             BigDecimal pureAgentPassThroughCharges,
                                             boolean societyGstRegistered) {
        BigDecimal maint = positiveOrZero(maintenanceAndSinkingCharges);
        BigDecimal passThrough = positiveOrZero(pureAgentPassThroughCharges);
        BigDecimal taxableBase = maint;
        BigDecimal totalTaxableDisplay = maint.add(passThrough).setScale(2, RoundingMode.HALF_UP);

        if (!societyGstRegistered || taxableBase.compareTo(RWA_GST_CLIFF_LIMIT) <= 0) {
            return new GstSplit(totalTaxableDisplay, taxableBase, passThrough,
                    BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                    BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                    false);
        }

        BigDecimal cgst = taxableBase.multiply(CGST_RATE_PERCENT)
                .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
        BigDecimal sgst = taxableBase.multiply(SGST_RATE_PERCENT)
                .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
        return new GstSplit(totalTaxableDisplay, taxableBase, passThrough, cgst, sgst, true);
    }

    public boolean isCommunityGstRegistered(Community community) {
        return isCommunityGstRegistered(community != null ? community.getId() : null);
    }

    public boolean isCommunityGstRegistered(Long communityId) {
        if (communityId != null && billingSettingsRepository != null) {
            var settingsOpt = billingSettingsRepository.findById(communityId);
            if (settingsOpt.isPresent()) {
                return isBillingSettingsGstRegistered(settingsOpt.get());
            }
        }
        return taxConfigRepository != null
                && taxConfigRepository.forSociety(communityId).filter(CanonicalBillingHelper::isGstRegistered).isPresent();
    }

    public boolean isBillingSettingsGstRegistered(
            com.manacommunity.api.finance.office.CommunityBillingSettings settings) {
        if (settings == null) {
            return false;
        }
        BigDecimal threshold = settings.getGstTurnoverThreshold() != null
                && settings.getGstTurnoverThreshold().signum() > 0
                ? settings.getGstTurnoverThreshold()
                : DEFAULT_GST_TURNOVER_THRESHOLD;
        boolean exceedsTurnoverThreshold = settings.getAnnualTurnover() != null
                && settings.getAnnualTurnover().compareTo(threshold) > 0;
        if (exceedsTurnoverThreshold) {
            return true;
        }
        if (Boolean.FALSE.equals(settings.getGstRegistered())) {
            return false;
        }
        if (Boolean.TRUE.equals(settings.getGstRegistered())) {
            return true;
        }
        return isValidGstin(settings.getGstin());
    }

    public static boolean isGstRegistered(com.manacommunity.api.cfbos.tax.entity.TaxConfig config) {
        if (Boolean.FALSE.equals(config.getIsGstRegistered())) {
            return false;
        }
        if (Boolean.TRUE.equals(config.getIsGstRegistered())) {
            return true;
        }
        return isValidGstin(config.getCommunityGstin());
    }

    public static boolean isValidGstin(String gstin) {
        if (gstin == null) {
            return false;
        }
        String normalized = gstin.trim().toUpperCase();
        return !normalized.isEmpty() && GSTIN_PATTERN.matcher(normalized).matches();
    }

    private static BigDecimal positiveOrZero(BigDecimal val) {
        if (val == null || val.compareTo(BigDecimal.ZERO) < 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return val.setScale(2, RoundingMode.HALF_UP);
    }

    public record GstSplit(
            BigDecimal invoiceSubtotal,
            BigDecimal gstTaxableBase,
            BigDecimal pureAgentExcluded,
            BigDecimal cgst,
            BigDecimal sgst,
            boolean gstApplied
    ) {
        public BigDecimal totalGst() {
            return cgst.add(sgst);
        }

        public BigDecimal grandTotal() {
            return invoiceSubtotal.add(totalGst());
        }
    }
}
