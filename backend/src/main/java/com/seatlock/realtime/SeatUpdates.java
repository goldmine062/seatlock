package com.seatlock.realtime;

import com.seatlock.seat.Seat;
import java.time.Instant;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

@Component
public class SeatUpdates {
    private final ApplicationEventPublisher events;

    public SeatUpdates(ApplicationEventPublisher events) {
        this.events = events;
    }

    public void changed(long eventId, SeatUpdate.Reason reason, List<Seat> seats) {
        if (!seats.isEmpty()) {
            List<SeatUpdate.SeatState> snapshot = seats.stream().map(SeatUpdate.SeatState::from).toList();
            events.publishEvent(new SeatUpdate(eventId, reason, snapshot, Instant.now()));
        }
    }
}
