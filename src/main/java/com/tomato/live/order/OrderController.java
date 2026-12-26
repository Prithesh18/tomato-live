package com.tomato.live.order;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomato.live.auth.AuthUser;
import com.tomato.live.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OrderController {

    public record Item(String name, @Min(1) @Max(100) @JsonAlias("quantity") Integer qty,
                       @DecimalMin("0") @DecimalMax("100000") BigDecimal price) {
        public Item {
            if (name == null) name = "item";
            if (qty == null) qty = 1;
            if (price == null) price = BigDecimal.valueOf(100);
        }
    }

    public record Point(@NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                        @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }

    public record NewOrder(@NotNull Long restaurantId,
                           @NotEmpty @Size(max = 50) List<@NotNull @Valid Item> items,
                           @Valid @JsonAlias({"delivery_location", "dropoff"}) Point delivery) {
    }

    public record Status(@NotBlank @Pattern(regexp = "ACCEPTED|READY|PICKED_UP|DELIVERED|CANCELLED") String status) {
    }

    private final OrderService orders;
    private final OrderStore store;
    private final JdbcTemplate db;

    public OrderController(OrderService orders, OrderStore store, JdbcTemplate db) {
        this.orders = orders;
        this.store = store;
        this.db = db;
    }

    @PostMapping("/api/orders")
    public ResponseEntity<String> create(@RequestAttribute("user") AuthUser user,
                                         @RequestHeader("Idempotency-Key") String key,
                                         @Valid @RequestBody NewOrder body) {
        user.require("CUSTOMER");
        if (key.isBlank() || key.length() > 200) throw ApiException.bad("Idempotency-Key must be 1 to 200 characters");
        OrderService.Created created = orders.create(user.id(), key, body);
        return ResponseEntity.status(201)
                .header("Idempotent-Replay", String.valueOf(created.replay()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(created.body());
    }

    @PostMapping("/api/orders/{id}/status")
    public Map<String, Object> status(@RequestAttribute("user") AuthUser user, @PathVariable long id,
                                      @Valid @RequestBody Status body) {
        return store.json(orders.changeStatus(id, body.status(), user));
    }

    @GetMapping("/api/orders/{id}")
    public Map<String, Object> get(@RequestAttribute("user") AuthUser user, @PathVariable long id) {
        Order o = store.get(id);
        // A rider holding a pending offer may look at the order before accepting it.
        boolean offered = user.is("RIDER") && db.queryForObject(
                "SELECT count(*) FROM offers WHERE order_id = ? AND rider_id = ? AND status = 'PENDING'",
                Long.class, id, user.id()) > 0;
        if (!offered) orders.checkOwner(o, user);
        return store.json(o);
    }
}
