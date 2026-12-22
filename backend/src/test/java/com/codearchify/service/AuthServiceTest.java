package com.codearchify.service;

import com.codearchify.config.Neo4jReadRetry;
import com.codearchify.entity.User;
import com.codearchify.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.Duration;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthServiceTest {
    private UserRepository userRepository;
    private BCryptPasswordEncoder passwordEncoder;
    private JwtEncoder jwtEncoder;
    private AuthService authService;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        passwordEncoder = new BCryptPasswordEncoder(4);
        jwtEncoder = mock(JwtEncoder.class);
        authService = new AuthService(
                userRepository,
                passwordEncoder,
                jwtEncoder,
                new Neo4jReadRetry(1, Duration.ZERO)
        );

        Instant now = Instant.now();
        when(jwtEncoder.encode(any(JwtEncoderParameters.class))).thenReturn(
                Jwt.withTokenValue("signed-token")
                        .header("alg", "HS256")
                        .subject("test-user-id")
                        .issuedAt(now)
                        .expiresAt(now.plusSeconds(1800))
                        .build()
        );
    }

    @Test
    void createsFirstUserWithLowercaseUsernameAndPasswordHash() {
        when(userRepository.findByUsername("user123")).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        AuthService.AuthResponse response = authService.signupOrLogin("USER123", "secret!");

        assertEquals("user123", response.username());
        assertTrue(passwordEncoder.matches("secret!", savedUser().getPasswordHash()));
        assertFalse(savedUser().getPasswordHash().equals("secret!"));
        assertEquals("signed-token", response.token());
        verify(userRepository).findByUsername("user123");
    }

    @Test
    void logsInExistingUserWhenPasswordMatches() {
        String hash = passwordEncoder.encode("secret!");
        User user = new User("existing-id", "user123", hash);
        when(userRepository.findByUsername("user123")).thenReturn(Optional.of(user));

        AuthService.AuthResponse response = authService.signupOrLogin("user123", "secret!");

        assertEquals("existing-id", response.userId());
        assertEquals("user123", response.username());
    }

    @Test
    void rejectsWrongPasswordForExistingUsername() {
        User user = new User("existing-id", "user123", passwordEncoder.encode("secret!"));
        when(userRepository.findByUsername("user123")).thenReturn(Optional.of(user));

        assertThrows(ResponseStatusException.class,
                () -> authService.signupOrLogin("user123", "wrong!!"));
    }

    @Test
    void validatesUsernameAndPasswordLengths() {
        assertThrows(ResponseStatusException.class,
                () -> authService.signupOrLogin("ab", "secret!"));
        assertThrows(ResponseStatusException.class,
                () -> authService.signupOrLogin("valid1", "short"));
        assertThrows(ResponseStatusException.class,
                () -> authService.signupOrLogin("valid1", "password-too-long"));
    }

    private User savedUser() {
        org.mockito.ArgumentCaptor<User> captor = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        return captor.getValue();
    }
}
