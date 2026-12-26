package com.tomato.live;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tomato.live.auth.AuthUser;
import com.tomato.live.auth.UserService;
import com.tomato.live.common.ApiException;
import com.tomato.live.dispatch.DispatchService;
import com.tomato.live.dispatch.DispatchWorker;
import com.tomato.live.order.OrderController;
import com.tomato.live.order.OrderService;
import com.tomato.live.rider.LocationService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Needs the database and Redis: run "docker compose up -d" first. */
@SpringBootTest
class DispatchRaceTest {
    @Autowired UserService users;
    @Autowired LocationService locations;
    @Autowired OrderService orders;
    @Autowired DispatchService dispatch;
    @Autowired DispatchWorker worker;
    @Autowired JdbcTemplate db;
    @Autowired JsonMapper json;

    @Test
    void parallelDispatchAndAcceptNeverDoubleAssign() throws Exception {
        // A random spot keeps this test's riders apart from other data.
        double lat = ThreadLocalRandom.current().nextDouble(20, 30);
        double lng = ThreadLocalRandom.current().nextDouble(70, 80);
        long customer = user("CUSTOMER", lat, lng);
        long restaurant = user("RESTAURANT", lat, lng);
        List<Long> riders = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            long rider = user("RIDER", lat, lng);
            locations.ping(rider, lat, lng);
            riders.add(rider);
        }

        AuthUser shop = new AuthUser(restaurant, "RESTAURANT");
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            var request = new OrderController.NewOrder(restaurant,
                    List.of(new OrderController.Item("dosa", 1, BigDecimal.TEN)), null);
            String body = orders.create(customer, UUID.randomUUID().toString(), request).body();
            long id = json.readTree(body).path("id").asLong();
            db.update("UPDATE orders SET payment_status = 'PAID' WHERE id = ?", id);
            orders.changeStatus(id, "ACCEPTED", shop);
            orders.changeStatus(id, "READY", shop);
            ids.add(id);
        }

        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<Boolean>> workers = new ArrayList<>();
            for (int i = 0; i < 40; i++) workers.add(worker::runOne);
            pool.invokeAll(workers);
            Thread.sleep(2000);

            int offers = 0;
            for (long rider : riders) {
                List<Map<String, Object>> pending = dispatch.pending(rider);
                assertEquals(2, pending.size(), "each rider holds exactly their capacity");
                offers += pending.size();

                long offerId = ((Number) pending.get(0).get("offer_id")).longValue();
                List<Callable<Boolean>> accepts = new ArrayList<>();
                for (int i = 0; i < 8; i++) {
                    accepts.add(() -> {
                        try {
                            dispatch.accept(rider, offerId);
                            return true;
                        } catch (ApiException e) {
                            return false;
                        }
                    });
                }
                int won = 0;
                for (var result : pool.invokeAll(accepts)) {
                    if (result.get()) won++;
                }
                assertEquals(1, won, "only one parallel accept succeeds");
            }
            assertEquals(10, offers);
        }
        for (long rider : riders) {
            assertEquals(2, db.queryForObject("SELECT load FROM riders WHERE user_id = ?", Integer.class, rider));
        }
    }

    private long user(String role, double lat, double lng) {
        return users.create(UUID.randomUUID() + "@test.local", "!", role, lat, lng, 2);
    }
}
