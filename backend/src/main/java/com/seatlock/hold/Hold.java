package com.seatlock.hold;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "holds")
public class Hold {
    private enum Status {
        ACTIVE, CONFIRMED, RELEASED, EXPIRED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "event_id", nullable = false)
    private long eventId;

    @Column(name = "user_id", nullable = false, length = 100)
    private String userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Hold() {
    }

    Hold(long eventId, String userId, Instant createdAt, Instant expiresAt) {
        this.eventId = eventId;
        this.userId = userId;
        this.status = Status.ACTIVE;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public UUID getId() {
        return id;
    }

    public long getEventId() {
        return eventId;
    }

    public String getUserId() {
        return userId;
    }

    public boolean isActive() {
        return status == Status.ACTIVE;
    }

    public boolean isConfirmed() {
        return status == Status.CONFIRMED;
    }

    public boolean hasExpiredAt(Instant now) {
        return !expiresAt.isAfter(now);
    }

    public void confirm() {
        status = Status.CONFIRMED;
    }

    void release() {
        status = Status.RELEASED;
    }

    void expire() {
        status = Status.EXPIRED;
    }
}
