package com.seatlock.booking;

import com.seatlock.common.ApiException;
import com.seatlock.common.AuditLog;
import com.seatlock.common.UserIdentity;
import com.seatlock.hold.Hold;
import com.seatlock.hold.HoldRepository;
import com.seatlock.realtime.SeatUpdate;
import com.seatlock.realtime.SeatUpdates;
import com.seatlock.seat.Seat;
import com.seatlock.seat.SeatRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class BookingService {
    private static final String IDEMPOTENCY_CONSTRAINT = "bookings_idempotency_key_key";

    record Checkout(BookingResponse booking, boolean created) {
    }

    private final BookingRepository bookings;
    private final HoldRepository holds;
    private final SeatRepository seats;
    private final AuditLog audit;
    private final SeatUpdates seatUpdates;
    private final TransactionTemplate readTransaction;
    private final TransactionTemplate writeTransaction;

    public BookingService(BookingRepository bookings, HoldRepository holds, SeatRepository seats,
                          AuditLog audit, SeatUpdates seatUpdates, PlatformTransactionManager transactionManager) {
        this.bookings = bookings;
        this.holds = holds;
        this.seats = seats;
        this.audit = audit;
        this.seatUpdates = seatUpdates;
        this.readTransaction = new TransactionTemplate(transactionManager);
        readTransaction.setReadOnly(true);
        readTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.writeTransaction = new TransactionTemplate(transactionManager);
        writeTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public Checkout checkout(BookingRequest request, String key) {
        Optional<Checkout> existing = readTransaction.execute(tx -> findRetry(request, key));
        if (existing.isPresent()) {
            return existing.get();
        }

        try {
            return writeTransaction.execute(tx -> createOrReplay(request, key));
        } catch (DataIntegrityViolationException exception) {
            if (!(exception.getCause() instanceof ConstraintViolationException violation)
                    || !IDEMPOTENCY_CONSTRAINT.equals(violation.getConstraintName())) {
                throw exception;
            }
            // The insert has rolled back. Read the winner in a fresh transaction.
            return readTransaction.execute(tx -> findRetry(request, key).orElseThrow(() -> exception));
        }
    }

    private Checkout createOrReplay(BookingRequest request, String key) {
        UUID holdId = request.holdId();
        List<Seat> lockedSeats = seats.lockInSeatOrder(seats.findHeldSeatIds(holdId));
        Optional<Hold> lockedHold = holds.lockById(holdId);
        Optional<Checkout> retry = findRetry(request, key);
        if (retry.isPresent()) {
            return retry.get();
        }

        Hold hold = lockedHold.orElseThrow(() -> ApiException.notFound("Hold " + holdId + " was not found."));
        UserIdentity.requireOwner(hold.getUserId(), request.userId());
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        if (hold.isConfirmed()) {
            throw ApiException.conflict("hold-already-confirmed", "The hold has already been confirmed.");
        }
        if (!hold.isActive() || hold.hasExpiredAt(now) || lockedSeats.isEmpty()
                || lockedSeats.stream().anyMatch(seat -> !seat.isHeldBy(holdId) || seat.isExpiredAt(now))) {
            throw ApiException.conflict("hold-expired", "The hold is no longer available for checkout.");
        }

        Map<Long, Integer> seatPrices = lockedSeats.stream()
                .collect(Collectors.toMap(Seat::getId, Seat::getPricePaise));
        Booking booking = bookings.saveAndFlush(new Booking(hold.getEventId(), request, key, now, seatPrices));
        lockedSeats.forEach(Seat::book);
        hold.confirm();
        audit.booking(booking.getEventId(), booking.getId(), AuditLog.Action.BOOKED, request.userId());
        seatUpdates.changed(booking.getEventId(), SeatUpdate.Reason.BOOKED, lockedSeats);
        return new Checkout(response(booking, lockedSeats), true);
    }

    private Optional<Checkout> findRetry(BookingRequest request, String key) {
        return bookings.findByIdempotencyKey(key).map(booking -> {
            if (!booking.getHoldId().equals(request.holdId())) {
                throw ApiException.conflict("idempotency-conflict", "The idempotency key belongs to a different hold.");
            }
            UserIdentity.requireOwner(booking.getUserId(), request.userId());
            return new Checkout(loadResponse(booking), false);
        });
    }

    @Transactional(readOnly = true)
    public BookingResponse getBooking(UUID bookingId, String userId) {
        Booking booking = bookings.findById(bookingId).orElseThrow(() -> missingBooking(bookingId));
        UserIdentity.requireOwner(booking.getUserId(), userId);
        return loadResponse(booking);
    }

    @Transactional
    public BookingResponse cancel(UUID bookingId, String userId) {
        Booking booking = bookings.lockById(bookingId).orElseThrow(() -> missingBooking(bookingId));
        UserIdentity.requireOwner(booking.getUserId(), userId);
        if (booking.getStatus() == Booking.Status.CANCELLED) {
            throw ApiException.conflict("booking-already-cancelled", "The booking has already been cancelled.");
        }

        List<Seat> bookedSeats = seats.lockInSeatOrder(List.copyOf(booking.getSeatPrices().keySet()));
        bookedSeats.forEach(Seat::makeAvailable);
        booking.cancel();
        audit.booking(booking.getEventId(), bookingId, AuditLog.Action.CANCELLED, userId);
        seatUpdates.changed(booking.getEventId(), SeatUpdate.Reason.CANCELLED, bookedSeats);
        return response(booking, bookedSeats);
    }

    private BookingResponse loadResponse(Booking booking) {
        return response(booking, seats.findByIdInOrderByIdAsc(List.copyOf(booking.getSeatPrices().keySet())));
    }

    private BookingResponse response(Booking booking, List<Seat> bookedSeats) {
        return booking.toResponse(bookedSeats.stream()
                .map(seat -> new BookingResponse.BookedSeat(seat.getId(), seat.getRowLabel(), seat.getSeatNumber(),
                        seat.getTier(), booking.getSeatPrices().get(seat.getId())))
                .toList());
    }

    private ApiException missingBooking(UUID bookingId) {
        return ApiException.notFound("Booking " + bookingId + " was not found.");
    }
}
