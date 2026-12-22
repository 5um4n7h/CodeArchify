package com.codearchify.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Per-IP fixed-window / token-bucket rate limiter for /api/** endpoints.
 * Bounds memory with an LRU map capped at MAX_BUCKETS entries.
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {
    private static final int MAX_BUCKETS = 10_000;

    private static final Pattern SCAN_UPLOAD_PATH =
            Pattern.compile("^/api/projects/[^/]+/scans$");

    private final boolean enabled;
    private final long windowMillis;
    private final int windowMinutes;
    private final int projectCreateLimit;
    private final int scanUploadLimit;
    private final int authLimit;
    private final int generalApiLimit;

    public RateLimitFilter(
            @Value("${app.rate-limit.enabled:true}") boolean enabled,
            @Value("${app.rate-limit.window-minutes:10}") int windowMinutes,
            @Value("${app.rate-limit.project-create-limit:5}") int projectCreateLimit,
            @Value("${app.rate-limit.scan-upload-limit:5}") int scanUploadLimit,
            @Value("${app.rate-limit.auth-limit:10}") int authLimit,
            @Value("${app.rate-limit.general-api-limit:100}") int generalApiLimit
    ) {
        this.enabled = enabled;
        this.windowMinutes = Math.max(1, windowMinutes);
        this.windowMillis = Duration.ofMinutes(this.windowMinutes).toMillis();
        this.projectCreateLimit = Math.max(1, projectCreateLimit);
        this.scanUploadLimit = Math.max(1, scanUploadLimit);
        this.authLimit = Math.max(1, authLimit);
        this.generalApiLimit = Math.max(1, generalApiLimit);
    }

    private final Map<String, TokenBucket> buckets = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, TokenBucket> eldest) {
                    return size() > MAX_BUCKETS;
                }
            }
    );

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!enabled) {
            return true;
        }
        String path = request.getRequestURI();
        return path == null || !path.startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String clientIp = resolveClientIp(request);
        BucketRule rule = resolveRule(request.getMethod(), request.getRequestURI());
        String key = rule.name() + ":" + clientIp;

        TokenBucket bucket = buckets.computeIfAbsent(
                key, ignored -> new TokenBucket(rule.limit(), windowMillis)
        );

        long retryAfterSeconds = bucket.tryConsume();
        if (retryAfterSeconds > 0) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            String detail = "Rate limit exceeded (" + rule.limit()
                    + " requests per " + windowMinutes + " minutes). Please try again later.";
            response.getWriter().write(
                    "{\"type\":\"about:blank\",\"title\":\"Too Many Requests\",\"status\":429,\"detail\":\""
                            + detail + "\",\"retryAfterSeconds\":" + retryAfterSeconds + "}"
            );
            return;
        }

        filterChain.doFilter(request, response);
    }

    private BucketRule resolveRule(String method, String path) {
        if ("POST".equalsIgnoreCase(method) && "/api/auth/signup-login".equals(path)) {
            return new BucketRule("AUTH", authLimit);
        }
        if ("POST".equalsIgnoreCase(method)) {
            if ("/api/projects".equals(path)) {
                return new BucketRule("PROJECT_CREATE", projectCreateLimit);
            }
            if (SCAN_UPLOAD_PATH.matcher(path).matches()) {
                return new BucketRule("SCAN_UPLOAD", scanUploadLimit);
            }
        }
        return new BucketRule("GENERAL_API", generalApiLimit);
    }

    private String resolveClientIp(HttpServletRequest request) {
        // Avoid trusting spoofable forwarding headers; configure trusted proxy handling upstream.
        return request.getRemoteAddr();
    }

    private record BucketRule(String name, int limit) {
    }

    private static final class TokenBucket {
        private final int capacity;
        private final long windowMillis;
        private double tokens;
        private long lastRefillMillis;

        private TokenBucket(int capacity, long windowMillis) {
            this.capacity = capacity;
            this.windowMillis = windowMillis;
            this.tokens = capacity;
            this.lastRefillMillis = System.currentTimeMillis();
        }

        private synchronized long tryConsume() {
            long now = System.currentTimeMillis();
            long elapsed = now - lastRefillMillis;
            if (elapsed > 0) {
                double refill = ((double) elapsed / windowMillis) * capacity;
                tokens = Math.min(capacity, tokens + refill);
                lastRefillMillis = now;
            }

            if (tokens >= 1.0) {
                tokens -= 1.0;
                return 0L;
            }

            double missing = 1.0 - tokens;
            long waitMillis = (long) Math.ceil((missing / capacity) * windowMillis);
            return Math.max(1L, (waitMillis + 999) / 1000);
        }
    }
}
