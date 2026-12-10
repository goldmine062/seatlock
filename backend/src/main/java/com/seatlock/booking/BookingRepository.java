package com.seatlock.booking;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BookingRepository extends JpaRepository<Booking, UUID> {
    Optional<Booking> findByIdempotencyKey(String idempotencyKey);

    @Query(value = "SELECT b.* FROM bookings b WHERE b.id = :id FOR UPDATE OF b", nativeQuery = true)
    Optional<Booking> lockById(@Param("id") UUID id);
}
