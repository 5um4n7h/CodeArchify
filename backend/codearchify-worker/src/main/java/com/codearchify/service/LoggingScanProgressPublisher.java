package com.codearchify.service;

import com.codearchify.dto.ScanProgressEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.stereotype.Component;

/**
 * Temporary Phase 1 progress publisher used until Redis Pub/Sub is wired in Phase 2.
 */
@Component
@ConditionalOnMissingBean(ScanProgressPublisher.class)
public class LoggingScanProgressPublisher implements ScanProgressPublisher {
    private static final Logger log = LoggerFactory.getLogger(LoggingScanProgressPublisher.class);

    @Override
    public void sendProgress(ScanProgressEvent event) {
        log.info("Scan progress: scanId={}, status={}, {}/{} ({}%)",
                event.scanId(), event.status(), event.parsedFiles(), event.totalFiles(), event.percentage());
    }
}
