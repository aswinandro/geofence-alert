package com.geofencealert.auth;

import java.util.Optional;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import com.geofencealert.common.error.ApiException;
import com.geofencealert.common.error.ErrorCode;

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

    public record LoginResult(TokenService.IssuedToken token, UserStore.Account account) {
    }

    public LoginResult login(String username, String password) {
        Optional<UserStore.Account> account = users.find(username);
        String hash = account.map(UserStore.Account::passwordHash).orElse(dummyHash);
        boolean matches = passwordEncoder.matches(password, hash);
        if (account.isEmpty() || !matches) {
            // Same answer for unknown user and wrong password: no user enumeration.
            throw new ApiException(ErrorCode.UNAUTHENTICATED, "Invalid username or password");
        }
        return new LoginResult(tokens.issue(account.get()), account.get());
    }
}
