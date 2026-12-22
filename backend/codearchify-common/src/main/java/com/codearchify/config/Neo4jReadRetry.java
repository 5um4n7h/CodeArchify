package com.codearchify.config;

import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.neo4j.driver.exceptions.ServiceUnavailableException;
import org.neo4j.driver.exceptions.SessionExpiredException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * Bounded retries for read-only Neo4j operations. Write operations must not use this helper.
 */
@Component
public class Neo4jReadRetry {
    private final Retry retry;

    public Neo4jReadRetry(
            @Value("${app.neo4j.read-retry.max-attempts:3}") int maxAttempts,
            @Value("${app.neo4j.read-retry.wait-duration:200ms}") Duration waitDuration
    ) {
        RetryConfig config = RetryConfig.custom()
                .maxAttempts(Math.max(1, maxAttempts))
                .waitDuration(waitDuration.isNegative() ? Duration.ZERO : waitDuration)
                .retryOnException(Neo4jReadRetry::isConnectivityFailure)
                .build();
        this.retry = Retry.of("neo4j-read", config);
    }

    public <T> T execute(Supplier<T> readOperation) {
        return Retry.decorateSupplier(retry, readOperation).get();
    }

    private static boolean isConnectivityFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ServiceUnavailableException
                    || cause instanceof SessionExpiredException) {
                return true;
            }
        }
        return false;
    }
}
