package com.codearchify.controller;

import com.codearchify.service.AuthService;
import com.codearchify.service.AuthService.AuthResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/signup-login")
    public ResponseEntity<AuthResponse> signupOrLogin(@RequestBody AuthRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(authService.signupOrLogin(request.username(), request.password()));
    }

    public record AuthRequest(String username, String password) {
    }
}
