package com.codearchify.service;

import com.codearchify.config.RedisConstants;
import com.codearchify.dto.ScanJobMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Publishes scan jobs to Redis Streams for consumption by codearchify-worker.
 */
@Component
@Primary
public class RedisStreamScanJobPublisher implements ScanJobPublisher {
    private static final Logger log = LoggerFactory.getLogger(RedisStreamScanJobPublisher.class);

    private final StringRedisTemplate redisTemplate;

    public RedisStreamScanJobPublisher(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void publish(ScanJobMessage message) {
        Map<String, String> payload = Map.of(
                "projectId", message.projectId(),
                "scanId", message.scanId(),
                "zipPath", message.zipPath()
        );
        var recordId = redisTemplate.opsForStream()
                .add(StreamRecords.string(payload).withStreamKey(RedisConstants.SCAN_JOBS_STREAM));
        log.info("Enqueued scan job to Redis Stream {}: scanId={}, recordId={}",
                RedisConstants.SCAN_JOBS_STREAM, message.scanId(), recordId);
    }
}
