package com.codearchify.service;

import com.codearchify.config.Neo4jReadRetry;
import com.codearchify.entity.User;
import com.codearchify.repository.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class AuthService {
    private static final Pattern USERNAME_PATTERN = Pattern.compile("[a-z0-9]{3,12}");

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtEncoder jwtEncoder;
    private final Neo4jReadRetry neo4jReadRetry;

    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtEncoder jwtEncoder,
            Neo4jReadRetry neo4jReadRetry
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtEncoder = jwtEncoder;
        this.neo4jReadRetry = neo4jReadRetry;
    }

    public AuthResponse signupOrLogin(String suppliedUsername, String password) {
        if (suppliedUsername == null || password == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Username and password are required");
        }

        String username = suppliedUsername.toLowerCase(Locale.ROOT);
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Username must be 3-12 letters or numbers"
            );
        }
        int passwordCharacters = password.codePointCount(0, password.length());
        if (passwordCharacters < 6 || passwordCharacters > 12) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Password must be 6-12 characters"
            );
        }

        User user = neo4jReadRetry.execute(() -> userRepository.findByUsername(username)).orElse(null);
        if (user == null) {
            user = createUser(username, password);
        } else if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid password. If this is a new account, choose a different username."
            );
        }

        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("codearchify")
                .issuedAt(now)
                .expiresAt(now.plus(30, ChronoUnit.MINUTES))
                .subject(user.getUserId())
                .claim("username", user.getUsername())
                .build();

        String token = jwtEncoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(MacAlgorithm.HS256).build(),
                claims
        )).getTokenValue();

        return new AuthResponse(user.getUserId(), user.getUsername(), token);
    }

    private User createUser(String username, String password) {
        User newUser = new User(
                UUID.randomUUID().toString(),
                username,
                passwordEncoder.encode(password)
        );
        try {
            return userRepository.save(newUser);
        } catch (DataIntegrityViolationException e) {
            // A concurrent signup may have claimed this unique username.
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Username already exists. Choose another username or log in with its password."
            );
        }
    }

    public record AuthResponse(String userId, String username, String token) {
    }
}
