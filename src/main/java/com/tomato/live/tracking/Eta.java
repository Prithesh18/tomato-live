package com.tomato.live.tracking;

import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStore;
import com.tomato.live.rider.LocationService;
import org.springframework.stereotype.Component;

@Component
public class Eta {
    public static final int PREP_SECONDS = 600;
    private static final double SPEED_MPS = 20_000.0 / 3600;
    private static final double ROAD_FACTOR = 1.3;
    private static final int SEARCH_SECONDS = 120;

    private final OrderStore store;
    private final LocationService locations;

    public Eta(OrderStore store, LocationService locations) {
        this.store = store;
        this.locations = locations;
    }

    public static long travelSeconds(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double meters = 2 * 6_371_000 * Math.asin(Math.sqrt(a));
        return Math.round(meters * ROAD_FACTOR / SPEED_MPS);
    }

    /** Estimated seconds until delivery, or null when the order is finished. */
    public Long seconds(Order o) {
        if (o.finished()) return null;
        double[] rider = o.riderId() == null ? null : locations.position(o.riderId());
        long lastLeg = travelSeconds(o.restaurantLat(), o.restaurantLng(), o.lat(), o.lng());

        if (o.status().equals("PICKED_UP")) {
            return rider == null ? lastLeg : travelSeconds(rider[0], rider[1], o.lat(), o.lng());
        }
        long cooking = switch (o.status()) {
            case "PLACED" -> PREP_SECONDS;
            case "ACCEPTED" -> Math.max(60, PREP_SECONDS - Math.max(0, store.secondsSince(o.id(), "ACCEPTED")));
            default -> 0;
        };
        long toRestaurant = rider == null ? SEARCH_SECONDS
                : travelSeconds(rider[0], rider[1], o.restaurantLat(), o.restaurantLng());
        return Math.max(cooking, toRestaurant) + lastLeg;
    }
}
