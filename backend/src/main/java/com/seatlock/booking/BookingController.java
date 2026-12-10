package com.seatlock.booking;

import com.seatlock.common.ApiException;
import com.seatlock.common.UserIdentity;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/bookings")
public class BookingController {
    private final BookingService bookings;

    public BookingController(BookingService bookings) {
        this.bookings = bookings;
    }

    @PostMapping
    @ApiResponse(responseCode = "201", description = "Booking created",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = BookingResponse.class)))
    @ApiResponse(responseCode = "200", description = "Existing booking returned for the same idempotency key and hold",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = BookingResponse.class)))
    public ResponseEntity<BookingResponse> checkout(@Valid @RequestBody BookingRequest request,
                                                   @RequestHeader(name = "Idempotency-Key") String key) {
        if (key.isBlank() || key.length() > 128) {
            throw ApiException.validation("Idempotency-Key must contain 1 to 128 non-blank characters.");
        }
        BookingService.Checkout checkout = bookings.checkout(request, key);
        return ResponseEntity.status(checkout.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(checkout.booking());
    }

    @GetMapping("/{bookingId}")
    public BookingResponse getBooking(@PathVariable UUID bookingId, @RequestHeader("X-User-Id") String userId) {
        return bookings.getBooking(bookingId, UserIdentity.requireValid(userId));
    }

    @PostMapping("/{bookingId}/cancel")
    public BookingResponse cancel(@PathVariable UUID bookingId, @RequestHeader("X-User-Id") String userId) {
        return bookings.cancel(bookingId, UserIdentity.requireValid(userId));
    }
}
