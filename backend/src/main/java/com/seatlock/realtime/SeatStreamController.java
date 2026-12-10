package com.seatlock.realtime;

import com.seatlock.event.EventService;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
class SeatStreamController {
    private final EventService events;
    private final SeatStreams streams;

    SeatStreamController(EventService events, SeatStreams streams) {
        this.events = events;
        this.streams = streams;
    }

    @GetMapping(value = "/api/events/{eventId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @ApiResponse(responseCode = "200", description = "SSE stream of seat_updated messages with keepalive comments",
            content = @Content(mediaType = MediaType.TEXT_EVENT_STREAM_VALUE, schema = @Schema(implementation = SeatUpdate.class)))
    public SseEmitter stream(@PathVariable long eventId) {
        events.requireEvent(eventId);
        return streams.register(eventId);
    }
}
