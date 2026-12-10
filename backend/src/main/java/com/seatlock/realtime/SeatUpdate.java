package com.seatlock.realtime;

import com.seatlock.seat.Seat;
import com.seatlock.seat.SeatStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record SeatUpdate(long eventId, Reason reason, List<SeatState> seats, Instant timestamp) {
    public enum Reason {
        HELD, RELEASED, EXPIRED, BOOKED, CANCELLED
    }

    public record SeatState(long id, SeatStatus status, UUID holdId, Instant holdExpiresAt) {
        static SeatState from(Seat seat) {
            return new SeatState(seat.getId(), seat.getStatus(), seat.getHoldId(), seat.getHoldExpiresAt());
        }
    }

    String channel() {
        return "event:" + eventId + ":seats";
    }
}
