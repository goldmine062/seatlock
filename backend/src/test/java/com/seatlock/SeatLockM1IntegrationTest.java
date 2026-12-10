package com.seatlock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(useMainMethod = SpringBootTest.UseMainMethod.ALWAYS, properties = "seatlock.hold.ttl-seconds=2")
@AutoConfigureMockMvc
@Import(RedisTestSupport.Infrastructure.class)
class SeatLockM1IntegrationTest extends RedisTestSupport {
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
    void resetHolds() {
        jdbc.update("UPDATE seats SET status = 'AVAILABLE', hold_id = NULL, hold_expires_at = NULL WHERE status <> 'AVAILABLE'");
        jdbc.update("DELETE FROM holds");
    }

    @Test
    void listsSeededEventsAndExactSeatInventory() throws Exception {
        JsonNode events = body(mvc.perform(get("/api/events")).andExpect(status().isOk()));
        assertThat(events.size()).isEqualTo(2);
        assertEvent(events.get(0), 1, "Emergent Systems Summit", "Main Auditorium");
        assertEvent(events.get(1), 2, "Live Acoustic Night", "Open Air Amphitheater");

        for (int eventId = 1; eventId <= 2; eventId++) {
            JsonNode seats = body(mvc.perform(get("/api/events/{eventId}/seats", eventId)).andExpect(status().isOk()));
            assertThat(seats.size()).isEqualTo(40);
            for (int index = 0; index < 40; index++) {
                JsonNode seat = seats.get(index);
                int row = index / 10;
                assertThat(seat.size()).isEqualTo(8);
                assertThat(seat.get("id").asLong()).isEqualTo((eventId - 1L) * 40 + index + 1);
                assertThat(seat.get("rowLabel").asText()).isEqualTo(String.valueOf("ABCD".charAt(row)));
                assertThat(seat.get("seatNumber").asInt()).isEqualTo(index % 10 + 1);
                assertThat(seat.get("tier").asText()).isEqualTo(List.of("VIP", "REGULAR", "REGULAR", "BALCONY").get(row));
                assertThat(seat.get("pricePaise").asInt()).isEqualTo(List.of(150000, 80000, 80000, 50000).get(row));
                assertThat(seat.get("status").asText()).isEqualTo("AVAILABLE");
                assertThat(seat.get("holdId").isNull()).isTrue();
                assertThat(seat.get("holdExpiresAt").isNull()).isTrue();
            }
        }
    }

