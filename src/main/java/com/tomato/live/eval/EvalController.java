package com.tomato.live.eval;

import com.tomato.live.auth.Hmac;
import com.tomato.live.auth.Jwt;
import com.tomato.live.auth.UserService;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStore;
import com.tomato.live.payment.PaymentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** Test hooks. These exist only when EVAL_ENABLED=true. */
@RestController
@ConditionalOnProperty(name = "app.eval-enabled", havingValue = "true")
public class EvalController {

    public record Near(double lat, double lng) {
    }

    public record Actors(@Min(0) @Max(1000) int riders, @Min(0) @Max(1000) int restaurants,
                         @Min(0) @Max(1000) int customers, Near near, @Min(1) @Max(5) Integer riderCapacity) {
    }

    private final UserService users;
    private final Jwt jwt;
    private final OrderStore store;
    private final PaymentService payments;
    private final JsonMapper json;
    private final String secret;

    public EvalController(UserService users, Jwt jwt, OrderStore store, PaymentService payments, JsonMapper json,
                          @Value("${app.webhook-secret}") String secret) {
        this.users = users;
        this.jwt = jwt;
        this.store = store;
        this.payments = payments;
        this.json = json;
        this.secret = secret;
    }

    @PostMapping("/api/eval/actors")
    public Map<String, Object> actors(@Valid @RequestBody Actors r) {
        Near near = r.near() != null ? r.near() : new Near(12.9716, 77.5946);
        int capacity = r.riderCapacity() == null ? 2 : r.riderCapacity();
        return Map.of(
                "riders", make(r.riders(), "RIDER", near, capacity),
                "restaurants", make(r.restaurants(), "RESTAURANT", near, capacity),
                "customers", make(r.customers(), "CUSTOMER", near, capacity));
    }

    private List<Map<String, Object>> make(int n, String role, Near near, int capacity) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            // "!" is not a valid password hash, so these accounts can only use their token.
            double lat = near.lat() + ThreadLocalRandom.current().nextDouble(-0.01, 0.01);
            double lng = near.lng() + ThreadLocalRandom.current().nextDouble(-0.01, 0.01);
            long id = users.create(UUID.randomUUID() + "@eval.local", "!", role, lat, lng, capacity);
            String token = jwt.create(id, role);
            list.add(role.equals("RIDER")
                    ? Map.of("id", id, "token", token, "capacity", capacity)
                    : Map.of("id", id, "token", token));
        }
        return list;
    }

    /** Mock payment provider: builds a signed event and sends it through the real checks. */
    @PostMapping("/api/eval/pay/{orderId}")
    public Map<String, Object> pay(@PathVariable long orderId) {
        Order o = store.get(orderId);
        byte[] body = json.writeValueAsString(Map.of(
                "id", "evt_" + UUID.randomUUID(),
                "type", "payment.succeeded",
                "data", Map.of("order_id", o.id(), "amount", o.total()))).getBytes(StandardCharsets.UTF_8);
        long t = Instant.now().getEpochSecond();
        String v1 = HexFormat.of()
                .formatHex(Hmac.sha256(secret, (t + ".").getBytes(StandardCharsets.UTF_8), body));
        payments.verify(body, "t=" + t + ",v1=" + v1);
        return payments.handle(body);
    }
}
