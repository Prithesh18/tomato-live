package com.tomato.live.dispatch;

import com.tomato.live.common.ApiException;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStore;
import com.tomato.live.rider.LocationService;
import com.tomato.live.tracking.TrackingHub;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Safety rules, all enforced by the database:
 * one pending offer and one accepted offer per order (unique indexes), and
 * a rider's capacity is reserved when the offer is made (conditional update plus CHECK).
 */
@Service
public class DispatchService {
    private static final int OFFER_SECONDS = 30;
    private static final int RETRY_SECONDS = 3;

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final OrderStore store;
    private final LocationService locations;
    private final TrackingHub hub;

    public DispatchService(JdbcTemplate db, TransactionTemplate tx, OrderStore store,
                           LocationService locations, TrackingHub hub) {
        this.db = db;
        this.tx = tx;
        this.store = store;
        this.locations = locations;
        this.hub = hub;
    }

    /** Must run inside a transaction. */
    void offer(long orderId) {
        Order o = store.lock(orderId);
        if (!o.status().equals("READY") || o.riderId() != null) return;
        long pending = db.queryForObject(
                "SELECT count(*) FROM offers WHERE order_id = ? AND status = 'PENDING'", Long.class, orderId);
        if (pending > 0) return;

        // Widen the search for orders that have been waiting (surge).
        double radiusKm = store.secondsSince(orderId, "READY") > 60 ? 10 : 5;
        List<Long> near = new ArrayList<>(locations.nearby(o.restaurantLat(), o.restaurantLng(), radiusKm));

        // Batching: try riders already collecting from this restaurant first.
        Set<Long> batching = new HashSet<>(db.queryForList(
                "SELECT rider_id FROM orders WHERE restaurant_id = ? AND status = 'READY' AND rider_id IS NOT NULL",
                Long.class, o.restaurantId()));
        near.sort((a, b) -> Boolean.compare(batching.contains(b), batching.contains(a)));

        Set<Long> tried = new HashSet<>(db.queryForList(
                "SELECT rider_id FROM offers WHERE order_id = ?", Long.class, orderId));
        List<Long> fresh = near.stream().filter(id -> !tried.contains(id)).toList();

        // New riders first; after a full round, earlier riders are asked again.
        if (!reserveAndOffer(orderId, fresh) && !reserveAndOffer(orderId, near)) {
            store.job("DISPATCH", orderId, null, RETRY_SECONDS);
        }
    }

    private boolean reserveAndOffer(long orderId, List<Long> riders) {
        for (long riderId : riders) {
            int reserved = db.update(
                    "UPDATE riders SET load = load + 1 WHERE user_id = ? AND load < capacity", riderId);
            if (reserved == 0) continue;
            long offerId = db.queryForObject("""
                    INSERT INTO offers (order_id, rider_id, expires_at)
                    VALUES (?, ?, clock_timestamp() + ? * interval '1 second') RETURNING id""",
                    Long.class, orderId, riderId, OFFER_SECONDS);
            store.job("EXPIRE", orderId, offerId, OFFER_SECONDS);
            store.event(orderId, "OFFERED");
            return true;
        }
        return false;
    }

    /** Must run inside a transaction. */
    void expire(long orderId, long offerId) {
        store.lock(orderId);
        List<Long> rider = db.queryForList(
                "UPDATE offers SET status = 'EXPIRED' WHERE id = ? AND status = 'PENDING' RETURNING rider_id",
                Long.class, offerId);
        if (rider.isEmpty()) return;
        store.release(rider.get(0));
        store.event(orderId, "OFFER_EXPIRED");
        store.job("DISPATCH", orderId, null, 0);
    }

    public Order accept(long riderId, long offerId) {
        List<Long> found = db.queryForList(
                "SELECT order_id FROM offers WHERE id = ? AND rider_id = ?", Long.class, offerId, riderId);
        if (found.isEmpty()) throw ApiException.notFound("Offer");
        long orderId = found.get(0);

        tx.executeWithoutResult(s -> {
            Order o = store.lock(orderId);
            int accepted = !o.status().equals("READY") || o.riderId() != null ? 0 : db.update("""
                    UPDATE offers SET status = 'ACCEPTED'
                    WHERE id = ? AND rider_id = ? AND status = 'PENDING' AND expires_at > clock_timestamp()""",
                    offerId, riderId);
            if (accepted == 0) {
                throw ApiException.conflict("OFFER_NOT_AVAILABLE", "This offer has expired or was already handled");
            }
            db.update("UPDATE orders SET rider_id = ?, updated_at = now() WHERE id = ?", riderId, orderId);
            store.event(orderId, "ASSIGNED");
        });
        hub.status(orderId);
        return store.get(orderId);
    }

    public List<Map<String, Object>> pending(long riderId) {
        return db.queryForList("""
                SELECT id AS offer_id, order_id FROM offers
                WHERE rider_id = ? AND status = 'PENDING' AND expires_at > clock_timestamp()
                ORDER BY id""", riderId);
    }
}
