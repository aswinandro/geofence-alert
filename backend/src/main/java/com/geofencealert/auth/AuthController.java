package com.geofencealert.auth;

import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** POST /api/v1/auth/login from the fixed contract. */
@RestController
@RequestMapping("/api/v1/auth")
@Validated
public class AuthController {

    public record LoginRequest(@NotBlank String username, @NotNull String password) {
    }

    public record LoginUser(String username, Role role) {
    }

    public record LoginResponse(String accessToken, String tokenType, long expiresInSec, LoginUser user) {
    }

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        AuthService.LoginResult result = authService.login(request.username(), request.password());
        return new LoginResponse(result.token().value(), "Bearer", result.token().expiresInSec(),
                new LoginUser(result.account().username(), result.account().role()));
    }
}
