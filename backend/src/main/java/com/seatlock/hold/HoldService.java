package com.seatlock.hold;

import com.seatlock.common.ApiException;
import com.seatlock.common.AuditLog;
import com.seatlock.common.UserIdentity;
import com.seatlock.event.EventService;
import com.seatlock.realtime.SeatUpdate;
import com.seatlock.realtime.SeatUpdates;
import com.seatlock.seat.Seat;
import com.seatlock.seat.SeatRepository;
import com.seatlock.seat.SeatStatus;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HoldService {
    private final EventService events;
    private final SeatRepository seats;
    private final HoldRepository holds;
    private final AuditLog audit;
    private final SeatUpdates seatUpdates;
    private final long ttlSeconds;
    private final int maxSeats;

    public HoldService(EventService events, SeatRepository seats, HoldRepository holds, AuditLog audit,
                       SeatUpdates seatUpdates,
                       @Value("${seatlock.hold.ttl-seconds}") long ttlSeconds,
                       @Value("${seatlock.hold.max-seats}") int maxSeats) {
        this.events = events;
        this.seats = seats;
        this.holds = holds;
        this.audit = audit;
        this.seatUpdates = seatUpdates;
        this.ttlSeconds = ttlSeconds;
        this.maxSeats = maxSeats;
    }

    @Transactional
    public HoldResponse createHold(long eventId, String userId, List<Long> seatIds) {
        List<Long> orderedIds = seatIds.stream().distinct().sorted().toList();
        if (orderedIds.isEmpty() || orderedIds.size() > maxSeats) {
            throw ApiException.validation("seatIds must contain between 1 and " + maxSeats + " distinct IDs.");
        }

        events.requireEvent(eventId);
        List<Seat> lockedSeats = seats.lockByEventIdAndIds(eventId, orderedIds);
        if (lockedSeats.size() != orderedIds.size()) {
            throw ApiException.notFound("One or more seats were not found in event " + eventId + ".");
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (Seat seat : lockedSeats) {
            if (seat.statusAt(now) != SeatStatus.AVAILABLE) {
                throw ApiException.seatConflict("Seat " + seat.getId() + " is unavailable.");
            }
        }

        // Hold mutations acquire seat locks before hold locks, including lazy reclamation.
        List<Hold> priorHolds = lockedSeats.stream()
                .filter(seat -> seat.isExpiredAt(now))
                .map(Seat::getHoldId)
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .map(id -> holds.lockById(id).orElseThrow())
                .toList();

        Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant expiresAt = createdAt.plusSeconds(ttlSeconds);
        UUID holdId = holds.save(new Hold(eventId, userId, createdAt, expiresAt)).getId();
        lockedSeats.forEach(seat -> seat.placeHold(holdId, expiresAt));
        for (Hold priorHold : priorHolds) {
            // The last reclaimed seat removes the hold from the sweeper's seat index.
            if (priorHold.isActive() && priorHold.hasExpiredAt(now)
                    && !seats.existsByHoldIdAndStatus(priorHold.getId(), SeatStatus.HELD)) {
                markExpired(priorHold);
            }
        }
        audit.hold(eventId, holdId, AuditLog.Action.HELD, userId);
        seatUpdates.changed(eventId, SeatUpdate.Reason.HELD, lockedSeats);
        long totalPaise = lockedSeats.stream().mapToLong(Seat::getPricePaise).sum();
        return new HoldResponse(holdId, eventId, userId, orderedIds, totalPaise, expiresAt);
    }

    @Transactional
    public void releaseHold(UUID holdId, String userId) {
        List<Seat> lockedSeats = seats.lockInSeatOrder(seats.findHeldSeatIds(holdId));
        Hold hold = holds.lockById(holdId)
                .orElseThrow(() -> ApiException.notFound("Hold " + holdId + " was not found."));
        UserIdentity.requireOwner(hold.getUserId(), userId);
        if (hold.isConfirmed()) {
            throw ApiException.conflict("hold-already-confirmed", "The hold has already been confirmed.");
        }
        if (!hold.isActive()) {
            return;
        }

        List<Seat> releasedSeats = lockedSeats.stream().filter(seat -> seat.isHeldBy(holdId)).toList();
        releasedSeats.forEach(Seat::makeAvailable);
        hold.release();
        audit.hold(hold.getEventId(), holdId, AuditLog.Action.RELEASED, userId);
        seatUpdates.changed(hold.getEventId(), SeatUpdate.Reason.RELEASED, releasedSeats);
    }

    @Transactional
    public void expireHold(UUID holdId, Instant cutoff) {
        List<Seat> lockedSeats = seats.lockInSeatOrder(seats.findExpiredSeatIds(holdId, cutoff));
        Hold hold = holds.lockById(holdId).orElse(null);
        if (hold == null || !hold.isActive() || !hold.hasExpiredAt(cutoff)) {
            return;
        }

        List<Seat> expiredSeats = lockedSeats.stream()
                .filter(seat -> seat.isHeldBy(holdId) && seat.isExpiredAt(cutoff))
                .toList();
        expiredSeats.forEach(Seat::makeAvailable);
        markExpired(hold);
        seatUpdates.changed(hold.getEventId(), SeatUpdate.Reason.EXPIRED, expiredSeats);
    }

    private void markExpired(Hold hold) {
        hold.expire();
        audit.hold(hold.getEventId(), hold.getId(), AuditLog.Action.EXPIRED, "system");
    }
}
