import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.*;

/** Run from the project folder:  java simulator/Simulator.java [baseUrl]  (needs EVAL_ENABLED=true) */
public class Simulator {
    static final int RIDERS = 100, ORDERS = 200;
    static final double LAT = 12.9716, LNG = 77.5946;
    static String base = "http://localhost:8080";
    static final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(10)).build();
    static final ScheduledExecutorService pool = Executors.newScheduledThreadPool(32);

    record Actor(long id, String token) {}

    static final Map<Long, Long> orderRider = new ConcurrentHashMap<>();
    static final Map<Long, Actor> orderRestaurant = new ConcurrentHashMap<>();
    static final Map<Long, AtomicInteger> carrying = new ConcurrentHashMap<>();
    static final AtomicInteger delivered = new AtomicInteger(), created = new AtomicInteger(),
            doubles = new AtomicInteger(), overloads = new AtomicInteger(), errors = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        if (args.length > 0) base = args[0].replaceAll("/$", "");
        String actors = post("/api/eval/actors", null, "{\"riders\":" + RIDERS
                + ",\"restaurants\":10,\"customers\":20,\"rider_capacity\":2,\"near\":{\"lat\":" + LAT
                + ",\"lng\":" + LNG + "}}", null);
        List<Actor> riders = actors(actors, "riders");
        List<Actor> restaurants = actors(actors, "restaurants");
        List<Actor> customers = actors(actors, "customers");

        for (Actor r : riders) {
            double lat = LAT + Math.random() * 0.02 - 0.01, lng = LNG + Math.random() * 0.02 - 0.01;
            double[] at = {lat, lng};
            pool.scheduleAtFixedRate(() -> safe(() -> {
                at[0] += Math.random() * 0.0004 - 0.0002;
                at[1] += Math.random() * 0.0004 - 0.0002;
                post("/api/riders/" + r.id + "/location", r.token,
                        "{\"lat\":" + at[0] + ",\"lng\":" + at[1] + "}", null);
            }), 0, 5, TimeUnit.SECONDS);
            pool.scheduleWithFixedDelay(() -> safe(() -> poll(r)), 1000, 1000, TimeUnit.MILLISECONDS);
        }

        long start = System.currentTimeMillis();
        for (int i = 0; i < ORDERS; i++) {
            Actor customer = customers.get(i % customers.size());
            Actor shop = restaurants.get(i % restaurants.size());
            // 200 orders spread over 80 seconds.
            pool.schedule(() -> safe(() -> order(customer, shop)), i * 400L, TimeUnit.MILLISECONDS);
        }

        while (delivered.get() < ORDERS && System.currentTimeMillis() - start < 480_000) {
            Thread.sleep(5000);
            System.out.printf("created %d, assigned %d, delivered %d, errors %d%n",
                    created.get(), orderRider.size(), delivered.get(), errors.get());
        }
        System.out.printf("%nRESULT: delivered %d/%d, double assignments %d, over capacity %d, errors %d, %d s%n",
                delivered.get(), ORDERS, doubles.get(), overloads.get(), errors.get(),
                (System.currentTimeMillis() - start) / 1000);
        pool.shutdownNow();
        System.exit(delivered.get() == ORDERS && doubles.get() == 0 && overloads.get() == 0 ? 0 : 1);
    }

    static void order(Actor customer, Actor shop) throws Exception {
        String body = post("/api/orders", customer.token, "{\"restaurant_id\":" + shop.id
                + ",\"items\":[{\"name\":\"biryani\",\"qty\":1,\"price\":150}],\"delivery\":{\"lat\":"
                + (LAT + Math.random() * 0.02 - 0.01) + ",\"lng\":" + (LNG + Math.random() * 0.02 - 0.01) + "}}",
                UUID.randomUUID().toString());
        long id = number(body, "id");
        orderRestaurant.put(id, shop);
        created.incrementAndGet();
        post("/api/eval/pay/" + id, null, "", null);
        post("/api/orders/" + id + "/status", shop.token, "{\"status\":\"ACCEPTED\"}", null);
        post("/api/orders/" + id + "/status", shop.token, "{\"status\":\"READY\"}", null);
    }

    static void poll(Actor rider) throws Exception {
        String offers = send(request("/api/riders/" + rider.id + "/offers", rider.token).GET().build());
        Matcher m = Pattern.compile("\\{[^{}]*\"offer_id\"[^{}]*}").matcher(offers);
        while (m.find()) {
            long offer = number(m.group(), "offer_id"), order = number(m.group(), "order_id");
            post("/api/riders/" + rider.id + "/offers/" + offer + "/accept", rider.token, "", null);
            if (orderRider.putIfAbsent(order, rider.id) != null) doubles.incrementAndGet();
            AtomicInteger load = carrying.computeIfAbsent(rider.id, k -> new AtomicInteger());
            if (load.incrementAndGet() > 2) overloads.incrementAndGet();
            pool.schedule(() -> safe(() -> {
                post("/api/orders/" + order + "/status", rider.token, "{\"status\":\"PICKED_UP\"}", null);
                pool.schedule(() -> safe(() -> {
                    load.decrementAndGet();
                    post("/api/orders/" + order + "/status", rider.token, "{\"status\":\"DELIVERED\"}", null);
                    delivered.incrementAndGet();
                }), 3, TimeUnit.SECONDS);
            }), 3, TimeUnit.SECONDS);
        }
    }

    interface Job { void run() throws Exception; }

    static void safe(Job job) {
        try {
            job.run();
        } catch (Exception e) {
            if (errors.incrementAndGet() <= 10) System.out.println("error: " + e.getMessage());
        }
    }

    static HttpRequest.Builder request(String path, String token) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(120)).header("Content-Type", "application/json");
        if (token != null) b.header("Authorization", "Bearer " + token);
        return b;
    }

    static String post(String path, String token, String body, String key) throws Exception {
        HttpRequest.Builder b = request(path, token).POST(HttpRequest.BodyPublishers.ofString(body));
        if (key != null) b.header("Idempotency-Key", key);
        return send(b.build());
    }

    static String send(HttpRequest r) throws Exception {
        HttpResponse<String> res = http.send(r, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() >= 300) {
            throw new IllegalStateException(r.uri().getPath() + " -> " + res.statusCode() + " " + res.body());
        }
        return res.body();
    }

    static long number(String json, String field) {
        Matcher m = Pattern.compile("\"" + field + "\":(\\d+)").matcher(json);
        if (!m.find()) throw new IllegalStateException("no " + field + " in " + json);
        return Long.parseLong(m.group(1));
    }

    static List<Actor> actors(String json, String key) {
        Matcher array = Pattern.compile("\"" + key + "\":\\[(.*?)]").matcher(json);
        if (!array.find()) throw new IllegalStateException("no " + key);
        List<Actor> list = new ArrayList<>();
        Matcher object = Pattern.compile("\\{[^{}]*}").matcher(array.group(1));
        while (object.find()) {
            Matcher token = Pattern.compile("\"token\":\"([^\"]+)\"").matcher(object.group());
            token.find();
            list.add(new Actor(number(object.group(), "id"), token.group(1)));
        }
        return list;
    }
}
