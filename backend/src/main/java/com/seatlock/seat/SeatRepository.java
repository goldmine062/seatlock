package com.seatlock.seat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SeatRepository extends JpaRepository<Seat, Long> {
    List<Seat> findByEventIdOrderByIdAsc(long eventId);

    boolean existsByIdAndEventId(long seatId, long eventId);

    List<Seat> findByIdInOrderByIdAsc(List<Long> seatIds);

    boolean existsByHoldIdAndStatus(UUID holdId, SeatStatus status);

    @Query("select s.id from Seat s where s.holdId = :holdId and s.status = HELD")
    List<Long> findHeldSeatIds(@Param("holdId") UUID holdId);

    @Query(value = """
            SELECT DISTINCT s.hold_id FROM seats s
            WHERE s.status = 'HELD' AND s.hold_expires_at <= :cutoff AND s.hold_id IS NOT NULL
            """, nativeQuery = true)
    List<UUID> findExpiredHoldIds(@Param("cutoff") Instant cutoff);

    @Query(value = """
            SELECT s.id FROM seats s
            WHERE s.hold_id = :holdId AND s.status = 'HELD' AND s.hold_expires_at <= :cutoff
            """, nativeQuery = true)
    List<Long> findExpiredSeatIds(@Param("holdId") UUID holdId, @Param("cutoff") Instant cutoff);

    @Query(value = """
            SELECT s.* FROM seats s WHERE s.id IN (:seatIds)
            ORDER BY s.id ASC
            FOR UPDATE OF s
            """, nativeQuery = true)
    List<Seat> lockByIds(@Param("seatIds") List<Long> seatIds);

    default List<Seat> lockInSeatOrder(List<Long> seatIds) {
        List<Long> orderedIds = seatIds.stream().distinct().sorted().toList();
        return orderedIds.isEmpty() ? List.of() : lockByIds(orderedIds);
    }

    @Query(value = """
            SELECT s.*
            FROM seats s
            WHERE s.event_id = :eventId AND s.id IN (:seatIds)
            ORDER BY s.id ASC
            FOR UPDATE OF s
            """, nativeQuery = true)
    List<Seat> lockByEventIdAndIds(@Param("eventId") long eventId, @Param("seatIds") List<Long> seatIds);
}
