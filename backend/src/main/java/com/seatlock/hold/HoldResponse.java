package com.seatlock.hold;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record HoldResponse(
        UUID holdId,
        long eventId,
        String userId,
        List<Long> seatIds,
        long totalPaise,
        Instant expiresAt
) {
}
