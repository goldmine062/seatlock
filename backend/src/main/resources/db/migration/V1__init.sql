CREATE TABLE events (
    id BIGSERIAL PRIMARY KEY,
    name VARCHAR(120) NOT NULL,
    venue VARCHAR(120) NOT NULL,
    starts_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE holds (
    id UUID PRIMARY KEY,
    event_id BIGINT NOT NULL REFERENCES events(id),
    user_id VARCHAR(100) NOT NULL,
    status VARCHAR(20) NOT NULL CHECK (status IN ('ACTIVE', 'CONFIRMED', 'RELEASED', 'EXPIRED')),
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE seats (
    id BIGSERIAL PRIMARY KEY,
    event_id BIGINT NOT NULL REFERENCES events(id),
    row_label VARCHAR(5) NOT NULL,
    seat_number INT NOT NULL,
    tier VARCHAR(20) NOT NULL,
    price_paise INT NOT NULL CHECK (price_paise > 0),
    status VARCHAR(20) NOT NULL DEFAULT 'AVAILABLE' CHECK (status IN ('AVAILABLE', 'HELD', 'BOOKED')),
    hold_id UUID REFERENCES holds(id),
    hold_expires_at TIMESTAMPTZ,
    UNIQUE (event_id, row_label, seat_number)
);

CREATE INDEX idx_seats_event_status ON seats (event_id, status);
CREATE INDEX idx_seats_expired_holds ON seats (hold_expires_at) WHERE status = 'HELD';
CREATE INDEX idx_seats_hold_id ON seats (hold_id) WHERE hold_id IS NOT NULL;

INSERT INTO events (id, name, venue, starts_at) VALUES
    (1, 'Emergent Systems Summit', 'Main Auditorium', NOW() + INTERVAL '7 days'),
    (2, 'Live Acoustic Night', 'Open Air Amphitheater', NOW() + INTERVAL '14 days');

INSERT INTO seats (id, event_id, row_label, seat_number, tier, price_paise)
SELECT (e.id - 1) * 40 + (r.row_number - 1) * 10 + n.seat_number,
       e.id, r.row_label, n.seat_number, r.tier, r.price_paise
FROM events e
CROSS JOIN (VALUES
    (1, 'A', 'VIP', 150000),
    (2, 'B', 'REGULAR', 80000),
    (3, 'C', 'REGULAR', 80000),
    (4, 'D', 'BALCONY', 50000)
) AS r(row_number, row_label, tier, price_paise)
CROSS JOIN generate_series(1, 10) AS n(seat_number);

SELECT setval(pg_get_serial_sequence('events', 'id'), (SELECT MAX(id) FROM events));
SELECT setval(pg_get_serial_sequence('seats', 'id'), (SELECT MAX(id) FROM seats));
