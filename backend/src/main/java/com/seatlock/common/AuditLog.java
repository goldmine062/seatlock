package com.seatlock.common;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class AuditLog {
    public enum Action {
        HELD, RELEASED, EXPIRED, BOOKED, CANCELLED
    }

    private final JdbcTemplate jdbc;

    public AuditLog(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void hold(long eventId, UUID holdId, Action action, String actor) {
        insert(eventId, "HOLD", holdId, action, actor);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void booking(long eventId, UUID bookingId, Action action, String actor) {
        insert(eventId, "BOOKING", bookingId, action, actor);
    }

    private void insert(long eventId, String entityType, UUID entityId, Action action, String actor) {
        jdbc.update("""
                INSERT INTO audit_events (event_id, entity_type, entity_id, action, actor)
                VALUES (?, ?, ?, ?, ?)
                """, eventId, entityType, entityId.toString(), action.name(), actor);
    }
}
