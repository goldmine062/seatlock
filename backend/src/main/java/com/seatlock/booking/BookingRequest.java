package com.seatlock.booking;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record BookingRequest(
        @NotNull UUID holdId,
        @NotBlank @Size(max = 100) String userId,
        @NotBlank @Email @Size(max = 160) String userEmail
) {
}
