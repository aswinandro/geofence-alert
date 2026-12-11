package com.geofencealert.auth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import com.geofencealert.common.error.ErrorCode;
import com.geofencealert.common.error.ProblemResponseWriter;
import com.nimbusds.jose.jwk.source.ImmutableSecret;

/**
 * Stateless bearer-token security. Both instances load the same HMAC key from a mounted secret,
 * so a token issued by one instance is accepted by the other. Role checks are per endpoint;
 * the owner checks of the alert commands live in the alert service.
 */
@Configuration
@EnableConfigurationProperties(SecurityProperties.class)
public class SecurityConfig {

    /** HS256 needs a key of at least 256 bits. */
    private static final int MIN_KEY_BYTES = 32;

    @Bean
    SecurityFilterChain api(HttpSecurity http, JwtAuthenticationConverter jwtAuthenticationConverter,
            ProblemResponseWriter problems) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)          // bearer tokens only, no cookies
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login").permitAll()
                        .requestMatchers("/error").permitAll()
                        // Actuator is served on the separate management port, which the load
                        // balancer does not expose; it is reachable only inside the environment.
                        .requestMatchers("/actuator/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/reports/batch").hasRole(Role.INGEST.name())
                        .requestMatchers(HttpMethod.GET, "/api/v1/stats").authenticated()
                        .requestMatchers("/api/v1/**").hasAnyRole(Role.OPERATOR.name(), Role.SUPERVISOR.name())
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter))
                        .authenticationEntryPoint((req, res, e) ->
                                problems.write(req, res, ErrorCode.UNAUTHENTICATED, "Missing or invalid bearer token"))
                        .accessDeniedHandler((req, res, e) ->
                                problems.write(req, res, ErrorCode.FORBIDDEN, "Your role may not call this endpoint")))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) ->
                                problems.write(req, res, ErrorCode.UNAUTHENTICATED, "Missing or invalid bearer token"))
                        .accessDeniedHandler((req, res, ex) ->
                                problems.write(req, res, ErrorCode.FORBIDDEN, "Your role may not call this endpoint")));
        return http.build();
    }

    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName(TokenService.ROLE_CLAIM);
        authorities.setAuthorityPrefix("ROLE_");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    @Bean
    SecretKey jwtSigningKey(SecurityProperties properties) throws IOException {
        byte[] key;
        if (properties.jwtSecretFile() != null && !properties.jwtSecretFile().isBlank()) {
            key = Files.readString(Path.of(properties.jwtSecretFile()), StandardCharsets.UTF_8).strip()
                    .getBytes(StandardCharsets.UTF_8);
        } else if (properties.jwtSecret() != null && !properties.jwtSecret().isBlank()) {
            key = properties.jwtSecret().getBytes(StandardCharsets.UTF_8);
        } else {
            throw new IllegalStateException("No token signing key: set JWT_SECRET_FILE to the mounted key file");
        }
        if (key.length < MIN_KEY_BYTES) {
            throw new IllegalStateException("Token signing key must be at least " + MIN_KEY_BYTES + " bytes");
        }
        return new SecretKeySpec(key, "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtSigningKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtSigningKey));
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtSigningKey, SecurityProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtSigningKey).macAlgorithm(MacAlgorithm.HS256).build();
        // Checks signature, expiry (with a small clock-skew allowance) and our issuer.
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(properties.issuer()));
        return decoder;
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
