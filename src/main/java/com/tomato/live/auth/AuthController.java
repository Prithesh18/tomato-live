package com.tomato.live.auth;

import com.tomato.live.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuthController implements ApplicationRunner {

    public record Register(@NotBlank @Email String email, @NotBlank @Size(min = 8, max = 72) String password,
                           @NotBlank @Pattern(regexp = "CUSTOMER|RESTAURANT|RIDER") String role,
                           @DecimalMin("-85") @DecimalMax("85") Double lat,
                           @DecimalMin("-180") @DecimalMax("180") Double lng,
                           @Min(1) @Max(5) Integer capacity) {
    }

    public record Login(@NotBlank String email, @NotBlank String password) {
    }

    private final UserService users;
    private final JdbcTemplate db;
    private final Jwt jwt;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
    private final String adminEmail;
    private final String adminPassword;

    public AuthController(UserService users, JdbcTemplate db, Jwt jwt,
                          @Value("${app.admin-email}") String adminEmail,
                          @Value("${app.admin-password}") String adminPassword) {
        this.users = users;
        this.db = db;
        this.jwt = jwt;
        this.adminEmail = adminEmail;
        this.adminPassword = adminPassword;
    }

    @PostMapping("/api/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> register(@Valid @RequestBody Register r) {
        if (r.role().equals("RESTAURANT") && (r.lat() == null || r.lng() == null)) {
            throw ApiException.bad("A restaurant needs lat and lng");
        }
        try {
            long id = users.create(r.email().toLowerCase(), passwords.encode(r.password()), r.role(),
                    r.lat(), r.lng(), r.capacity() == null ? 2 : r.capacity());
            return Map.of("id", id, "role", r.role(), "token", jwt.create(id, r.role()));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("EMAIL_TAKEN", "This email is already registered");
        }
    }

    @PostMapping("/api/auth/login")
    public Map<String, Object> login(@Valid @RequestBody Login r) {
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT id, role, password_hash FROM users WHERE email = ?", r.email().toLowerCase());
        if (rows.isEmpty() || !passwords.matches(r.password(), (String) rows.get(0).get("password_hash"))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Wrong email or password");
        }
        long id = ((Number) rows.get(0).get("id")).longValue();
        String role = (String) rows.get(0).get("role");
        return Map.of("id", id, "role", role, "token", jwt.create(id, role));
    }

    /** Creates the admin account at startup when ADMIN_EMAIL and ADMIN_PASSWORD are set. */
    @Override
    public void run(ApplicationArguments args) {
        if (adminEmail.isBlank() || adminPassword.isBlank()) return;
        db.update("INSERT INTO users (email, password_hash, role) VALUES (?, ?, 'ADMIN') ON CONFLICT (email) DO NOTHING",
                adminEmail.toLowerCase(), passwords.encode(adminPassword));
    }
}
