package com.seatlock.realtime;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
class SeatStreams {
    private final ConcurrentMap<Long, Set<SseEmitter>> emitters = new ConcurrentHashMap<>();

    SseEmitter register(long eventId) {
        var emitter = new SseEmitter(1_800_000L);
        emitter.onCompletion(() -> remove(eventId, emitter));
        emitter.onError(error -> remove(eventId, emitter));
        emitter.onTimeout(() -> {
            remove(eventId, emitter);
            emitter.complete();
        });
        emitters.compute(eventId, (id, existing) -> {
            Set<SseEmitter> stream = existing == null ? ConcurrentHashMap.newKeySet() : existing;
            stream.add(emitter);
            return stream;
        });
        send(eventId, emitter, SseEmitter.event().comment("connected"));
        return emitter;
    }

    void send(SeatUpdate update) {
        for (SseEmitter emitter : emitters.getOrDefault(update.eventId(), Set.of())) {
            send(update.eventId(), emitter,
                    SseEmitter.event().name("seat_updated").data(update, MediaType.APPLICATION_JSON));
        }
    }

    @Scheduled(fixedRate = 25_000, initialDelay = 25_000)
    void keepAlive() {
        emitters.forEach((eventId, stream) -> {
            for (SseEmitter emitter : stream) {
                send(eventId, emitter, SseEmitter.event().comment("keepalive"));
            }
        });
    }

    private void send(long eventId, SseEmitter emitter, SseEmitter.SseEventBuilder message) {
        try {
            emitter.send(message);
        } catch (IOException | IllegalStateException exception) {
            // The servlet container owns completion after a write failure.
            remove(eventId, emitter);
        }
    }

    private void remove(long eventId, SseEmitter emitter) {
        emitters.computeIfPresent(eventId, (id, stream) -> {
            stream.remove(emitter);
            return stream.isEmpty() ? null : stream;
        });
    }
}
