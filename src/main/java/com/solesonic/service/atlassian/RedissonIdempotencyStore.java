package com.solesonic.service.atlassian;

import com.solesonic.model.atlassian.jira.operation.JiraToolResults.WriteResult;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Optional;

/**
 * {@link JiraIdempotencyStore} in Redis: {@code mcp:jira:idem:<user>:<key>} holds {@code PENDING} while the write
 * runs (10 minutes at most, in case this server dies mid-write) and then the result as JSON for 7 days.
 */
@Service
public class RedissonIdempotencyStore extends JiraIdempotencyStore {
    private static final Logger log = LoggerFactory.getLogger(RedissonIdempotencyStore.class);

    static final String PENDING = "PENDING";
    static final Duration PENDING_TTL = Duration.ofMinutes(10);
    static final Duration RESULT_TTL = Duration.ofDays(7);

    private final RedissonClient redissonClient;
    private final JsonMapper jsonMapper;

    public RedissonIdempotencyStore(@Lazy RedissonClient redissonClient, JsonMapper jsonMapper) {
        this.redissonClient = redissonClient;
        this.jsonMapper = jsonMapper;
    }

    private RBucket<String> bucket(String storeKey) {
        return redissonClient.getBucket(storeKey, StringCodec.INSTANCE);
    }

    @Override
    protected boolean claim(String storeKey) {
        return bucket(storeKey).setIfAbsent(PENDING, PENDING_TTL);
    }

    @Override
    protected Optional<WriteResult> finished(String storeKey) {
        String stored = bucket(storeKey).get();

        if (stored == null || PENDING.equals(stored)) {
            return Optional.empty();
        }

        try {
            return Optional.ofNullable(jsonMapper.readValue(stored, WriteResult.class));
        } catch (JacksonException unreadable) {
            log.warn("Unreadable idempotent Jira result under {}; treating the key as still running", storeKey);
            return Optional.empty();
        }
    }

    @Override
    protected void finish(String storeKey, WriteResult result) {
        bucket(storeKey).set(jsonMapper.writeValueAsString(result), RESULT_TTL);
    }

    @Override
    protected void release(String storeKey) {
        bucket(storeKey).delete();
    }
}
