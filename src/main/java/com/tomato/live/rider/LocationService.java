package com.tomato.live.rider;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Positions live only in Redis. A sorted set of last-seen times decides who is online. */
@Service
public class LocationService {
    private static final String GEO = "riders:geo";
    private static final String SEEN = "riders:seen";
    private static final long OFFLINE_MS = 60_000;

    private final StringRedisTemplate redis;

    public LocationService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void ping(long riderId, double lat, double lng) {
        String id = String.valueOf(riderId);
        redis.opsForGeo().add(GEO, new Point(lng, lat), id);
        redis.opsForZSet().add(SEEN, id, System.currentTimeMillis());
    }

    /** Online riders within the radius, nearest first. */
    public List<Long> nearby(double lat, double lng, double km) {
        var found = redis.opsForGeo().search(GEO, GeoReference.fromCoordinate(lng, lat),
                new Distance(km, Metrics.KILOMETERS),
                RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().sortAscending().limit(200));
        List<Long> ids = new ArrayList<>();
        if (found == null) return ids;
        Set<String> alive = redis.opsForZSet()
                .rangeByScore(SEEN, System.currentTimeMillis() - OFFLINE_MS, Double.MAX_VALUE);
        found.forEach(r -> {
            String id = r.getContent().getName();
            if (alive != null && alive.contains(id)) ids.add(Long.parseLong(id));
        });
        return ids;
    }

    /** {lat, lng}, or null when the rider is unknown or offline. */
    public double[] position(long riderId) {
        String id = String.valueOf(riderId);
        Double seen = redis.opsForZSet().score(SEEN, id);
        if (seen == null || seen < System.currentTimeMillis() - OFFLINE_MS) return null;
        List<Point> p = redis.opsForGeo().position(GEO, id);
        if (p == null || p.isEmpty() || p.get(0) == null) return null;
        return new double[]{p.get(0).getY(), p.get(0).getX()};
    }

    @Scheduled(fixedDelay = 10_000)
    public void dropSilentRiders() {
        Set<String> old = redis.opsForZSet().rangeByScore(SEEN, 0, System.currentTimeMillis() - OFFLINE_MS);
        if (old == null || old.isEmpty()) return;
        redis.opsForZSet().remove(GEO, old.toArray());
        redis.opsForZSet().remove(SEEN, old.toArray());
    }
}
