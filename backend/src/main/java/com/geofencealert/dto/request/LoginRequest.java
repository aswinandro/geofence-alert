package com.geofencealert.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** Body of POST /api/v1/auth/login (LoginRequest in openapi.yaml). */
public record LoginRequest(@NotBlank String username, @NotNull String password) {

    /** Never print the password, e.g. in a log or a validation message. */
    @Override
    public String toString() {
        return "LoginRequest[username=" + username + "]";
    }
}
