package com.codearchify.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Distributed per-IP rate limiter for /api/** endpoints backed by Redis (atomic Lua script),
 * with fail-open fallback to a bounded local LRU token bucket if Redis is unreachable.
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);
    private static final int MAX_BUCKETS = 10_000;

    private static final DefaultRedisScript<Long> RATE_LIMIT_SCRIPT = new DefaultRedisScript<>("""
            local current = redis.call('INCR', KEYS[1])
            if current == 1 then
                redis.call('PEXPIRE', KEYS[1], ARGV[2])
            end
            if current > tonumber(ARGV[1]) then
                local ttl = redis.call('PTTL', KEYS[1])
                if ttl < 0 then
                    return 1000
                end
                return ttl
            end
            return 0
            """, Long.class);

    private static final Pattern SCAN_UPLOAD_PATH =
            Pattern.compile("^/api/projects/[^/]+/scans$");

    private final StringRedisTemplate redisTemplate;
    private final boolean enabled;
    private final long windowMillis;
    private final int windowMinutes;
    private final int projectCreateLimit;
    private final int scanUploadLimit;
    private final int authLimit;
    private final int generalApiLimit;

    public RateLimitFilter(
            StringRedisTemplate redisTemplate,
            @Value("${app.rate-limit.enabled:true}") boolean enabled,
            @Value("${app.rate-limit.window-minutes:10}") int windowMinutes,
            @Value("${app.rate-limit.project-create-limit:5}") int projectCreateLimit,
            @Value("${app.rate-limit.scan-upload-limit:5}") int scanUploadLimit,
            @Value("${app.rate-limit.auth-limit:10}") int authLimit,
            @Value("${app.rate-limit.general-api-limit:100}") int generalApiLimit
    ) {
        this.redisTemplate = redisTemplate;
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

        long retryAfterSeconds = tryConsumeRedis(key, rule.limit());
        if (retryAfterSeconds < 0) {
            TokenBucket bucket = buckets.computeIfAbsent(
                    key, ignored -> new TokenBucket(rule.limit(), windowMillis)
            );
            retryAfterSeconds = bucket.tryConsume();
        }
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

    private long tryConsumeRedis(String key, int limit) {
        try {
            String redisKey = RedisConstants.RATE_LIMIT_KEY_PREFIX + key;
            Long remainingTtlMs = redisTemplate.execute(
                    RATE_LIMIT_SCRIPT,
                    List.of(redisKey),
                    String.valueOf(limit),
                    String.valueOf(windowMillis)
            );
            if (remainingTtlMs == null || remainingTtlMs <= 0L) {
                return 0L;
            }
            return Math.max(1L, (remainingTtlMs + 999L) / 1000L);
        } catch (Exception e) {
            log.warn("Redis rate limiter unavailable, falling back to local bucket: {}", e.getMessage());
            return -1L;
        }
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
