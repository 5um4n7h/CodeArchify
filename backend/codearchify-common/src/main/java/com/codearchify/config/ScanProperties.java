package com.codearchify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.scan")
public class ScanProperties {
    private int maxEntries = 5_000;
    private long maxTotalBytes = 50L * 1024 * 1024;
    private long maxEntryBytes = 5L * 1024 * 1024;
    private int maxParseThreads = 5;
    private int maxSourceRoots = 20;
    private long emitterTimeoutMs = 5L * 60 * 1000;
    private long progressRetentionMs = 10L * 60 * 1000;
    private int maxLatestEvents = 1_000;

    public int getMaxEntries() {
        return maxEntries;
    }

    public void setMaxEntries(int maxEntries) {
        this.maxEntries = Math.max(1, maxEntries);
    }

    public long getMaxTotalBytes() {
        return maxTotalBytes;
    }

    public void setMaxTotalBytes(long maxTotalBytes) {
        this.maxTotalBytes = Math.max(1024L, maxTotalBytes);
    }

    public long getMaxEntryBytes() {
        return maxEntryBytes;
    }

    public void setMaxEntryBytes(long maxEntryBytes) {
        this.maxEntryBytes = Math.max(1024L, maxEntryBytes);
    }

    public int getMaxParseThreads() {
        return maxParseThreads;
    }

    public void setMaxParseThreads(int maxParseThreads) {
        this.maxParseThreads = Math.max(1, maxParseThreads);
    }

    public int getMaxSourceRoots() {
        return maxSourceRoots;
    }

    public void setMaxSourceRoots(int maxSourceRoots) {
        this.maxSourceRoots = Math.max(1, maxSourceRoots);
    }

    public long getEmitterTimeoutMs() {
        return emitterTimeoutMs;
    }

    public void setEmitterTimeoutMs(long emitterTimeoutMs) {
        this.emitterTimeoutMs = Math.max(1_000L, emitterTimeoutMs);
    }

    public long getProgressRetentionMs() {
        return progressRetentionMs;
    }

    public void setProgressRetentionMs(long progressRetentionMs) {
        this.progressRetentionMs = Math.max(10_000L, progressRetentionMs);
    }

    public int getMaxLatestEvents() {
        return maxLatestEvents;
    }

    public void setMaxLatestEvents(int maxLatestEvents) {
        this.maxLatestEvents = Math.max(10, maxLatestEvents);
    }
}
