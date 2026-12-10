package com.seatlock.simulation;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record SimulationRequest(
        @NotNull Long seatId,
        @NotNull @Min(2) @Max(100) Integer concurrency
) {
}
