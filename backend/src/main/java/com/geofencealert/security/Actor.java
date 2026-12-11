package com.geofencealert.security;

import org.springframework.security.core.Authentication;

import com.geofencealert.domain.Role;

/** The signed-in user making a request: username (token subject) and role (token claim). */
public record Actor(String username, Role role) {

    public boolean isSupervisor() {
        return role == Role.SUPERVISOR;
    }

    public static Actor from(Authentication authentication) {
        Role role = authentication.getAuthorities().stream()
                .map(a -> a.getAuthority())
                .filter(a -> a.startsWith("ROLE_"))
                .map(a -> Role.valueOf(a.substring("ROLE_".length())))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Authenticated request without a role"));
        return new Actor(authentication.getName(), role);
    }
}
