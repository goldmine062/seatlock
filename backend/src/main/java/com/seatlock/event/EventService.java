package com.seatlock.event;

import com.seatlock.common.ApiException;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EventService {
    private final EventRepository events;

    public EventService(EventRepository events) {
        this.events = events;
    }

    @Transactional(readOnly = true)
    public List<EventSummary> listEvents() {
        return events.findSummaries(Instant.now());
    }

    public void requireEvent(long eventId) {
        if (!events.existsById(eventId)) {
            throw ApiException.notFound("Event " + eventId + " was not found.");
        }
    }
}
