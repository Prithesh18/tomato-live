package com.tomato.live.auth;

import com.tomato.live.common.ErrorHandler;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** Checks the JWT and applies simple per-second / per-minute rate limits. */
@Component
public class AuthFilter extends OncePerRequestFilter {
    private record Window(long slot, int count) {
    }

    private final Jwt jwt;
    private final JsonMapper json;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public AuthFilter(Jwt jwt, JsonMapper json) {
        this.jwt = jwt;
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String path = req.getServletPath() + (req.getPathInfo() == null ? "" : req.getPathInfo());

        if (path.startsWith("/api/auth/") && !allow("auth:" + req.getRemoteAddr(), 60, 30)) {
            error(res, 429, "RATE_LIMITED", "Too many attempts, try again in a minute");
            return;
        }
        boolean open = !path.startsWith("/api/") || path.equals("/api/health") || path.startsWith("/api/auth/")
                || path.startsWith("/api/eval/") || path.equals("/api/payments/webhook");
        if (open) {
            chain.doFilter(req, res);
            return;
        }

        String header = req.getHeader("Authorization");
        String token = header != null && header.startsWith("Bearer ") ? header.substring(7) : null;
        // Browser EventSource cannot send headers, so tracking also accepts a query parameter.
        if (token == null && path.endsWith("/track")) token = req.getParameter("access_token");

        AuthUser user = null;
        try {
            if (token != null) user = jwt.verify(token);
        } catch (IllegalArgumentException ignored) {
            // Bad base64: treated as an invalid token.
        }
        if (user == null) {
            error(res, 401, "UNAUTHORIZED", "A valid Bearer token is required");
            return;
        }
        if (path.endsWith("/location") && !allow("loc:" + user.id(), 1, 5)
                || path.startsWith("/api/support/") && !allow("ai:" + user.id(), 60, 20)) {
            error(res, 429, "RATE_LIMITED", "Slow down");
            return;
        }
        req.setAttribute("user", user);
        chain.doFilter(req, res);
    }

    private boolean allow(String key, int seconds, int limit) {
        long slot = System.currentTimeMillis() / (seconds * 1000L);
        Window w = windows.merge(key, new Window(slot, 1),
                (old, now) -> old.slot() == slot ? new Window(slot, old.count() + 1) : now);
        return w.count() <= limit;
    }

    private void error(HttpServletResponse res, int status, String code, String message) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json");
        res.getWriter().write(json.writeValueAsString(ErrorHandler.body(code, message)));
    }
}
