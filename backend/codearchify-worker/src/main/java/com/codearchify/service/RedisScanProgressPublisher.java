package com.codearchify.service;

import com.codearchify.config.RedisConstants;
import com.codearchify.config.ScanProperties;
import com.codearchify.dto.ScanProgressEvent;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Publishes scan progress events to Redis Pub/Sub for SSE fan-out across API instances
 * and caches the latest event with a TTL for late-joining/refreshed clients.
 */
@Component
@Primary
public class RedisScanProgressPublisher implements ScanProgressPublisher {
    private static final Logger log = LoggerFactory.getLogger(RedisScanProgressPublisher.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final ScanProperties scanProperties;

    public RedisScanProgressPublisher(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            ScanProperties scanProperties
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.scanProperties = scanProperties;
    }

    @Override
    public void sendProgress(ScanProgressEvent event) {
        try {
            String json = objectMapper.writeValueAsString(event);
            String stateKey = RedisConstants.SCAN_PROGRESS_KEY_PREFIX + event.scanId();
            redisTemplate.opsForValue().set(
                    stateKey,
                    json,
                    Duration.ofMillis(scanProperties.getProgressRetentionMs())
            );
            redisTemplate.convertAndSend(RedisConstants.SCAN_PROGRESS_CHANNEL, json);
        } catch (Exception e) {
            log.warn("Failed to publish scan progress for {}: {}", event.scanId(), e.getMessage());
        }
    }
}
