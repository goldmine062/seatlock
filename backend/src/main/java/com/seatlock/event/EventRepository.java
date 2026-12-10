package com.seatlock.event;

import java.time.Instant;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EventRepository extends JpaRepository<Event, Long> {
    @Query("""
            select new com.seatlock.event.EventSummary(
                e.id, e.name, e.venue, e.startsAt,
                count(case when s.status = AVAILABLE
                    or (s.status = HELD and s.holdExpiresAt <= :now) then 1 else null end),
                count(case when s.status = HELD
                    and (s.holdExpiresAt is null or s.holdExpiresAt > :now) then 1 else null end),
                count(case when s.status = BOOKED then 1 else null end),
                (select coalesce(sum(b.totalPaise), 0L) from Booking b
                    where b.eventId = e.id and b.status = CONFIRMED))
            from Event e left join Seat s on s.eventId = e.id
            group by e.id, e.name, e.venue, e.startsAt
            order by e.id asc
            """)
    List<EventSummary> findSummaries(@Param("now") Instant now);
}
