package com.geofencealert.dto.response;

import com.geofencealert.domain.Role;

/** Response of POST /api/v1/auth/login (LoginResponse in openapi.yaml). */
public record LoginResponse(String accessToken, String tokenType, long expiresInSec, User user) {

    public record User(String username, Role role) {
    }

    @Override
    public String toString() {
        return "LoginResponse[user=" + user + "]";   // never print the token
    }
}
