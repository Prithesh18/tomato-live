package com.tomato.live.order;

import com.tomato.live.common.ApiException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** All reads of orders, plus the event log and dispatch job queue. */
@Repository
public class OrderStore {
    private static final String SELECT = """
            SELECT o.id, o.customer_id, o.restaurant_id, o.rider_id, o.status, o.payment_status, o.total,
                   o.items::text AS items, o.delivery_lat, o.delivery_lng, r.lat, r.lng
            FROM orders o JOIN restaurants r ON r.user_id = o.restaurant_id
            WHERE o.id = ?""";

    private final JdbcTemplate db;
    private final JsonMapper json;

    public OrderStore(JdbcTemplate db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    public Order get(long id) {
        return query(SELECT, id);
    }

    /** Locks the order row. Every change to an order takes this lock first, which prevents deadlocks. */
    public Order lock(long id) {
        return query(SELECT + " FOR UPDATE OF o", id);
    }

    private Order query(String sql, long id) {
        List<Order> found = db.query(sql, (rs, n) -> new Order(
                rs.getLong("id"), rs.getLong("customer_id"), rs.getLong("restaurant_id"),
                rs.getObject("rider_id", Long.class), rs.getString("status"), rs.getString("payment_status"),
                rs.getBigDecimal("total"), rs.getString("items"),
                rs.getDouble("delivery_lat"), rs.getDouble("delivery_lng"),
                rs.getDouble("lat"), rs.getDouble("lng")), id);
        if (found.isEmpty()) throw ApiException.notFound("Order");
        return found.get(0);
    }

    public Map<String, Object> json(Order o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", o.id());
        m.put("status", o.status());
        m.put("total", o.total());
        m.put("payment_status", o.paymentStatus());
        m.put("customer_id", o.customerId());
        m.put("restaurant_id", o.restaurantId());
        m.put("rider_id", o.riderId());
        m.put("items", json.readTree(o.items()));
        m.put("delivery", Map.of("lat", o.lat(), "lng", o.lng()));
        return m;
    }

    public void event(long orderId, String type) {
        db.update("INSERT INTO order_events (order_id, type, at) VALUES (?, ?, clock_timestamp())", orderId, type);
    }

    /** Seconds since the latest event of this type, or -1 if it never happened. */
    public long secondsSince(long orderId, String type) {
        return db.queryForObject("""
                SELECT coalesce(extract(epoch FROM clock_timestamp() - max(at)), -1)::bigint
                FROM order_events WHERE order_id = ? AND type = ?""", Long.class, orderId, type);
    }

    public void job(String type, long orderId, Long offerId, int delaySeconds) {
        db.update("""
                INSERT INTO jobs (type, order_id, offer_id, run_at)
                VALUES (?, ?, ?, clock_timestamp() + ? * interval '1 second')""",
                type, orderId, offerId, delaySeconds);
    }

    public void release(long riderId) {
        db.update("UPDATE riders SET load = load - 1 WHERE user_id = ? AND load > 0", riderId);
    }
}
