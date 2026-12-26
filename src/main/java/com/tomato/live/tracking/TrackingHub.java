package com.tomato.live.tracking;

import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStore;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Realtime gateway. All sends go through one thread, so events stay in order and never block a request. */
@Component
public class TrackingHub {
    private final Map<Long, List<SseEmitter>> subscribers = new ConcurrentHashMap<>();
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private final OrderStore store;
    private final Eta eta;
    private final JdbcTemplate db;

    public TrackingHub(OrderStore store, Eta eta, JdbcTemplate db) {
        this.store = store;
        this.eta = eta;
        this.db = db;
    }

    public SseEmitter subscribe(long orderId) {
        SseEmitter emitter = new SseEmitter(30 * 60_000L);
        subscribers.computeIfAbsent(orderId, k -> new CopyOnWriteArrayList<>()).add(emitter);
        Runnable remove = () -> remove(orderId, emitter);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(e -> remove.run());
        run(() -> {
            Order o = store.get(orderId);
            send(orderId, emitter, "snapshot", snapshot(o));
            if (o.finished()) emitter.complete();
        });
        return emitter;
    }

    /** Call after the database commit. */
    public void status(long orderId) {
        if (!subscribers.containsKey(orderId)) return;
        run(() -> {
            Order o = store.get(orderId);
            broadcast(orderId, "status", snapshot(o));
            if (o.finished()) subscribers.getOrDefault(orderId, List.of()).forEach(SseEmitter::complete);
        });
    }

    public void riderMoved(long riderId, double lat, double lng) {
        if (subscribers.isEmpty()) return;
        run(() -> db.queryForList(
                        "SELECT id FROM orders WHERE rider_id = ? AND status IN ('ACCEPTED','READY','PICKED_UP')",
                        Long.class, riderId)
                .forEach(orderId -> {
                    if (!subscribers.containsKey(orderId)) return;
                    broadcast(orderId, "location", Map.of("order_id", orderId, "lat", lat, "lng", lng));
                    broadcast(orderId, "eta", etaOf(store.get(orderId)));
                }));
    }

    @Scheduled(fixedDelay = 15_000)
    public void heartbeat() {
        subscribers.keySet().forEach(id -> run(() -> broadcast(id, "eta", etaOf(store.get(id)))));
    }

    private Map<String, Object> snapshot(Order o) {
        Map<String, Object> m = store.json(o);
        m.put("eta_seconds", eta.seconds(o));
        return m;
    }

    private Map<String, Object> etaOf(Order o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("order_id", o.id());
        m.put("status", o.status());
        m.put("eta_seconds", eta.seconds(o));
        return m;
    }

    private void broadcast(long orderId, String event, Object data) {
        subscribers.getOrDefault(orderId, List.of()).forEach(e -> send(orderId, e, event, data));
    }

    private void send(long orderId, SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            remove(orderId, emitter);
        }
    }

    private void remove(long orderId, SseEmitter emitter) {
        subscribers.computeIfPresent(orderId, (k, list) -> {
            list.remove(emitter);
            return list.isEmpty() ? null : list;
        });
    }

    private void run(Runnable task) {
        sender.execute(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                LoggerFactory.getLogger(TrackingHub.class).warn("Tracking update failed", e);
            }
        });
    }

    @PreDestroy
    void stop() {
        sender.shutdownNow();
    }
}
