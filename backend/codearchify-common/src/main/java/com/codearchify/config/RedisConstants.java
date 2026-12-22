package com.codearchify.config;

public final class RedisConstants {
    public static final String SCAN_JOBS_STREAM = "scan-jobs";
    public static final String SCAN_WORKERS_GROUP = "codearchify-workers";
    public static final String SCAN_PROGRESS_CHANNEL = "scan-progress";
    public static final String SCAN_PROGRESS_KEY_PREFIX = "scan:progress:";
    public static final String RATE_LIMIT_KEY_PREFIX = "rl:";

    private RedisConstants() {
    }
}
