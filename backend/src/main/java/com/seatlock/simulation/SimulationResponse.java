package com.seatlock.simulation;

public record SimulationResponse(
        long seatId,
        int totalRequests,
        int succeeded,
        int conflicts,
        int rateLimited,
        String winnerUserId,
        long p50Ms,
        long p95Ms,
        long maxMs
) {
}
