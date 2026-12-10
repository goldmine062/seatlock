package com.seatlock.realtime;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

@Configuration(proxyBeanMethods = false)
class RedisSeatUpdatesConfiguration {
    @Bean(defaultCandidate = false, destroyMethod = "shutdownNow")
    ExecutorService seatUpdateDispatch() {
        return Executors.newSingleThreadExecutor(Thread.ofPlatform().name("seatlock-seat-updates").factory());
    }

    @Bean
    RedisMessageListenerContainer seatUpdateSubscriptions(RedisConnectionFactory connectionFactory,
            RedisSeatUpdates listener, @Qualifier("seatUpdateDispatch") ExecutorService seatUpdateDispatch) {
        var subscriptions = new RedisMessageListenerContainer();
        subscriptions.setConnectionFactory(connectionFactory);
        subscriptions.setTaskExecutor(seatUpdateDispatch);
        subscriptions.addMessageListener(listener, new PatternTopic("event:*:seats"));
        return subscriptions;
    }
}
