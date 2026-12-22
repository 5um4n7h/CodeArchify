package com.codearchify.service;

import com.codearchify.dto.ScanJobMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.stereotype.Component;

/**
 * Temporary Phase 1 publisher used until Redis Streams is wired in Phase 2.
 */
@Component
@ConditionalOnMissingBean(ScanJobPublisher.class)
public class LoggingScanJobPublisher implements ScanJobPublisher {
    private static final Logger log = LoggerFactory.getLogger(LoggingScanJobPublisher.class);

    @Override
    public void publish(ScanJobMessage message) {
        log.info("Queued scan job (placeholder publisher): scanId={}, projectId={}, zipPath={}",
                message.scanId(), message.projectId(), message.zipPath());
    }
}