    @Test
    void createsOneHoldWithSortedDistinctSeatIds() throws Exception {
        JsonNode hold = body(postHold(1, "user-123", 11L, 1L, 11L).andExpect(status().isCreated())
                .andExpect(jsonPath("$.eventId").value(1))
                .andExpect(jsonPath("$.userId").value("user-123"))
                .andExpect(jsonPath("$.seatIds[0]").value(1))
                .andExpect(jsonPath("$.seatIds[1]").value(11))
                .andExpect(jsonPath("$.totalPaise").value(230000)));
        assertThat(hold.size()).isEqualTo(6);
        assertThat(hold.get("seatIds").size()).isEqualTo(2);
        UUID holdId = UUID.fromString(hold.get("holdId").asText());
        Instant expiresAt = Instant.parse(hold.get("expiresAt").asText());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM holds WHERE id = ? AND status = 'ACTIVE'",
                Long.class, holdId)).isEqualTo(1L);
        assertThat(jdbc.queryForList("SELECT id FROM seats WHERE hold_id = ? ORDER BY id", Long.class, holdId))
                .containsExactly(1L, 11L);
        mvc.perform(get("/api/events/1/seats")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("HELD"))
                .andExpect(jsonPath("$[0].holdId").value(holdId.toString()))
                .andExpect(jsonPath("$[0].holdExpiresAt").value(expiresAt.toString()));
        mvc.perform(get("/api/events")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].availableCount").value(38))
                .andExpect(jsonPath("$[0].heldCount").value(2));
    }

    @Test
    void rejectsContentionWithoutHoldingOtherSeats() throws Exception {
        postHold(1, "first", 2L).andExpect(status().isCreated());
        assertProblem(postHold(1, "second", 1L, 2L), 409, "seat-conflict");
        assertThat(jdbc.queryForObject("SELECT status FROM seats WHERE id = 1", String.class)).isEqualTo("AVAILABLE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM holds", Long.class)).isEqualTo(1L);
    }

    @Test
    void racingRequestsWithOppositeSeatOrderProduceOneWinner() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                start.await();
                return postHold(1, "first", 1L, 2L);
            });
            var second = executor.submit(() -> {
                start.await();
                return postHold(1, "second", 2L, 1L);
            });
            start.countDown();
            ResultActions firstResult = first.get(10, TimeUnit.SECONDS);
            ResultActions secondResult = second.get(10, TimeUnit.SECONDS);
            assertThat(List.of(firstResult.andReturn().getResponse().getStatus(),
                    secondResult.andReturn().getResponse().getStatus())).containsExactlyInAnyOrder(201, 409);
            ResultActions conflict = firstResult.andReturn().getResponse().getStatus() == 409 ? firstResult : secondResult;
            assertProblem(conflict, 409, "seat-conflict");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM holds", Long.class)).isEqualTo(1L);
    }

    @Test
    void rejectsInvalidRequestsAndHoldsWithMoreThanSixDistinctSeats() throws Exception {
        assertProblem(postHold(1, "user-123", 1L, 2L, 3L, 4L, 5L, 6L, 7L), 400, "validation-error");
        assertProblem(postHold(1, "user-123"), 400, "validation-error");
        assertProblem(postHold(1, "  ", 1L), 400, "validation-error");
        assertProblem(postHold(1, "a".repeat(101), 1L), 400, "validation-error");
        assertProblem(mvc.perform(post("/api/events/1/holds").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"user-123\",\"seatIds\":[null]}")), 400, "validation-error");
        assertProblem(mvc.perform(post("/api/events/1/holds").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":\"user-123\",\"seatIds\":[1.5]}")), 400, "validation-error");
        assertProblem(mvc.perform(post("/api/events/1/holds").contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":123,\"seatIds\":[1]}")), 400, "validation-error");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM holds", Long.class)).isZero();
    }

    @Test
    void returnsNotFoundForMissingEventMissingSeatAndSeatFromAnotherEvent() throws Exception {
        assertProblem(mvc.perform(get("/api/events/999/seats")), 404, "not-found");
        assertProblem(postHold(999, "user-123", 1L), 404, "not-found");
        assertProblem(postHold(1, "user-123", 1L, 999L), 404, "not-found");
        assertProblem(postHold(1, "user-123", 1L, 41L), 404, "not-found");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM holds", Long.class)).isZero();
    }

    @Test
    void treatsExpiredHoldsAsAvailableOnBothReadsAndAllowsReclaim() throws Exception {
        JsonNode first = body(postHold(1, "first", 1L).andExpect(status().isCreated()));
        UUID firstId = UUID.fromString(first.get("holdId").asText());
        Instant expiry = Instant.parse(first.get("expiresAt").asText());
        Instant created = jdbc.queryForObject("SELECT created_at FROM holds WHERE id = ?",
                (rs, row) -> rs.getTimestamp(1).toInstant(), firstId);
        assertThat(Duration.between(created, expiry)).isEqualTo(Duration.ofSeconds(2));
        await().atMost(Duration.ofSeconds(5)).until(() -> !Instant.now().isBefore(expiry));

        mvc.perform(get("/api/events")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].availableCount").value(40))
                .andExpect(jsonPath("$[0].heldCount").value(0));
        JsonNode seat = body(mvc.perform(get("/api/events/1/seats")).andExpect(status().isOk())).get(0);
        assertThat(seat.get("status").asText()).isEqualTo("AVAILABLE");
        assertThat(seat.get("holdId").isNull()).isTrue();
        assertThat(seat.get("holdExpiresAt").isNull()).isTrue();

        JsonNode second = body(postHold(1, "second", 1L).andExpect(status().isCreated()));
        UUID secondId = UUID.fromString(second.get("holdId").asText());
        assertThat(secondId).isNotEqualTo(firstId);
        assertThat(jdbc.queryForObject("SELECT hold_id FROM seats WHERE id = 1", UUID.class)).isEqualTo(secondId);
    }

    @Test
    void allowsTheFrontendCorsPreflightWithRequiredHeaders() throws Exception {
        mvc.perform(options("/api/events/1/holds")
                        .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Content-Type, Idempotency-Key, X-User-Id"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173"))
                .andExpect(result -> assertThat(result.getResponse().getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS)
                        .split("\\s*,\\s*")).containsExactlyInAnyOrder("GET", "POST", "DELETE", "OPTIONS"))
                .andExpect(result -> assertThat(result.getResponse().getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS)
                        .split("\\s*,\\s*")).containsExactlyInAnyOrder("Content-Type", "Idempotency-Key", "X-User-Id"));
    }

    private ResultActions postHold(long eventId, String userId, Long... seatIds) throws Exception {
        return mvc.perform(post("/api/events/{eventId}/holds", eventId).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("userId", userId, "seatIds", seatIds))));
    }

    private void assertProblem(ResultActions result, int code, String type) throws Exception {
        JsonNode problem = body(result.andExpect(status().is(code))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://seatlock.dev/errors/" + type))
                .andExpect(jsonPath("$.title").value(notNullValue()))
                .andExpect(jsonPath("$.status").value(code))
                .andExpect(jsonPath("$.detail").value(notNullValue())));
        assertThat(problem.size()).isEqualTo(5);
        assertThat(Instant.parse(problem.get("timestamp").asText())).isBeforeOrEqualTo(Instant.now());
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private void assertEvent(JsonNode event, long id, String name, String venue) {
        assertThat(event.size()).isEqualTo(8);
        assertThat(event.get("id").asLong()).isEqualTo(id);
        assertThat(event.get("name").asText()).isEqualTo(name);
        assertThat(event.get("venue").asText()).isEqualTo(venue);
        assertThat(Instant.parse(event.get("startsAt").asText())).isAfter(Instant.now());
        assertThat(event.get("availableCount").asLong()).isEqualTo(40);
        assertThat(event.get("heldCount").asLong()).isZero();
        assertThat(event.get("bookedCount").asLong()).isZero();
        assertThat(event.get("revenuePaise").asLong()).isZero();
    }
}
