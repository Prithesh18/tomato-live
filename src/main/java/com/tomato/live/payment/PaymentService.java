package com.tomato.live.payment;

import com.tomato.live.auth.Hmac;
import com.tomato.live.common.ApiException;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStore;
import com.tomato.live.tracking.TrackingHub;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
public class PaymentService {
    private static final long TOLERANCE_SECONDS = 300;

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final OrderStore store;
    private final TrackingHub hub;
    private final JsonMapper json;
    private final String secret;

    public PaymentService(JdbcTemplate db, TransactionTemplate tx, OrderStore store, TrackingHub hub,
                          JsonMapper json, @Value("${app.webhook-secret}") String secret) {
        this.db = db;
        this.tx = tx;
        this.store = store;
        this.hub = hub;
        this.json = json;
        this.secret = secret;
    }

    /** Header format: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")> */
    public void verify(byte[] body, String header) {
        String t = null;
        String v1 = null;
        if (header != null) {
            for (String part : header.split(",")) {
                if (part.startsWith("t=")) t = part.substring(2);
                if (part.startsWith("v1=")) v1 = part.substring(3);
            }
        }
        if (t == null || v1 == null || !t.matches("\\d{1,12}")) throw badSignature();
        byte[] expected = HexFormat.of()
                .formatHex(Hmac.sha256(secret, (t + ".").getBytes(StandardCharsets.UTF_8), body))
                .getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expected, v1.getBytes(StandardCharsets.UTF_8))) throw badSignature();
        if (Math.abs(Instant.now().getEpochSecond() - Long.parseLong(t)) > TOLERANCE_SECONDS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "STALE_SIGNATURE", "Timestamp is too old");
        }
    }

    private static ApiException badSignature() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "BAD_SIGNATURE", "Signature check failed");
    }

    public Map<String, Object> handle(byte[] body) {
        JsonNode event;
        try {
            event = json.readTree(body);
        } catch (JacksonException e) {
            throw ApiException.bad("Body is not valid JSON");
        }
        String eventId = event.path("id").asString("");
        String type = event.path("type").asString("");
        if (eventId.isBlank()) throw ApiException.bad("id is required");
        if (!type.equals("payment.succeeded")) return Map.of("received", true, "ignored", true);

        long orderId;
        BigDecimal amount;
        try {
            orderId = Long.parseLong(event.path("data").path("order_id").asString(""));
            amount = new BigDecimal(event.path("data").path("amount").asString(""));
        } catch (NumberFormatException e) {
            throw ApiException.bad("data.order_id and data.amount are required numbers");
        }

        boolean fresh = tx.execute(s -> {
            if (db.update("INSERT INTO payment_events (event_id) VALUES (?) ON CONFLICT DO NOTHING", eventId) == 0) {
                return false;
            }
            Order o = store.lock(orderId);
            // Throwing rolls back the event id too, so a corrected event can be sent again.
            if (amount.compareTo(o.total()) != 0) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "AMOUNT_MISMATCH", "Amount does not match the total");
            }
            if (!o.status().equals("CANCELLED") && !o.paymentStatus().equals("PAID")) {
                db.update("UPDATE orders SET payment_status = 'PAID', updated_at = now() WHERE id = ?", orderId);
                store.event(orderId, "PAID");
            }
            return true;
        });
        if (fresh) hub.status(orderId);
        return Map.of("received", true, "duplicate", !fresh);
    }
}
