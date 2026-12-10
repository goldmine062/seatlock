package com.seatlock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(useMainMethod = SpringBootTest.UseMainMethod.ALWAYS)
@Import(RedisTestSupport.Infrastructure.class)
class BookingConcurrencyTest extends RedisTestSupport {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper json;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void resetInventory() {
        jdbc.update("DELETE FROM booking_seats");
        jdbc.update("DELETE FROM bookings");
        jdbc.update("UPDATE seats SET status = 'AVAILABLE', hold_id = NULL, hold_expires_at = NULL WHERE status <> 'AVAILABLE'");
        jdbc.update("DELETE FROM holds");
        jdbc.update("DELETE FROM audit_events");
    }

    @Test
    void fiftyConcurrentHoldAttemptsProduceOneWinnerAcrossThreeRuns() throws Exception {
        for (long seatId = 1; seatId <= 3; seatId++) {
            JsonNode simulation = body(simulate(1, Map.of("seatId", seatId, "concurrency", 50))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.seatId").value(seatId))
                    .andExpect(jsonPath("$.totalRequests").value(50))
                    .andExpect(jsonPath("$.succeeded").value(1))
                    .andExpect(jsonPath("$.conflicts").value(49))
                    .andExpect(jsonPath("$.rateLimited").value(0)));
            assertThat(simulation.size()).isEqualTo(9);
            assertLatencies(simulation);

            String winner = simulation.get("winnerUserId").asText();
            assertThat(winner).matches("sim-user-(?:[1-9]|[1-4][0-9]|50)");
            assertThat(jdbc.queryForObject("""
                    SELECT h.user_id FROM holds h JOIN seats s ON s.hold_id = h.id
                    WHERE s.id = ? AND s.status = 'HELD' AND h.status = 'ACTIVE'
                    """, String.class, seatId)).isEqualTo(winner);
        }
        assertThat(count("SELECT COUNT(*) FROM holds WHERE status = 'ACTIVE'")).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE action = 'HELD'")).isEqualTo(3);
    }

    @Test
    void opposingMultiSeatRequestsCompleteWithoutDeadlocksOrPartialHolds() throws Exception {
        for (long firstId = 1; firstId <= 9; firstId += 2) {
            long secondId = firstId + 1;
            List<ResultActions> results = race(List.of(
                    holdRequest("forward", List.of(firstId, secondId)),
                    holdRequest("reverse", List.of(secondId, firstId))));
            assertThat(results.stream().map(this::code).toList()).containsExactlyInAnyOrder(201, 409);

            ResultActions winningResponse = code(results.getFirst()) == 201 ? results.getFirst() : results.getLast();
            ResultActions losingResponse = code(results.getFirst()) == 409 ? results.getFirst() : results.getLast();
            assertProblem(losingResponse, 409, "seat-conflict");
            JsonNode winner = body(winningResponse);
            UUID holdId = UUID.fromString(winner.get("holdId").asText());
            JsonNode seatIds = winner.get("seatIds");
            assertThat(seatIds.size()).isEqualTo(2);
            assertThat(seatIds.get(0).asLong()).isEqualTo(firstId);
            assertThat(seatIds.get(1).asLong()).isEqualTo(secondId);
            assertThat(jdbc.queryForList("SELECT id FROM seats WHERE hold_id = ? AND status = 'HELD' ORDER BY id",
                    Long.class, holdId)).containsExactly(firstId, secondId);
        }
        assertThat(count("SELECT COUNT(*) FROM holds")).isEqualTo(5);
    }

