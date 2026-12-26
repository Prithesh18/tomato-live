package com.tomato.live.rider;

import com.tomato.live.auth.AuthUser;
import com.tomato.live.common.ApiException;
import com.tomato.live.dispatch.DispatchService;
import com.tomato.live.order.OrderStore;
import com.tomato.live.tracking.TrackingHub;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class RiderController {

    public record Ping(@NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                       @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {
    }

    private final LocationService locations;
    private final DispatchService dispatch;
    private final OrderStore store;
    private final TrackingHub hub;

    public RiderController(LocationService locations, DispatchService dispatch, OrderStore store, TrackingHub hub) {
        this.locations = locations;
        this.dispatch = dispatch;
        this.store = store;
        this.hub = hub;
    }

    private void self(AuthUser user, long id) {
        user.require("RIDER");
        if (user.id() != id) throw ApiException.forbidden();
    }

    @PostMapping("/api/riders/{id}/location")
    public Map<String, Object> location(@RequestAttribute("user") AuthUser user, @PathVariable long id,
                                        @Valid @RequestBody Ping ping) {
        self(user, id);
        locations.ping(id, ping.lat(), ping.lng());
        hub.riderMoved(id, ping.lat(), ping.lng());
        return Map.of("ok", true);
    }

    @GetMapping("/api/riders/{id}/offers")
    public Map<String, Object> offers(@RequestAttribute("user") AuthUser user, @PathVariable long id) {
        self(user, id);
        return Map.of("offers", dispatch.pending(id));
    }

    @PostMapping("/api/riders/{id}/offers/{offerId}/accept")
    public Map<String, Object> accept(@RequestAttribute("user") AuthUser user, @PathVariable long id,
                                      @PathVariable long offerId) {
        self(user, id);
        return store.json(dispatch.accept(id, offerId));
    }
}
