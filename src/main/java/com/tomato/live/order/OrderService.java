package com.tomato.live.order;

import com.tomato.live.auth.AuthUser;
import com.tomato.live.common.ApiException;
import com.tomato.live.tracking.TrackingHub;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
public class OrderService {
    /** Every legal transition. Anything not listed is rejected. */
    private static final Map<String, Set<String>> NEXT = Map.of(
            "PLACED", Set.of("ACCEPTED", "CANCELLED"),
            "ACCEPTED", Set.of("READY", "CANCELLED"),
            "READY", Set.of("PICKED_UP", "CANCELLED"),
            "PICKED_UP", Set.of("DELIVERED"),
            "DELIVERED", Set.of(),
            "CANCELLED", Set.of());

    public record Created(String body, boolean replay) {
    }

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final OrderStore store;
    private final JsonMapper json;
    private final TrackingHub hub;

    public OrderService(JdbcTemplate db, TransactionTemplate tx, OrderStore store, JsonMapper json, TrackingHub hub) {
        this.db = db;
        this.tx = tx;
        this.store = store;
        this.json = json;
        this.hub = hub;
    }

    public Created create(long customerId, String key, OrderController.NewOrder r) {
        String requestJson = json.writeValueAsString(r);
        String hash = sha256(requestJson);
        BigDecimal total = r.items().stream()
                .map(i -> i.price().multiply(BigDecimal.valueOf(i.qty())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        return tx.execute(s -> {
            // A concurrent request with the same key waits here until the first one commits.
            int inserted = db.update("""
                    INSERT INTO idempotency_keys (user_id, key, request_hash) VALUES (?, ?, ?)
                    ON CONFLICT DO NOTHING""", customerId, key, hash);
            if (inserted == 0) {
                Map<String, Object> old = db.queryForMap(
                        "SELECT request_hash, response FROM idempotency_keys WHERE user_id = ? AND key = ?",
                        customerId, key);
                if (!hash.equals(old.get("request_hash"))) {
                    throw ApiException.conflict("IDEMPOTENCY_KEY_REUSED", "This key was used with a different body");
                }
                return new Created((String) old.get("response"), true);
            }
            List<Map<String, Object>> restaurant = db.queryForList(
                    "SELECT lat, lng FROM restaurants WHERE user_id = ?", r.restaurantId());
            if (restaurant.isEmpty()) throw ApiException.bad("Unknown restaurant_id");
            double lat = r.delivery() != null ? r.delivery().lat() : (Double) restaurant.get(0).get("lat");
            double lng = r.delivery() != null ? r.delivery().lng() : (Double) restaurant.get(0).get("lng");

            long id = db.queryForObject("""
                    INSERT INTO orders (customer_id, restaurant_id, total, items, delivery_lat, delivery_lng)
                    VALUES (?, ?, ?, ?::jsonb, ?, ?) RETURNING id""",
                    Long.class, customerId, r.restaurantId(), total,
                    json.writeValueAsString(r.items()), lat, lng);
            store.event(id, "PLACED");
            String body = json.writeValueAsString(store.json(store.get(id)));
            db.update("UPDATE idempotency_keys SET response = ? WHERE user_id = ? AND key = ?", body, customerId, key);
            return new Created(body, false);
        });
    }

    public Order changeStatus(long orderId, String to, AuthUser user) {
        tx.executeWithoutResult(s -> {
            Order o = store.lock(orderId);
            checkOwner(o, user);
            if (!NEXT.get(o.status()).contains(to)) {
                throw ApiException.conflict("ILLEGAL_TRANSITION", "Cannot go from " + o.status() + " to " + to);
            }
            checkRole(o, to, user);
            if (to.equals("ACCEPTED") && !o.paymentStatus().equals("PAID")) {
                throw ApiException.conflict("PAYMENT_REQUIRED", "The order is not paid yet");
            }
            if (to.equals("PICKED_UP") && o.riderId() == null) {
                throw ApiException.conflict("NO_RIDER", "No rider has accepted this order");
            }
            db.update("UPDATE orders SET status = ?, updated_at = now() WHERE id = ?", to, orderId);
            store.event(orderId, to);

            if (to.equals("READY")) store.job("DISPATCH", orderId, null, 0);
            if (to.equals("CANCELLED")) {
                db.queryForList("""
                        UPDATE offers SET status = 'CANCELLED' WHERE order_id = ? AND status = 'PENDING'
                        RETURNING rider_id""", Long.class, orderId).forEach(store::release);
            }
            if ((to.equals("CANCELLED") || to.equals("DELIVERED")) && o.riderId() != null) {
                store.release(o.riderId());
            }
        });
        hub.status(orderId);
        return store.get(orderId);
    }

    public void checkOwner(Order o, AuthUser u) {
        boolean ok = switch (u.role()) {
            case "ADMIN" -> true;
            case "CUSTOMER" -> o.customerId() == u.id();
            case "RESTAURANT" -> o.restaurantId() == u.id();
            case "RIDER" -> o.riderId() != null && o.riderId() == u.id();
            default -> false;
        };
        if (!ok) throw ApiException.forbidden();
    }

    private void checkRole(Order o, String to, AuthUser u) {
        switch (to) {
            case "ACCEPTED", "READY" -> u.require("RESTAURANT", "ADMIN");
            case "PICKED_UP", "DELIVERED" -> u.require("RIDER", "ADMIN");
            case "CANCELLED" -> {
                u.require("CUSTOMER", "RESTAURANT", "ADMIN");
                if (u.is("CUSTOMER") && !o.status().equals("PLACED")) {
                    throw ApiException.conflict("TOO_LATE", "The restaurant has already accepted this order");
                }
            }
            default -> throw ApiException.bad("Unknown status");
        }
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
