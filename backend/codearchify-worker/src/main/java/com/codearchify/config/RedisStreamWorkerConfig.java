package com.codearchify.config;

import com.codearchify.service.ScanJobConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.stream.StreamMessageListenerContainer;
import org.springframework.data.redis.stream.Subscription;

import java.time.Duration;
import java.util.UUID;

@Configuration
public class RedisStreamWorkerConfig {
    private static final Logger log = LoggerFactory.getLogger(RedisStreamWorkerConfig.class);

    @Bean(initMethod = "start", destroyMethod = "stop")
    public StreamMessageListenerContainer<String, MapRecord<String, String, String>> scanJobListenerContainer(
            RedisConnectionFactory connectionFactory,
            StringRedisTemplate redisTemplate,
            ScanJobConsumer consumer
    ) {
        ensureConsumerGroupExists(redisTemplate);

        var options = StreamMessageListenerContainer.StreamMessageListenerContainerOptions.builder()
                .pollTimeout(Duration.ofSeconds(1))
                .build();

        StreamMessageListenerContainer<String, MapRecord<String, String, String>> container =
                StreamMessageListenerContainer.create(connectionFactory, options);

        String consumerName = "worker-" + UUID.randomUUID().toString().substring(0, 8);
        Subscription subscription = container.receive(
                Consumer.from(RedisConstants.SCAN_WORKERS_GROUP, consumerName),
                StreamOffset.create(RedisConstants.SCAN_JOBS_STREAM, ReadOffset.lastConsumed()),
                consumer
        );
        log.info("Configured scan job subscription: stream={}, group={}, consumer={}",
                RedisConstants.SCAN_JOBS_STREAM, RedisConstants.SCAN_WORKERS_GROUP,
                consumerName);
        log.info("Registered Redis Stream consumer {} on stream={} group={}",
                consumerName, RedisConstants.SCAN_JOBS_STREAM, RedisConstants.SCAN_WORKERS_GROUP);
        return container;
    }

    private void ensureConsumerGroupExists(StringRedisTemplate redisTemplate) {
        try {
            redisTemplate.opsForStream().createGroup(
                    RedisConstants.SCAN_JOBS_STREAM,
                    ReadOffset.from("0-0"),
                    RedisConstants.SCAN_WORKERS_GROUP
            );
        } catch (Exception e) {
            String message = e.getMessage() == null ? "" : e.getMessage();
            if (message.contains("BUSYGROUP")) {
                log.info("Redis scan consumer group already exists: stream={}, group={}",
                        RedisConstants.SCAN_JOBS_STREAM, RedisConstants.SCAN_WORKERS_GROUP);
            } else {
                log.error("Could not initialize Redis scan consumer group: stream={}, group={}; scan jobs may not be consumed",
                        RedisConstants.SCAN_JOBS_STREAM, RedisConstants.SCAN_WORKERS_GROUP, e);
            }
        }
    }
}
