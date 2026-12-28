package com.solesonic.mcp.config;

import org.apache.commons.lang3.StringUtils;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/**
 * A Redisson client on the {@code spring.data.redis.*} server, for the Jira write idempotency keys. Created lazily,
 * so nothing connects to Redis until the first write.
 */
@Configuration
public class RedisConfig {

    @Bean(destroyMethod = "shutdown")
    @Lazy
    public RedissonClient redissonClient(@Value("${spring.data.redis.host:localhost}") String host,
                                         @Value("${spring.data.redis.port:6379}") int port,
                                         @Value("${spring.data.redis.username:}") String username,
                                         @Value("${spring.data.redis.password:}") String password,
                                         @Value("${spring.data.redis.ssl.enabled:false}") boolean sslEnabled) {
        String scheme = sslEnabled ? "rediss://" : "redis://";

        Config config = new Config();
        config.useSingleServer().setAddress(scheme + host + ":" + port);

        if (StringUtils.isNotBlank(username)) {
            config.setUsername(username);
        }

        if (StringUtils.isNotBlank(password)) {
            config.setPassword(password);
        }

        return Redisson.create(config);
    }
}
