package com.seatlock.hold;

import com.seatlock.seat.SeatRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class HoldExpirySweeper {
    private final SeatRepository seats;
    private final HoldService holds;

    public HoldExpirySweeper(SeatRepository seats, HoldService holds) {
        this.seats = seats;
        this.holds = holds;
    }

    @Scheduled(fixedDelayString = "${seatlock.sweeper.interval-ms}",
            initialDelayString = "${seatlock.sweeper.interval-ms}")
    public void sweep() {
        Instant cutoff = Instant.now().truncatedTo(ChronoUnit.MICROS);
        for (var holdId : seats.findExpiredHoldIds(cutoff)) {
            holds.expireHold(holdId, cutoff);
        }
    }
}
