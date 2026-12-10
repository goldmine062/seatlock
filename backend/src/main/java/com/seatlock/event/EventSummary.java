package com.seatlock.event;

import java.time.Instant;

public record EventSummary(
        long id,
        String name,
        String venue,
        Instant startsAt,
        long availableCount,
        long heldCount,
        long bookedCount,
        long revenuePaise
) {
}
