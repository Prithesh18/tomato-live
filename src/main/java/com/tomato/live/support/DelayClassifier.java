package com.tomato.live.support;

import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStore;
import com.tomato.live.tracking.Eta;
import org.springframework.stereotype.Component;

/** Plain rules on real data. The AI only words the answer; it never decides the reason. */
@Component
public class DelayClassifier {

    public record Delay(String reason, boolean late, String detail) {
    }

    private final OrderStore store;

    public DelayClassifier(OrderStore store) {
        this.store = store;
    }

    public Delay classify(Order o) {
        if (o.status().equals("DELIVERED")) return new Delay("COMPLETED", false, "The order was delivered.");
        if (o.status().equals("CANCELLED")) return new Delay("CANCELLED", false, "The order was cancelled.");
        if (o.paymentStatus().equals("PENDING")) {
            return new Delay("PAYMENT_PENDING", false, "We are waiting for the payment to be confirmed.");
        }
        return switch (o.status()) {
            case "PLACED" -> new Delay("WAITING_FOR_RESTAURANT", store.secondsSince(o.id(), "PAID") > 180,
                    "The restaurant has not accepted the order yet.");
            case "ACCEPTED" -> store.secondsSince(o.id(), "ACCEPTED") > Eta.PREP_SECONDS
                    ? new Delay("KITCHEN_SLOW", true, "The kitchen is taking longer than usual.")
                    : new Delay("ON_TIME", false, "The restaurant is preparing the food.");
            case "READY" -> ready(o);
            default -> store.secondsSince(o.id(), "PICKED_UP")
                    > Eta.travelSeconds(o.restaurantLat(), o.restaurantLng(), o.lat(), o.lng()) * 3 / 2 + 300
                    ? new Delay("TRAVEL_SLOW", true, "The rider is taking longer than expected on the road.")
                    : new Delay("ON_TIME", false, "The rider is on the way to you.");
        };
    }

    private Delay ready(Order o) {
        boolean waiting = store.secondsSince(o.id(), "READY") > 120;
        if (o.riderId() != null) {
            return store.secondsSince(o.id(), "READY") > 600
                    ? new Delay("RIDER_SLOW_TO_PICKUP", true, "The rider has not collected the food yet.")
                    : new Delay("ON_TIME", false, "A rider is heading to the restaurant.");
        }
        if (store.secondsSince(o.id(), "OFFER_EXPIRED") >= 0) {
            return new Delay("OFFERS_EXPIRED", waiting, "Riders we asked did not respond, so we are asking others.");
        }
        if (store.secondsSince(o.id(), "OFFERED") >= 0) {
            return new Delay("ON_TIME", false, "We are waiting for a rider to accept.");
        }
        return new Delay("NO_RIDER_AVAILABLE", waiting, "No rider is free nearby yet.");
    }
}
