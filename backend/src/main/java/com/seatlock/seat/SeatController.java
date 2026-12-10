package com.seatlock.seat;

import com.seatlock.event.EventService;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SeatController {
    private final EventService events;
    private final SeatRepository seats;

    public SeatController(EventService events, SeatRepository seats) {
        this.events = events;
        this.seats = seats;
    }

    @GetMapping("/api/events/{eventId}/seats")
    public List<SeatResponse> listSeats(@PathVariable long eventId) {
        events.requireEvent(eventId);
        List<Seat> eventSeats = seats.findByEventIdOrderByIdAsc(eventId);
        Instant now = Instant.now();
        return eventSeats.stream().map(seat -> seat.toResponse(now)).toList();
    }
}
