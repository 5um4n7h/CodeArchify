package com.codearchify.service;

import com.codearchify.dto.ScanProgressEvent;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * Subscribes to Redis Pub/Sub scan progress events and forwards them to local SSE emitters.
 */
@Component
public class RedisScanProgressSubscriber implements MessageListener {
    private static final Logger log = LoggerFactory.getLogger(RedisScanProgressSubscriber.class);

    private final ScanProgressService progressService;
    private final ObjectMapper objectMapper;

    public RedisScanProgressSubscriber(ScanProgressService progressService, ObjectMapper objectMapper) {
        this.progressService = progressService;
        this.objectMapper = objectMapper;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            String json = new String(message.getBody(), StandardCharsets.UTF_8);
            ScanProgressEvent event = objectMapper.readValue(json, ScanProgressEvent.class);
            progressService.sendProgress(event);
        } catch (Exception e) {
            log.warn("Failed to process scan progress message from Redis: {}", e.getMessage());
        }
    }
}
