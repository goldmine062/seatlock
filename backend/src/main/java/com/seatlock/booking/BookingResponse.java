package com.seatlock.booking;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record BookingResponse(
        UUID bookingId,
        UUID holdId,
        long eventId,
        String userId,
        String userEmail,
        Booking.Status status,
        int totalPaise,
        List<BookedSeat> seats,
        Instant createdAt
) {
    public record BookedSeat(long seatId, String rowLabel, int seatNumber, String tier, int pricePaise) {
    }
}
