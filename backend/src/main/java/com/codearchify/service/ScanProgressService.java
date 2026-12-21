package com.codearchify.service;

import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Manages Server-Sent Events (SSE) subscriptions for real-time scan progress.
 */
@Service
public class ScanProgressService {
    private static final long EMITTER_TIMEOUT_MS = 5 * 60 * 1000L;

    private final Map<String, CopyOnWriteArrayList<SseEmitter>> emitters =
            new ConcurrentHashMap<>();
    private final Map<String, ScanProgressEvent> latestEvents =
            new ConcurrentHashMap<>();

    public SseEmitter subscribe(String scanId) {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        emitters.computeIfAbsent(scanId, ignored -> new CopyOnWriteArrayList<>())
                .add(emitter);

        Runnable cleanup = () -> removeEmitter(scanId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ignored -> cleanup.run());

        ScanProgressEvent latest = latestEvents.get(scanId);
        if (latest != null) {
            try {
                emitter.send(SseEmitter.event().name("progress").data(latest));
                if (isTerminal(latest.status())) {
                    emitter.complete();
                }
            } catch (IOException e) {
                cleanup.run();
            }
        }

        return emitter;
    }

    public void sendProgress(ScanProgressEvent event) {
        latestEvents.put(event.scanId(), event);
        CopyOnWriteArrayList<SseEmitter> scanEmitters = emitters.get(event.scanId());
        if (scanEmitters == null) {
            return;
        }

        for (SseEmitter emitter : scanEmitters) {
            try {
                emitter.send(SseEmitter.event().name("progress").data(event));
                if (isTerminal(event.status())) {
                    emitter.complete();
                }
            } catch (IOException e) {
                removeEmitter(event.scanId(), emitter);
            }
        }

        if (isTerminal(event.status())) {
            emitters.remove(event.scanId());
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

    public record ScanProgressEvent(
            String scanId,
            String status,
            int parsedFiles,
            int totalFiles,
            int percentage,
            String errorMessage
    ) {
    }
}
