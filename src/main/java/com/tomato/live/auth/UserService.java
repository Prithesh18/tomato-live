package com.tomato.live.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class UserService {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    public UserService(JdbcTemplate db, TransactionTemplate tx) {
        this.db = db;
        this.tx = tx;
    }

    public long create(String email, String passwordHash, String role, Double lat, Double lng, int capacity) {
        return tx.execute(s -> {
            long id = db.queryForObject(
                    "INSERT INTO users (email, password_hash, role) VALUES (?, ?, ?) RETURNING id",
                    Long.class, email, passwordHash, role);
            if (role.equals("RESTAURANT")) {
                db.update("INSERT INTO restaurants (user_id, lat, lng) VALUES (?, ?, ?)", id, lat, lng);
            }
            if (role.equals("RIDER")) {
                db.update("INSERT INTO riders (user_id, capacity) VALUES (?, ?)", id, capacity);
            }
            return id;
        });
    }
}