    @Test
    void tenSimultaneousIdenticalCheckoutsReturnTheSameBooking() throws Exception {
        UUID holdId = UUID.fromString(body(mvc.perform(holdRequest("owner", List.of(1L, 2L)))
                .andExpect(status().isCreated())).get("holdId").asText());
        String request = json.writeValueAsString(Map.of("holdId", holdId, "userId", "owner",
                "userEmail", "owner@seatlock.test"));
        List<MockHttpServletRequestBuilder> checkouts = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            checkouts.add(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                    .header("Idempotency-Key", "same-checkout").content(request));
        }
        List<ResultActions> results = race(checkouts);
        assertThat(results.stream().map(this::code).toList())
                .containsExactlyInAnyOrder(201, 200, 200, 200, 200, 200, 200, 200, 200, 200);
        JsonNode booking = body(results.getFirst());
        UUID bookingId = UUID.fromString(booking.get("bookingId").asText());
        for (ResultActions result : results) {
            assertThat(body(result)).isEqualTo(booking);
        }
        assertThat(jdbc.queryForList("SELECT id FROM bookings", UUID.class)).containsExactly(bookingId);
        assertThat(jdbc.queryForList("SELECT seat_id FROM booking_seats WHERE booking_id = ? ORDER BY seat_id",
                Long.class, bookingId)).containsExactly(1L, 2L);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE action = 'BOOKED'")).isEqualTo(1);
    }

    @Test
    void oneHundredAttemptsAgainstAHeldSeatReportNoWinner() throws Exception {
        mvc.perform(holdRequest("existing-owner", List.of(1L))).andExpect(status().isCreated());
        JsonNode simulation = body(simulate(1, Map.of("seatId", 1, "concurrency", 100))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalRequests").value(100))
                .andExpect(jsonPath("$.succeeded").value(0))
                .andExpect(jsonPath("$.conflicts").value(100))
                .andExpect(jsonPath("$.rateLimited").value(0)));
        assertThat(simulation.get("winnerUserId").isNull()).isTrue();
        assertLatencies(simulation);
        assertThat(count("SELECT COUNT(*) FROM holds")).isEqualTo(1);
    }

    @Test
    void validatesConcurrencyAndSeatMembershipBeforeAttemptingHolds() throws Exception {
        assertProblem(simulate(1, Map.of("seatId", 1, "concurrency", 1)), 400, "validation-error");
        assertProblem(simulate(1, Map.of("seatId", 1, "concurrency", 101)), 400, "validation-error");
        assertProblem(simulate(1, Map.of("seatId", 1)), 400, "validation-error");
        assertProblem(simulate(1, Map.of("concurrency", 2)), 400, "validation-error");
        assertProblem(simulate(999, Map.of("seatId", 1, "concurrency", 2)), 404, "not-found");
        assertProblem(simulate(1, Map.of("seatId", 999, "concurrency", 2)), 404, "not-found");
        assertProblem(simulate(1, Map.of("seatId", 41, "concurrency", 2)), 404, "not-found");
        assertThat(count("SELECT COUNT(*) FROM holds")).isZero();
    }

    private List<ResultActions> race(List<MockHttpServletRequestBuilder> requests) throws Exception {
        CountDownLatch ready = new CountDownLatch(requests.size());
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(requests.size())) {
            try {
                List<Future<ResultActions>> pending = new ArrayList<>();
                for (var request : requests) {
                    pending.add(executor.submit(() -> {
                        ready.countDown();
                        start.await();
                        return mvc.perform(request);
                    }));
                }
                assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                start.countDown();
                List<ResultActions> results = new ArrayList<>();
                for (var response : pending) {
                    results.add(response.get(15, TimeUnit.SECONDS));
                }
                return results;
            } finally {
                executor.shutdownNow();
            }
        }
    }

    private MockHttpServletRequestBuilder holdRequest(String userId, List<Long> seatIds) throws Exception {
        return post("/api/events/1/holds").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("userId", userId, "seatIds", seatIds)));
    }

    private ResultActions simulate(long eventId, Map<String, ?> request) throws Exception {
        return mvc.perform(post("/api/events/{eventId}/simulate", eventId).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(request)));
    }

    private void assertLatencies(JsonNode simulation) {
        JsonNode p50 = simulation.get("p50Ms");
        JsonNode p95 = simulation.get("p95Ms");
        JsonNode max = simulation.get("maxMs");
        assertThat(p50.isIntegralNumber() && p95.isIntegralNumber() && max.isIntegralNumber()).isTrue();
        assertThat(p50.asLong()).isBetween(0L, p95.asLong());
        assertThat(p95.asLong()).isLessThanOrEqualTo(max.asLong());
    }

    private void assertProblem(ResultActions result, int code, String type) throws Exception {
        result.andExpect(status().is(code))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://seatlock.dev/errors/" + type))
                .andExpect(jsonPath("$.status").value(code));
    }

    private int code(ResultActions result) {
        return result.andReturn().getResponse().getStatus();
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private long count(String query) {
        return jdbc.queryForObject(query, Long.class);
    }
}
