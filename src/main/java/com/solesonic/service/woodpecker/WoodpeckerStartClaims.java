package com.solesonic.service.woodpecker;

import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Lets one start at a time through for each pipeline: {@code mcp:woodpecker:start:<repository ID>} in Redis, for at most
 * 60 seconds.
 */
@Component
public class WoodpeckerStartClaims {
    private static final Logger log = LoggerFactory.getLogger(WoodpeckerStartClaims.class);

    static final Duration HELD = Duration.ofSeconds(60);

    private final RedissonClient redissonClient;

    public WoodpeckerStartClaims(@Lazy RedissonClient redissonClient) {
        this.redissonClient = redissonClient;
    }

    private RBucket<String> bucket(long repositoryId) {
        return redissonClient.getBucket("mcp:woodpecker:start:" + repositoryId, StringCodec.INSTANCE);
    }

    /** False when another start holds it. */
    public boolean claim(long repositoryId) {
        return bucket(repositoryId).setIfAbsent("STARTING", HELD);
    }

    /** Never fails: the start's own outcome is what the user has to hear, and the claim runs out by itself. */
    public void release(long repositoryId) {
        try {
            bucket(repositoryId).delete();
        } catch (RuntimeException notReleased) {
            log.warn("Could not release the start claim of repository {}", repositoryId, notReleased);
        }
    }
}
