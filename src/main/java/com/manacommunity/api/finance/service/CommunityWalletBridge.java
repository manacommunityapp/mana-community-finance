package com.manacommunity.api.finance.service;

import com.manacommunity.api.payments.config.RazorpayProperties;
import com.manacommunity.api.payments.exception.PaymentVerificationException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * JDBC + crypto bridge for {@code community_resident_wallet} / {@code community_wallet_transaction}
 * and Razorpay signature verification.
 */
@Component
public class CommunityWalletBridge {

    private final ObjectProvider<JdbcTemplate> jdbcProvider;
    private final RazorpayProperties razorpayProperties;

    public CommunityWalletBridge(ObjectProvider<JdbcTemplate> jdbcProvider, RazorpayProperties razorpayProperties) {
        this.jdbcProvider = jdbcProvider;
        this.razorpayProperties = razorpayProperties;
    }

    public record WalletView(Long id, Long residentId, Long communityId, BigDecimal balance, BigDecimal maintenanceAdvance) {
        public BigDecimal maintenanceAdvance() {
            return maintenanceAdvance == null ? BigDecimal.ZERO : maintenanceAdvance.min(balance == null ? BigDecimal.ZERO : balance);
        }

        public BigDecimal generalAdvance() {
            BigDecimal bal = balance == null ? BigDecimal.ZERO : balance;
            return bal.subtract(maintenanceAdvance()).max(BigDecimal.ZERO);
        }
    }

    public record WalletTxView(Long id, BigDecimal balanceAfter) {
    }

