package com.seatlock.hold;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record HoldRequest(
        @NotBlank @Size(max = 100) String userId,
        @NotEmpty List<@NotNull Long> seatIds
) {
}
