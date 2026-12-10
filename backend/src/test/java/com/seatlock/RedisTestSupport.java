package com.seatlock;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;

@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
abstract class RedisTestSupport {
    private static final int REDIS_PORT = 6379;

    @Autowired
    StringRedisTemplate redis;

    @BeforeEach
    void resetRedis() {
        redis.execute((RedisCallback<Void>) connection -> {
            connection.serverCommands().flushDb();
            return null;
        });
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infrastructure {
        @Bean(initMethod = "start", destroyMethod = "stop")
        GenericContainer<?> redisContainer() {
            return new GenericContainer<>("redis:7").withExposedPorts(REDIS_PORT);
        }

        @Bean
        DynamicPropertyRegistrar redisProperties(GenericContainer<?> redisContainer) {
            return registry -> {
                registry.add("spring.data.redis.host", redisContainer::getHost);
                registry.add("spring.data.redis.port", () -> redisContainer.getMappedPort(REDIS_PORT));
            };
        }
    }
}
