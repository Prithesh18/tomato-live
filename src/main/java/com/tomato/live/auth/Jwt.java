package com.tomato.live.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Small HS256 JWT. The payload is only ever built here, so a pattern is enough to read it. */
@Component
public class Jwt {
    private static final Base64.Encoder ENC = Base64.getUrlEncoder().withoutPadding();
    private static final String HEADER = encode("{\"alg\":\"HS256\",\"typ\":\"JWT\"}");
    private static final Pattern PAYLOAD =
            Pattern.compile("\\{\"sub\":\"(\\d+)\",\"role\":\"([A-Z]+)\",\"exp\":(\\d+)}");

    private final String secret;

    public Jwt(@Value("${app.jwt-secret}") String secret) {
        this.secret = secret;
    }

    public String create(long userId, String role) {
        long exp = Instant.now().getEpochSecond() + 24 * 3600;
        String data = HEADER + "." + encode("{\"sub\":\"" + userId + "\",\"role\":\"" + role + "\",\"exp\":" + exp + "}");
        return data + "." + sign(data);
    }

    /** Returns null when the token is forged, expired or malformed. */
    public AuthUser verify(String token) {
        String[] p = token.split("\\.");
        if (p.length != 3 || !p[0].equals(HEADER)) return null;
        byte[] expected = sign(p[0] + "." + p[1]).getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expected, p[2].getBytes(StandardCharsets.UTF_8))) return null;
        Matcher m = PAYLOAD.matcher(new String(Base64.getUrlDecoder().decode(p[1]), StandardCharsets.UTF_8));
        if (!m.matches() || Long.parseLong(m.group(3)) < Instant.now().getEpochSecond()) return null;
        return new AuthUser(Long.parseLong(m.group(1)), m.group(2));
    }

    private String sign(String data) {
        return ENC.encodeToString(Hmac.sha256(secret, data.getBytes(StandardCharsets.UTF_8)));
    }

    private static String encode(String s) {
        return ENC.encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }
}
