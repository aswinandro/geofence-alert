package com.geofencealert.security;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.geofencealert.config.properties.SecurityProperties;
import com.geofencealert.domain.Role;

/**
 * The seeded users, read once at start-up from the mounted users file.
 * Plain-text passwords are hashed with BCrypt immediately and never kept or logged.
 * Every instance reads the same file, so no user table is needed.
 * Start-up fails if the file is missing or invalid: an instance nobody can sign in to is not ready.
 */
@Component
public class UserStore {

    private static final Logger log = LoggerFactory.getLogger(UserStore.class);

    public record Account(String username, Role role, String passwordHash) {
    }

    record UserEntry(String username, String role, String password) {
    }

    private final Map<String, Account> accounts;

    public UserStore(SecurityProperties properties, ObjectMapper objectMapper, PasswordEncoder passwordEncoder) {
        String location = properties.usersFile();
        if (location == null || location.isBlank()) {
            throw new IllegalStateException("No users file configured: set USERS_FILE to the mounted users file");
        }
        List<UserEntry> entries = read(location, objectMapper);
        Map<String, Account> loaded = new HashMap<>();
        for (UserEntry entry : entries) {
            if (entry.username() == null || entry.username().isBlank()
                    || entry.password() == null || entry.password().isEmpty() || entry.role() == null) {
                throw new IllegalStateException("Users file has an entry without username, password or role");
            }
            Role role;
            try {
                role = Role.valueOf(entry.role());
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("Users file has an unknown role for user " + entry.username());
            }
            if (loaded.put(entry.username(), new Account(entry.username(), role,
                    passwordEncoder.encode(entry.password()))) != null) {
                throw new IllegalStateException("Users file lists user " + entry.username() + " twice");
            }
        }
        this.accounts = Map.copyOf(loaded);
        log.info("Loaded {} users", accounts.size());
    }

    public Optional<Account> find(String username) {
        return Optional.ofNullable(accounts.get(username));
    }

    private static List<UserEntry> read(String location, ObjectMapper objectMapper) {
        try (InputStream in = open(location)) {
            return objectMapper.readValue(in, new TypeReference<List<UserEntry>>() { });
        } catch (IOException e) {
            // The message names the file, never its content.
            throw new IllegalStateException("Cannot read users file " + location, e);
        }
    }

    private static InputStream open(String location) throws IOException {
        if (location.startsWith("classpath:")) {
            return new DefaultResourceLoader().getResource(location).getInputStream();
        }
        return Files.newInputStream(Path.of(location));
    }
}
