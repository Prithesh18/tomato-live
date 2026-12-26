package com.tomato.live.tracking;

import com.tomato.live.auth.AuthUser;
import com.tomato.live.order.OrderService;
import com.tomato.live.order.OrderStore;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public class TrackController {
    private final TrackingHub hub;
    private final OrderStore store;
    private final OrderService orders;

    public TrackController(TrackingHub hub, OrderStore store, OrderService orders) {
        this.hub = hub;
        this.store = store;
        this.orders = orders;
    }

    @GetMapping(value = "/api/orders/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter track(@RequestAttribute("user") AuthUser user, @PathVariable long id) {
        orders.checkOwner(store.get(id), user);
        return hub.subscribe(id);
    }
}
