package com.solesonic.service.woodpecker;

import org.redisson.api.RMap;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.UUID;

/** The deploy sequences, in Redis so that they outlive a deploy of this server: {@code mcp:woodpecker:sequences}, JSON by id. */
@Component
public class DeploySequenceStore {
    private final RedissonClient redissonClient;
    private final JsonMapper jsonMapper;

    public DeploySequenceStore(@Lazy RedissonClient redissonClient, JsonMapper jsonMapper) {
        this.redissonClient = redissonClient;
        this.jsonMapper = jsonMapper;
    }

    private RMap<String, String> sequences() {
        return redissonClient.getMap("mcp:woodpecker:sequences", StringCodec.INSTANCE);
    }

    public void save(DeploySequence sequence) {
        sequences().fastPut(sequence.id().toString(), jsonMapper.writeValueAsString(sequence));
    }

    public List<DeploySequence> all() {
        return sequences().readAllValues().stream()
                .map(stored -> jsonMapper.readValue(stored, DeploySequence.class))
                .toList();
    }

    public void remove(UUID id) {
        sequences().fastRemove(id.toString());
    }
}
