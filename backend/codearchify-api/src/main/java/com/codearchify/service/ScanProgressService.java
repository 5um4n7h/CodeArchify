package com.codearchify.service;

import com.codearchify.config.ScanProperties;
import com.codearchify.dto.ScanProgressEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages Server-Sent Events (SSE) subscriptions for real-time scan progress.
 * Bounds memory by evicting expired terminal scan events and capping stored entries.
 */
@Service
public class ScanProgressService {
    private static final Logger log = LoggerFactory.getLogger(ScanProgressService.class);

    private final ScanProperties scanProperties;

    private final Map<String, CopyOnWriteArrayList<SseEmitter>> emitters =
            new ConcurrentHashMap<>();
    private final Map<String, CachedProgressEvent> latestEvents =
            new ConcurrentHashMap<>();

    public ScanProgressService(ScanProperties scanProperties) {
        this.scanProperties = scanProperties;
    }

    public SseEmitter subscribe(String scanId) {
        evictExpiredEvents();
        SseEmitter emitter = new SseEmitter(scanProperties.getEmitterTimeoutMs());
        CopyOnWriteArrayList<SseEmitter> scanEmitters = emitters.computeIfAbsent(
                scanId, ignored -> new CopyOnWriteArrayList<>());
        scanEmitters.add(emitter);
        log.info("Registered scan progress subscriber: scanId={}, subscribers={}, timeoutMs={}",
                scanId, scanEmitters.size(), scanProperties.getEmitterTimeoutMs());

        Runnable cleanup = () -> {
            removeEmitter(scanId, emitter);
            log.debug("Removed scan progress subscriber: scanId={}", scanId);
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ignored -> cleanup.run());

        CachedProgressEvent cached = latestEvents.get(scanId);
        if (cached != null) {
            ScanProgressEvent latest = cached.event();
            log.info("Replaying latest scan progress to subscriber: scanId={}, status={}, parsedFiles={}, totalFiles={}",
                    scanId, latest.status(), latest.parsedFiles(), latest.totalFiles());
            try {
                emitter.send(SseEmitter.event().name("progress").data(latest));
                if (isTerminal(latest.status())) {
                    emitter.complete();
                }
            } catch (IOException e) {
                log.warn("Could not replay scan progress to subscriber: scanId={}", scanId, e);
                cleanup.run();
            }
        } else {
            log.warn("No cached scan progress available when subscriber connected: scanId={}", scanId);
        }

        return emitter;
    }

    public void sendProgress(ScanProgressEvent event) {
        evictExpiredEvents();
        latestEvents.put(event.scanId(), new CachedProgressEvent(event, System.currentTimeMillis()));
        CopyOnWriteArrayList<SseEmitter> scanEmitters = emitters.get(event.scanId());
        if (scanEmitters == null) {
            log.info("Cached scan progress with no connected subscribers: scanId={}, status={}, parsedFiles={}, totalFiles={}",
                    event.scanId(), event.status(), event.parsedFiles(), event.totalFiles());
            return;
        }
        log.info("Broadcasting scan progress: scanId={}, status={}, parsedFiles={}, totalFiles={}, percentage={}, subscribers={}",
                event.scanId(), event.status(), event.parsedFiles(), event.totalFiles(),
                event.percentage(), scanEmitters.size());

        for (SseEmitter emitter : scanEmitters) {
            try {
                emitter.send(SseEmitter.event().name("progress").data(event));
                if (isTerminal(event.status())) {
                    emitter.complete();
                }
            } catch (IOException e) {
                log.warn("Could not deliver scan progress to subscriber: scanId={}, status={}",
                        event.scanId(), event.status(), e);
                removeEmitter(event.scanId(), emitter);
            }
        }

        if (isTerminal(event.status())) {
            emitters.remove(event.scanId());
        }
    }

    private void evictExpiredEvents() {
        long now = System.currentTimeMillis();
        long retentionMs = scanProperties.getProgressRetentionMs();
        int maxEntries = scanProperties.getMaxLatestEvents();

        Iterator<Map.Entry<String, CachedProgressEvent>> iterator = latestEvents.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, CachedProgressEvent> entry = iterator.next();
            CachedProgressEvent cached = entry.getValue();
            if (isTerminal(cached.event().status()) && (now - cached.updatedAtMillis()) > retentionMs) {
                iterator.remove();
            }
        }

        if (latestEvents.size() > maxEntries) {
            int toRemove = latestEvents.size() - maxEntries;
            Iterator<Map.Entry<String, CachedProgressEvent>> overflow = latestEvents.entrySet().iterator();
            while (overflow.hasNext() && toRemove > 0) {
                Map.Entry<String, CachedProgressEvent> entry = overflow.next();
                if (isTerminal(entry.getValue().event().status())) {
                    overflow.remove();
                    toRemove--;
                }
            }
        }
    }

    private void removeEmitter(String scanId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> scanEmitters = emitters.get(scanId);
        if (scanEmitters != null) {
            scanEmitters.remove(emitter);
            if (scanEmitters.isEmpty()) {
                emitters.remove(scanId);
            }
        }
    }

    private boolean isTerminal(String status) {
        return "COMPLETED".equals(status) || "FAILED".equals(status);
    }

    private record CachedProgressEvent(ScanProgressEvent event, long updatedAtMillis) {
    }
}
