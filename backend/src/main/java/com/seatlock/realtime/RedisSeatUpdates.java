package com.seatlock.realtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
class RedisSeatUpdates implements MessageListener {
    private static final Logger log = LoggerFactory.getLogger(RedisSeatUpdates.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final SeatStreams streams;

    RedisSeatUpdates(StringRedisTemplate redis, ObjectMapper json, SeatStreams streams) {
        this.redis = redis;
        this.json = json;
        this.streams = streams;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void publish(SeatUpdate update) {
        try {
            redis.convertAndSend(update.channel(), json.writeValueAsString(update));
        } catch (JsonProcessingException | DataAccessException exception) {
            log.error("Could not publish committed seat update for event {}", update.eventId(), exception);
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
        try {
            SeatUpdate update = json.readValue(message.getBody(), SeatUpdate.class);
            if (update != null && update.channel().equals(channel)) {
                streams.send(update);
            }
        } catch (IOException exception) {
            log.warn("Could not decode seat update on Redis channel {}", channel, exception);
        }
    }
}
