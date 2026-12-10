package com.seatlock.hold;

import com.seatlock.common.UserIdentity;
import com.seatlock.ratelimit.HoldRateLimiter;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HoldController {
    private final HoldService holds;
    private final HoldRateLimiter rateLimiter;

    public HoldController(HoldService holds, HoldRateLimiter rateLimiter) {
        this.holds = holds;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping("/api/events/{eventId}/holds")
    @ResponseStatus(HttpStatus.CREATED)
    public HoldResponse createHold(@PathVariable long eventId, @Valid @RequestBody HoldRequest request) {
        rateLimiter.requirePermit(request.userId());
        return holds.createHold(eventId, request.userId(), request.seatIds());
    }

    @DeleteMapping("/api/holds/{holdId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void releaseHold(@PathVariable UUID holdId,
                            @RequestParam(name = "userId", required = false) String userId,
                            @RequestHeader(name = "X-User-Id", required = false) String headerUserId) {
        holds.releaseHold(holdId, UserIdentity.requireValid(userId == null ? headerUserId : userId));
    }
}
