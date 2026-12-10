package com.seatlock.simulation;

import com.seatlock.common.ApiException;
import com.seatlock.event.EventService;
import com.seatlock.hold.HoldService;
import com.seatlock.seat.SeatRepository;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class SimulationService {
    private record Attempt(String winnerUserId, long elapsedNanos) {
    }

    private final EventService events;
    private final SeatRepository seats;
    private final HoldService holds;

    public SimulationService(EventService events, SeatRepository seats, HoldService holds) {
        this.events = events;
        this.seats = seats;
        this.holds = holds;
    }

    public SimulationResponse simulate(long eventId, long seatId, int concurrency) {
        events.requireEvent(eventId);
        if (!seats.existsByIdAndEventId(seatId, eventId)) {
            throw ApiException.notFound("Seat " + seatId + " was not found in event " + eventId + ".");
        }

        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var completions = new ExecutorCompletionService<Attempt>(executor);
            try {
                List<Long> seatIds = List.of(seatId);
                for (int i = 1; i <= concurrency; i++) {
                    String userId = "sim-user-" + i;
                    completions.submit(() -> {
                        ready.countDown();
                        start.await();
                        return tryHold(eventId, userId, seatIds);
                    });
                }
                ready.await();
                start.countDown();
                return summarize(seatId, concurrency, completions);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Seat simulation was interrupted.", exception);
            } catch (ExecutionException exception) {
                if (exception.getCause() instanceof RuntimeException cause) {
                    throw cause;
                }
                throw new IllegalStateException("A seat simulation attempt failed.", exception.getCause());
            } finally {
                executor.shutdownNow();
            }
        }
    }

    private Attempt tryHold(long eventId, String userId, List<Long> seatIds) {
        long startNanos = System.nanoTime();
        try {
            holds.createHold(eventId, userId, seatIds);
        } catch (ApiException exception) {
            if (exception.status() != HttpStatus.CONFLICT) {
                throw exception;
            }
            return new Attempt(null, System.nanoTime() - startNanos);
        }
        return new Attempt(userId, System.nanoTime() - startNanos);
    }

    private SimulationResponse summarize(long seatId, int concurrency, ExecutorCompletionService<Attempt> completions)
            throws InterruptedException, ExecutionException {
        int succeeded = 0;
        String winnerUserId = null;
        long[] latencies = new long[concurrency];
        for (int i = 0; i < concurrency; i++) {
            Attempt attempt = completions.take().get();
            latencies[i] = attempt.elapsedNanos();
            if (attempt.winnerUserId() != null) {
                succeeded++;
                if (winnerUserId == null) {
                    winnerUserId = attempt.winnerUserId();
                }
            }
        }
        Arrays.sort(latencies);
        return new SimulationResponse(seatId, concurrency, succeeded, concurrency - succeeded, 0, winnerUserId,
                percentileMillis(latencies, 50), percentileMillis(latencies, 95), percentileMillis(latencies, 100));
    }

    private long percentileMillis(long[] sortedLatencies, int percentile) {
        int rank = (sortedLatencies.length * percentile + 99) / 100;
        return TimeUnit.NANOSECONDS.toMillis(sortedLatencies[rank - 1]);
    }
}
