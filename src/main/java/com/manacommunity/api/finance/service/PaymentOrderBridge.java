package com.manacommunity.api.finance.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;

/**
 * JDBC bridge to the shared {@code payment_order} table owned by {@code mana-community-payment}.
 */
@Component
public class PaymentOrderBridge {

    private final ObjectProvider<JdbcTemplate> jdbcProvider;

    public PaymentOrderBridge(ObjectProvider<JdbcTemplate> jdbcProvider) {
        this.jdbcProvider = jdbcProvider;
    }

    public record PaymentOrderRow(
            Long id,
            Long communityId,
            String idempotencyKey,
            String gateway,
            String referenceType,
            Long referenceId,
            Long payerUserId,
            BigDecimal amount,
            BigDecimal refundedAmount,
            String status,
            String gatewayOrderId,
            String gatewayPaymentId,
            LocalDateTime createdAt
    ) {
        public boolean isTerminal() {
            return "SUCCESS".equalsIgnoreCase(status)
                    || "FAILED".equalsIgnoreCase(status)
                    || "REFUNDED".equalsIgnoreCase(status)
                    || "CANCELLED".equalsIgnoreCase(status);
        }
    }

    public List<PaymentOrderRow> findSuccessfulByReference(String referenceType, Long referenceId) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null || referenceId == null) {
            return List.of();
        }
        try {
            return jdbc.query(
                    "SELECT id, community_id, idempotency_key, gateway, reference_type, reference_id, " +
                    "payer_user_id, amount, COALESCE(refunded_amount, 0) AS refunded_amount, status, " +
                    "gateway_order_id, gateway_payment_id, created_at " +
                    "FROM payment_order WHERE reference_type = ? AND reference_id = ? " +
                    "AND status IN ('SUCCESS', 'PARTIALLY_REFUNDED')",
                    (rs, rowNum) -> mapRow(rs),
                    referenceType, referenceId);
        } catch (DataAccessException e) {
            return List.of();
        }
    }

    public Map<Long, BigDecimal> sumPaidForInvoices(Collection<Long> invoiceIds) {
        Map<Long, BigDecimal> totals = new HashMap<>();
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null || invoiceIds == null || invoiceIds.isEmpty()) {
            return totals;
        }
        List<Long> clean = invoiceIds.stream().filter(Objects::nonNull).distinct().toList();
        if (clean.isEmpty()) {
            return totals;
        }
        try {
            String placeholders = String.join(",", Collections.nCopies(clean.size(), "?"));
            String sql = "SELECT reference_id, COALESCE(SUM(amount - COALESCE(refunded_amount, 0)), 0) AS total " +
                    "FROM payment_order WHERE reference_type = 'MAINTENANCE_BILL' " +
                    "AND status IN ('SUCCESS', 'PARTIALLY_REFUNDED') " +
                    "AND reference_id IN (" + placeholders + ") GROUP BY reference_id";
            jdbc.query(sql, rs -> {
                totals.put(rs.getLong("reference_id"), rs.getBigDecimal("total"));
            }, clean.toArray());
        } catch (DataAccessException ignored) {
        }
        return totals;
    }

    public BigDecimal paidForInvoice(Long invoiceId) {
        return findSuccessfulByReference("MAINTENANCE_BILL", invoiceId).stream()
                .map(o -> o.amount().subtract(orZero(o.refundedAmount())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public PaymentOrderRow insertOrder(Long communityId, String idempotencyKey, String gateway,
                                       String referenceType, Long referenceId, Long payerUserId,
                                       BigDecimal amount, String gatewayOrderId, String status) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        LocalDateTime now = LocalDateTime.now();
        if (jdbc == null) {
            return new PaymentOrderRow(System.nanoTime(), communityId, idempotencyKey, gateway,
                    referenceType, referenceId, payerUserId, amount, BigDecimal.ZERO, status,
                    gatewayOrderId, null, now);
        }
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO payment_order (community_id, idempotency_key, gateway, reference_type, " +
                    "reference_id, payer_user_id, amount, gross_amount, refunded_amount, status, gateway_order_id, created_at, updated_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            if (communityId != null) ps.setLong(1, communityId); else ps.setNull(1, java.sql.Types.BIGINT);
            ps.setString(2, idempotencyKey);
            ps.setString(3, gateway);
            ps.setString(4, referenceType);
            ps.setLong(5, referenceId != null ? referenceId : 0L);
            ps.setLong(6, payerUserId != null ? payerUserId : 0L);
            ps.setBigDecimal(7, amount);
            ps.setBigDecimal(8, amount);
            ps.setString(9, status);
            ps.setString(10, gatewayOrderId);
            ps.setTimestamp(11, Timestamp.valueOf(now));
            ps.setTimestamp(12, Timestamp.valueOf(now));
            return ps;
        }, keyHolder);
        long id = keyHolder.getKey() != null ? keyHolder.getKey().longValue() : System.nanoTime();
        return new PaymentOrderRow(id, communityId, idempotencyKey, gateway, referenceType, referenceId,
                payerUserId, amount, BigDecimal.ZERO, status, gatewayOrderId, null, now);
    }

    public Optional<PaymentOrderRow> findByGatewayAndGatewayOrderId(String gateway, String gatewayOrderId) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null || gatewayOrderId == null) {
            return Optional.empty();
        }
        try {
            List<PaymentOrderRow> list = jdbc.query(
                    "SELECT id, community_id, idempotency_key, gateway, reference_type, reference_id, " +
                    "payer_user_id, amount, COALESCE(refunded_amount, 0) AS refunded_amount, status, " +
                    "gateway_order_id, gateway_payment_id, created_at " +
                    "FROM payment_order WHERE gateway = ? AND gateway_order_id = ?",
                    (rs, rowNum) -> mapRow(rs), gateway, gatewayOrderId);
            return list.stream().findFirst();
        } catch (DataAccessException e) {
            return Optional.empty();
        }
    }

    public Optional<PaymentOrderRow> findByIdempotencyKey(String idempotencyKey) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null || idempotencyKey == null) {
            return Optional.empty();
        }
        try {
            List<PaymentOrderRow> list = jdbc.query(
                    "SELECT id, community_id, idempotency_key, gateway, reference_type, reference_id, " +
                    "payer_user_id, amount, COALESCE(refunded_amount, 0) AS refunded_amount, status, " +
                    "gateway_order_id, gateway_payment_id, created_at " +
                    "FROM payment_order WHERE idempotency_key = ?",
                    (rs, rowNum) -> mapRow(rs), idempotencyKey);
            return list.stream().findFirst();
        } catch (DataAccessException e) {
            return Optional.empty();
        }
    }

    public boolean existsByGatewayPaymentIdAndStatus(String gatewayPaymentId, String status) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc == null || gatewayPaymentId == null) {
            return false;
        }
        try {
            Integer count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM payment_order WHERE gateway_payment_id = ? AND status = ?",
                    Integer.class, gatewayPaymentId, status);
            return count != null && count > 0;
        } catch (DataAccessException e) {
            return false;
        }
    }

    public void markSuccess(Long orderId, String gatewayPaymentId) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc != null && orderId != null) {
            jdbc.update(
                    "UPDATE payment_order SET status = 'SUCCESS', gateway_payment_id = ?, updated_at = ? WHERE id = ?",
                    gatewayPaymentId, Timestamp.valueOf(LocalDateTime.now()), orderId);
        }
    }

    public void markAwaitingConfirmation(String idempotencyKey, String upiTxnId) {
        JdbcTemplate jdbc = jdbcProvider.getIfAvailable();
        if (jdbc != null && idempotencyKey != null) {
            try {
                jdbc.update(
                        "UPDATE payment_order SET status = 'PENDING_CONFIRMATION', gateway_payment_id = ?, updated_at = ? " +
                        "WHERE idempotency_key = ? AND status = 'INITIATED'",
                        upiTxnId, Timestamp.valueOf(LocalDateTime.now()), idempotencyKey);
            } catch (DataAccessException ignored) {
            }
        }
    }

    private static PaymentOrderRow mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp ts = rs.getTimestamp("created_at");
        return new PaymentOrderRow(
                rs.getLong("id"),
                rs.getObject("community_id") != null ? rs.getLong("community_id") : null,
                rs.getString("idempotency_key"),
                rs.getString("gateway"),
                rs.getString("reference_type"),
                rs.getObject("reference_id") != null ? rs.getLong("reference_id") : null,
                rs.getObject("payer_user_id") != null ? rs.getLong("payer_user_id") : null,
                orZero(rs.getBigDecimal("amount")),
                orZero(rs.getBigDecimal("refunded_amount")),
                rs.getString("status"),
                rs.getString("gateway_order_id"),
                rs.getString("gateway_payment_id"),
                ts != null ? ts.toLocalDateTime() : null
        );
    }

    private static BigDecimal orZero(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
