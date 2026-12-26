package com.tomato.live.support;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomato.live.auth.AuthUser;
import com.tomato.live.common.ApiException;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStore;
import com.tomato.live.tracking.Eta;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SupportController {
    private static final Pattern STATUS = Pattern.compile("PLACED|ACCEPTED|READY|PICKED_UP|DELIVERED|CANCELLED");

    public record Ask(@NotBlank @Size(max = 500) @JsonAlias("message") String question, Long orderId) {
    }

    private final JdbcTemplate db;
    private final OrderStore store;
    private final DelayClassifier classifier;
    private final Eta eta;
    private final AiClient ai;

    public SupportController(JdbcTemplate db, OrderStore store, DelayClassifier classifier, Eta eta, AiClient ai) {
        this.db = db;
        this.store = store;
        this.classifier = classifier;
        this.eta = eta;
        this.ai = ai;
    }

    @PostMapping("/api/support/ask")
    public Map<String, Object> ask(@RequestAttribute("user") AuthUser user, @Valid @RequestBody Ask body) {
        user.require("CUSTOMER", "ADMIN");
        Long orderId = body.orderId();
        if (orderId == null) {
            List<Long> latest = db.queryForList(
                    "SELECT id FROM orders WHERE customer_id = ? ORDER BY id DESC LIMIT 1", Long.class, user.id());
            if (latest.isEmpty()) throw ApiException.notFound("Order");
            orderId = latest.get(0);
        }
        Order o = store.get(orderId);
        // Same answer for "missing" and "not yours", so order ids cannot be probed.
        if (!user.is("ADMIN") && o.customerId() != user.id()) throw ApiException.notFound("Order");

        DelayClassifier.Delay delay = classifier.classify(o);
        Long seconds = eta.seconds(o);
        String text = ai.answer(body.question(), o.id(), id -> facts(store.get(id)));
        boolean fromAi = text != null && STATUS.matcher(text).results().allMatch(m -> m.group().equals(o.status()));

        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("order_id", o.id());
        reply.put("status", o.status());
        reply.put("delay_reason", delay.reason());
        reply.put("late", delay.late());
        reply.put("eta_seconds", seconds);
        reply.put("answer", fromAi ? text : "Order " + o.id() + " is " + o.status() + ". " + delay.detail()
                + (seconds == null ? "" : " Expected in about " + Math.max(1, seconds / 60) + " minutes."));
        reply.put("source", fromAi ? "ai" : "rules");
        return reply;
    }

    private Map<String, Object> facts(Order o) {
        DelayClassifier.Delay delay = classifier.classify(o);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("order_id", o.id());
        m.put("status", o.status());
        m.put("payment_status", o.paymentStatus());
        m.put("rider_assigned", o.riderId() != null);
        m.put("eta_seconds", eta.seconds(o));
        m.put("delay_reason", delay.reason());
        m.put("late", delay.late());
        m.put("detail", delay.detail());
        return m;
    }

    /** Delay reasons of all open orders, for operations. */
    @GetMapping("/api/admin/delays")
    public Map<String, Object> delays(@RequestAttribute("user") AuthUser user) {
        user.require("ADMIN");
        List<Map<String, Object>> rows = db.queryForList(
                        "SELECT id FROM orders WHERE status NOT IN ('DELIVERED','CANCELLED') ORDER BY id LIMIT 500",
                        Long.class)
                .stream().map(id -> facts(store.get(id))).toList();
        return Map.of("orders", rows);
    }
}