    public BigDecimal getBalance(Long residentId, Long communityId) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null || residentId == null || communityId == null) {
            return BigDecimal.ZERO;
        }
        try {
            List<BigDecimal> vals = jdbc.query(
                    "SELECT balance FROM community_resident_wallet WHERE resident_id = ? AND community_id = ?",
                    (rs, rowNum) -> rs.getBigDecimal("balance"),
                    residentId, communityId);
            return vals.isEmpty() || vals.get(0) == null ? BigDecimal.ZERO : vals.get(0);
        } catch (DataAccessException e) {
            return BigDecimal.ZERO;
        }
    }

    public WalletView getOrCreateWallet(Long residentId, Long communityId) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null) {
            return new WalletView(0L, residentId, communityId, BigDecimal.ZERO, BigDecimal.ZERO);
        }
        List<WalletView> found = queryWallets(jdbc,
                "SELECT id, resident_id, community_id, balance, COALESCE(maintenance_advance, 0) AS maint " +
                "FROM community_resident_wallet WHERE resident_id = ? AND community_id = ?",
                residentId, communityId);
        if (!found.isEmpty()) {
            return found.get(0);
        }
        LocalDateTime now = LocalDateTime.now();
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO community_resident_wallet (resident_id, community_id, balance, maintenance_advance, credit_limit, created_at, updated_at) " +
                    "VALUES (?, ?, 0, 0, 0, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, residentId);
            ps.setLong(2, communityId);
            ps.setTimestamp(3, Timestamp.valueOf(now));
            ps.setTimestamp(4, Timestamp.valueOf(now));
            return ps;
        }, kh);
        long id = kh.getKey() != null ? kh.getKey().longValue() : 0L;
        return new WalletView(id, residentId, communityId, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    public List<WalletView> findPositiveWallets(Long communityId) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null || communityId == null) {
            return List.of();
        }
        try {
            return queryWallets(jdbc,
                    "SELECT id, resident_id, community_id, balance, COALESCE(maintenance_advance, 0) AS maint " +
                    "FROM community_resident_wallet WHERE community_id = ? AND balance > 0 ORDER BY balance DESC",
                    communityId);
        } catch (DataAccessException e) {
            return List.of();
        }
    }

    @Transactional
    public WalletView keepForMaintenance(Long residentId, Long communityId, BigDecimal maintenanceAmount) {
        WalletView w = getOrCreateWallet(residentId, communityId);
        if (maintenanceAmount == null || maintenanceAmount.signum() < 0
                || maintenanceAmount.compareTo(w.balance()) > 0) {
            throw new IllegalArgumentException("Maintenance advance must be between zero and wallet balance.");
        }
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc != null) {
            jdbc.update("UPDATE community_resident_wallet SET maintenance_advance = ?, updated_at = ? WHERE id = ?",
                    maintenanceAmount, Timestamp.valueOf(LocalDateTime.now()), w.id());
        }
        return new WalletView(w.id(), residentId, communityId, w.balance(), maintenanceAmount);
    }

    @Transactional
    public WalletTxView payInvoice(Long residentId, Long communityId, Long invoiceId, BigDecimal amount) {
        return payInvoicePortion(residentId, communityId, invoiceId, amount);
    }

    @Transactional
    public WalletTxView payInvoicePortion(Long residentId, Long communityId, Long invoiceId, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalStateException("Payment amount must be positive.");
        }
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null) {
            throw new IllegalStateException("Wallet database connection is unavailable.");
        }
        WalletView wallet = getOrCreateWallet(residentId, communityId);
        BigDecimal before = wallet.balance() == null ? BigDecimal.ZERO : wallet.balance();
        if (before.compareTo(amount) < 0) {
            throw new IllegalStateException("Insufficient community wallet balance.");
        }
        BigDecimal after = before.subtract(amount);
        BigDecimal newMaint = wallet.maintenanceAdvance().min(after);
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("UPDATE community_resident_wallet SET balance = ?, maintenance_advance = ?, updated_at = ? WHERE id = ?",
                after, newMaint, Timestamp.valueOf(now), wallet.id());

        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO community_wallet_transaction (wallet_id, community_id, resident_id, type, amount, balance_before, balance_after, reference_type, reference_id, description, created_at) " +
                    "VALUES (?, ?, ?, 'DEBIT', ?, ?, ?, 'MAINTENANCE_INVOICE', ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, wallet.id());
            ps.setLong(2, communityId);
            ps.setLong(3, residentId);
            ps.setBigDecimal(4, amount);
            ps.setBigDecimal(5, before);
            ps.setBigDecimal(6, after);
            ps.setLong(7, invoiceId);
            ps.setString(8, "Maintenance payment for invoice #" + invoiceId);
            ps.setTimestamp(9, Timestamp.valueOf(now));
            return ps;
        }, kh);
        long txnId = kh.getKey() != null ? kh.getKey().longValue() : System.nanoTime();
        return new WalletTxView(txnId, after);
    }

    public void requireVerifiedGatewaySignature(String orderId, String paymentId, String signature) {
        String secret = razorpayProperties != null ? razorpayProperties.getKeySecret() : null;
        if (secret == null || secret.isBlank()) {
            throw new PaymentVerificationException("Payment gateway verification is not configured on this server.");
        }
        if (orderId == null || orderId.isBlank() || paymentId == null || paymentId.isBlank()
                || signature == null || signature.isBlank()) {
            throw new PaymentVerificationException("Missing payment verification signature.");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expectedBytes = mac.doFinal((orderId + "|" + paymentId).getBytes(StandardCharsets.UTF_8));
            String expectedHex = HexFormat.of().formatHex(expectedBytes);
            if (!MessageDigest.isEqual(expectedHex.getBytes(StandardCharsets.UTF_8),
                    signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8))) {
                throw new PaymentVerificationException("Invalid payment gateway signature.");
            }
        } catch (PaymentVerificationException e) {
            throw e;
        } catch (Exception e) {
            throw new PaymentVerificationException("Could not verify payment signature.", e);
        }
    }

    private List<WalletView> queryWallets(JdbcTemplate jdbc, String sql, Object... args) {
        return jdbc.query(sql, (rs, rowNum) -> new WalletView(
                rs.getLong("id"),
                rs.getLong("resident_id"),
                rs.getLong("community_id"),
                orZero(rs.getBigDecimal("balance")),
                orZero(rs.getBigDecimal("maint"))
        ), args);
    }

    private static BigDecimal orZero(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
