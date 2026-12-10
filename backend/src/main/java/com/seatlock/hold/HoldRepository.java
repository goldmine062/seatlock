package com.seatlock.hold;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface HoldRepository extends JpaRepository<Hold, UUID> {
    @Query(value = "SELECT h.* FROM holds h WHERE h.id = :id FOR UPDATE OF h", nativeQuery = true)
    Optional<Hold> lockById(@Param("id") UUID id);
}
