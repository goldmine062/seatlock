package com.seatlock.seat;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "seats")
public class Seat {
    @Id
    private Long id;

    @Column(name = "event_id", nullable = false)
    private long eventId;

    @Column(name = "row_label", nullable = false, length = 5)
    private String rowLabel;

    @Column(name = "seat_number", nullable = false)
    private int seatNumber;

    @Column(nullable = false, length = 20)
    private String tier;

    @Column(name = "price_paise", nullable = false)
    private int pricePaise;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SeatStatus status;

    @Column(name = "hold_id")
    private UUID holdId;

    @Column(name = "hold_expires_at")
    private Instant holdExpiresAt;

    protected Seat() {
    }

    public Long getId() {
        return id;
    }

    public int getPricePaise() {
        return pricePaise;
    }

    public String getRowLabel() {
        return rowLabel;
    }

    public int getSeatNumber() {
        return seatNumber;
    }

    public String getTier() {
        return tier;
    }

    public UUID getHoldId() {
        return holdId;
    }

    public Instant getHoldExpiresAt() {
        return holdExpiresAt;
    }

    public SeatStatus getStatus() {
        return status;
    }

    public boolean isHeldBy(UUID holdId) {
        return status == SeatStatus.HELD && holdId.equals(this.holdId);
    }

    public boolean isExpiredAt(Instant now) {
        return status == SeatStatus.HELD && holdExpiresAt != null && !holdExpiresAt.isAfter(now);
    }

    public SeatStatus statusAt(Instant now) {
        if (isExpiredAt(now)) {
            return SeatStatus.AVAILABLE;
        }
        return status;
    }

    public void placeHold(UUID holdId, Instant expiresAt) {
        this.status = SeatStatus.HELD;
        this.holdId = holdId;
        this.holdExpiresAt = expiresAt;
    }

    public void book() {
        status = SeatStatus.BOOKED;
        holdId = null;
        holdExpiresAt = null;
    }

    public void makeAvailable() {
        status = SeatStatus.AVAILABLE;
        holdId = null;
        holdExpiresAt = null;
    }

    SeatResponse toResponse(Instant now) {
        SeatStatus effectiveStatus = statusAt(now);
        boolean held = effectiveStatus == SeatStatus.HELD;
        return new SeatResponse(id, rowLabel, seatNumber, tier, pricePaise, effectiveStatus,
                held ? holdId : null, held ? holdExpiresAt : null);
    }
}
