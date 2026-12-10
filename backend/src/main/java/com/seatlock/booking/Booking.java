package com.seatlock.booking;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapKeyColumn;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "bookings")
public class Booking {
    public enum Status {
        CONFIRMED, CANCELLED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "event_id", nullable = false)
    private long eventId;

    @Column(name = "hold_id", nullable = false)
    private UUID holdId;

    @Column(name = "user_id", nullable = false, length = 100)
    private String userId;

    @Column(name = "user_email", nullable = false, length = 160)
    private String userEmail;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    @Column(name = "total_paise", nullable = false)
    private int totalPaise;

    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @ElementCollection
    @CollectionTable(name = "booking_seats", joinColumns = @JoinColumn(name = "booking_id"))
    @MapKeyColumn(name = "seat_id", nullable = false)
    @Column(name = "price_paise", nullable = false)
    private Map<Long, Integer> seatPrices = new HashMap<>();

    protected Booking() {
    }

    Booking(long eventId, BookingRequest request, String idempotencyKey, Instant createdAt,
            Map<Long, Integer> seatPrices) {
        this.eventId = eventId;
        this.holdId = request.holdId();
        this.userId = request.userId();
        this.userEmail = request.userEmail();
        this.status = Status.CONFIRMED;
        this.totalPaise = seatPrices.values().stream().reduce(0, Math::addExact);
        this.idempotencyKey = idempotencyKey;
        this.createdAt = createdAt;
        this.seatPrices.putAll(seatPrices);
    }

    UUID getId() {
        return id;
    }

    long getEventId() {
        return eventId;
    }

    UUID getHoldId() {
        return holdId;
    }

    String getUserId() {
        return userId;
    }

    Status getStatus() {
        return status;
    }

    Map<Long, Integer> getSeatPrices() {
        return seatPrices;
    }

    void cancel() {
        status = Status.CANCELLED;
    }

    BookingResponse toResponse(List<BookingResponse.BookedSeat> seats) {
        return new BookingResponse(id, holdId, eventId, userId, userEmail, status, totalPaise, seats, createdAt);
    }
}
