package com.tomato.live.auth;

import com.tomato.live.common.ApiException;
import java.util.Arrays;

public record AuthUser(long id, String role) {

    public boolean is(String r) {
        return role.equals(r);
    }

    public void require(String... roles) {
        if (!Arrays.asList(roles).contains(role)) throw ApiException.forbidden();
    }
}
