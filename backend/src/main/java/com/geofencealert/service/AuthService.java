package com.geofencealert.service;

import java.util.Optional;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import com.geofencealert.dto.response.LoginResponse;
import com.geofencealert.exception.ApiException;
import com.geofencealert.exception.ErrorCode;
import com.geofencealert.security.TokenService;
import com.geofencealert.security.UserStore;

@Service
public class AuthService {

    private final UserStore users;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokens;
    /** Compared against when the username is unknown, so both cases take the same time. */
    private final String dummyHash;

    public AuthService(UserStore users, PasswordEncoder passwordEncoder, TokenService tokens) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.tokens = tokens;
        this.dummyHash = passwordEncoder.encode("not-a-real-password");
    }

    public LoginResponse login(String username, String password) {
        Optional<UserStore.Account> account = users.find(username);
        String hash = account.map(UserStore.Account::passwordHash).orElse(dummyHash);
        boolean matches = passwordEncoder.matches(password, hash);
        if (account.isEmpty() || !matches) {
            // Same answer for unknown user and wrong password: no user enumeration.
            throw new ApiException(ErrorCode.UNAUTHENTICATED, "Invalid username or password");
        }
        TokenService.IssuedToken token = tokens.issue(account.get());
        return new LoginResponse(token.value(), "Bearer", token.expiresInSec(),
                new LoginResponse.User(account.get().username(), account.get().role()));
    }
}
