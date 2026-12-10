package com.seatlock.seat;

import java.time.Instant;
import java.util.UUID;

public record SeatResponse(
        long id,
        String rowLabel,
        int seatNumber,
        String tier,
        int pricePaise,
        SeatStatus status,
        UUID holdId,
        Instant holdExpiresAt
) {
}
