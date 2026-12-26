package com.tomato.live.order;

import java.math.BigDecimal;

public record Order(long id, long customerId, long restaurantId, Long riderId, String status, String paymentStatus,
                    BigDecimal total, String items, double lat, double lng,
                    double restaurantLat, double restaurantLng) {

    public boolean finished() {
        return status.equals("DELIVERED") || status.equals("CANCELLED");
    }
}
