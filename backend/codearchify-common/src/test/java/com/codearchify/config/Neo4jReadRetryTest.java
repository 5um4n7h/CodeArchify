package com.codearchify.config;

import org.junit.jupiter.api.Test;
import org.neo4j.driver.exceptions.ServiceUnavailableException;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class Neo4jReadRetryTest {
    @Test
    void retriesWrappedNeo4jConnectivityFailure() {
        Neo4jReadRetry retry = new Neo4jReadRetry(3, Duration.ZERO);
        AtomicInteger attempts = new AtomicInteger();

        String result = retry.execute(() -> {
            if (attempts.incrementAndGet() == 1) {
                throw new RuntimeException("connection unavailable",
                        new ServiceUnavailableException("database unavailable"));
            }
            return "ok";
        });

        assertEquals("ok", result);
        assertEquals(2, attempts.get());
    }

    @Test
    void doesNotRetryNonConnectivityFailure() {
        Neo4jReadRetry retry = new Neo4jReadRetry(3, Duration.ZERO);
        AtomicInteger attempts = new AtomicInteger();

        assertThrows(IllegalStateException.class, () -> retry.execute(() -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("query failed");
        }));

        assertEquals(1, attempts.get());
    }
}

