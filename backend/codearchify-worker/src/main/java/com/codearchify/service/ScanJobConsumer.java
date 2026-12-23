package com.codearchify.service;

import com.codearchify.config.RedisConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.stream.StreamListener;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.Map;

/**
 * Consumes scan jobs from Redis Streams and dispatches them to ScanAsyncWorker.
 */
@Component
public class ScanJobConsumer implements StreamListener<String, MapRecord<String, String, String>> {
    private static final Logger log = LoggerFactory.getLogger(ScanJobConsumer.class);

    private final ScanAsyncWorker scanAsyncWorker;
    private final StringRedisTemplate redisTemplate;

    public ScanJobConsumer(ScanAsyncWorker scanAsyncWorker, StringRedisTemplate redisTemplate) {
        this.scanAsyncWorker = scanAsyncWorker;
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void onMessage(MapRecord<String, String, String> message) {
        Map<String, String> data = message.getValue();
        String projectId = data.get("projectId");
        String scanId = data.get("scanId");
        String zipPath = data.get("zipPath");

        if (projectId == null || scanId == null || zipPath == null) {
            log.error("Discarding malformed scan job record: recordId={}, hasProjectId={}, hasScanId={}, hasArchivePath={}",
                    message.getId(), projectId != null, scanId != null, zipPath != null);
            ack(message);
            return;
        }

        try {
            log.info("Received scan job: scanId={}, projectId={}, recordId={}",
                    scanId, projectId, message.getId());
            scanAsyncWorker.processScan(projectId, scanId, Path.of(zipPath));
            log.info("Dispatched scan to async worker: scanId={}, recordId={}", scanId, message.getId());
            ack(message);
        } catch (Exception e) {
            log.error("Failed to dispatch or acknowledge scan job: scanId={}, recordId={}",
                    scanId, message.getId(), e);
        }
    }

    private void ack(MapRecord<String, String, String> message) {
        redisTemplate.opsForStream().acknowledge(
                RedisConstants.SCAN_JOBS_STREAM,
                RedisConstants.SCAN_WORKERS_GROUP,
                message.getId()
        );
        log.debug("Acknowledged scan job: recordId={}", message.getId());
    }
}
