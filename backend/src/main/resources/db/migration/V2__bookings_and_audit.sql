CREATE TABLE bookings (
    id UUID PRIMARY KEY,
    event_id BIGINT NOT NULL REFERENCES events(id),
    hold_id UUID NOT NULL UNIQUE REFERENCES holds(id),
    user_id VARCHAR(100) NOT NULL,
    user_email VARCHAR(160) NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('CONFIRMED', 'CANCELLED')),
    total_paise INT NOT NULL CHECK (total_paise > 0),
    idempotency_key VARCHAR(128) NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE booking_seats (
    booking_id UUID NOT NULL REFERENCES bookings(id),
    seat_id BIGINT NOT NULL REFERENCES seats(id),
    price_paise INT NOT NULL CHECK (price_paise > 0),
    PRIMARY KEY (booking_id, seat_id)
);

CREATE TABLE audit_events (
    id BIGSERIAL PRIMARY KEY,
    event_id BIGINT NOT NULL,
    entity_type VARCHAR(30) NOT NULL CHECK (entity_type IN ('HOLD', 'BOOKING', 'SEAT')),
    entity_id VARCHAR(64) NOT NULL,
    action VARCHAR(30) NOT NULL CHECK (action IN ('HELD', 'RELEASED', 'EXPIRED', 'BOOKED', 'CANCELLED')),
    actor VARCHAR(100) NOT NULL,
    payload JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_bookings_hold_id ON bookings (hold_id);
CREATE INDEX idx_audit_events_event_created ON audit_events (event_id, created_at DESC);

-- M1 could leave an expired hold with no seats after inline reclamation.
WITH expired_holds AS (
    UPDATE holds h SET status = 'EXPIRED'
    WHERE h.status = 'ACTIVE' AND h.expires_at <= NOW()
        AND NOT EXISTS (SELECT 1 FROM seats s WHERE s.hold_id = h.id AND s.status = 'HELD')
    RETURNING h.id, h.event_id
)
INSERT INTO audit_events (event_id, entity_type, entity_id, action, actor)
SELECT event_id, 'HOLD', id::text, 'EXPIRED', 'system' FROM expired_holds;
