package com.seatlock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.seatlock.hold.HoldExpirySweeper;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(useMainMethod = SpringBootTest.UseMainMethod.ALWAYS,
        properties = {"seatlock.hold.ttl-seconds=2", "seatlock.sweeper.interval-ms=60000"})
@Import(RedisTestSupport.Infrastructure.class)
class SeatLockM2IntegrationTest extends RedisTestSupport {
    private static final String OWNER = "owner";
    private static final String EMAIL = "owner@seatlock.test";

    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired HoldExpirySweeper sweeper;
    @Autowired PlatformTransactionManager transactionManager;

    @BeforeEach
    void resetInventory() {
        jdbc.update("DELETE FROM booking_seats");
        jdbc.update("DELETE FROM bookings");
        jdbc.update("UPDATE seats SET status = 'AVAILABLE', hold_id = NULL, hold_expires_at = NULL WHERE status <> 'AVAILABLE'");
        jdbc.update("DELETE FROM holds");
        jdbc.update("DELETE FROM audit_events");
    }

    @Test
    void checkoutRetryLookupAndCancellationPreserveTheBookingContract() throws Exception {
        UUID holdId = uuid(createHold(11L, 1L), "holdId");
        JsonNode booking = body(checkout(holdId, OWNER, "checkout-1").andExpect(status().isCreated())
                .andExpect(jsonPath("$.holdId").value(holdId.toString()))
                .andExpect(jsonPath("$.eventId").value(1))
                .andExpect(jsonPath("$.userId").value(OWNER))
                .andExpect(jsonPath("$.userEmail").value(EMAIL))
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.totalPaise").value(230000))
                .andExpect(jsonPath("$.seats[0].seatId").value(1))
                .andExpect(jsonPath("$.seats[0].rowLabel").value("A"))
                .andExpect(jsonPath("$.seats[0].seatNumber").value(1))
                .andExpect(jsonPath("$.seats[0].tier").value("VIP"))
                .andExpect(jsonPath("$.seats[0].pricePaise").value(150000))
                .andExpect(jsonPath("$.seats[1].seatId").value(11))
                .andExpect(jsonPath("$.seats[1].pricePaise").value(80000)));
        UUID bookingId = uuid(booking, "bookingId");
        assertThat(booking.size()).isEqualTo(9);
        assertThat(booking.get("seats").size()).isEqualTo(2);
        assertThat(booking.get("seats").get(0).size()).isEqualTo(5);
        assertThat(Instant.parse(booking.get("createdAt").asText())).isBeforeOrEqualTo(Instant.now());
        assertThat(body(checkout(holdId, OWNER, "checkout-1").andExpect(status().isOk()))).isEqualTo(booking);
        assertThat(body(mvc.perform(get("/api/bookings/{id}", bookingId).header("X-User-Id", OWNER))
                .andExpect(status().isOk()))).isEqualTo(booking);
        assertProblem(checkout(holdId, OWNER, "new-key"), 409, "hold-already-confirmed");
        assertProblem(mvc.perform(delete("/api/holds/{id}", holdId).param("userId", OWNER)),
                409, "hold-already-confirmed");
        mvc.perform(get("/api/events")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].bookedCount").value(2))
                .andExpect(jsonPath("$[0].revenuePaise").value(230000));

        JsonNode cancelled = body(cancel(bookingId, OWNER).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED")));
        assertThat(cancelled.get("seats")).isEqualTo(booking.get("seats"));
        assertThat(body(checkout(holdId, OWNER, "checkout-1").andExpect(status().isOk()))).isEqualTo(cancelled);
        assertProblem(cancel(bookingId, OWNER), 409, "booking-already-cancelled");
        mvc.perform(get("/api/events")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].availableCount").value(40))
                .andExpect(jsonPath("$[0].bookedCount").value(0))
                .andExpect(jsonPath("$[0].revenuePaise").value(0));
        assertThat(auditActions(holdId)).containsExactly("HELD");
        assertThat(auditActions(bookingId)).containsExactly("BOOKED", "CANCELLED");
        assertThat(jdbc.queryForList("SELECT actor FROM audit_events ORDER BY id", String.class))
                .containsExactly(OWNER, OWNER, OWNER);
        assertThat(count("SELECT COUNT(*) FROM bookings")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM booking_seats")).isEqualTo(2);
    }

    @Test
    void enforcesBookingIdentityAndInputValidation() throws Exception {
        UUID holdId = uuid(createHold(1L), "holdId");
        assertProblem(mvc.perform(checkoutRequest(holdId, OWNER)), 400, "validation-error");
        assertProblem(checkout(holdId, OWNER, "  "), 400, "validation-error");
        assertProblem(checkout(holdId, OWNER, "x".repeat(129)), 400, "validation-error");
        assertProblem(checkout(holdId, "stranger", "wrong-owner"), 403, "forbidden");
        assertProblem(checkout(UUID.randomUUID(), OWNER, "missing-hold"), 404, "not-found");

        UUID bookingId = uuid(body(checkout(holdId, OWNER, "owner-key").andExpect(status().isCreated())), "bookingId");
        assertProblem(checkout(holdId, "stranger", "owner-key"), 403, "forbidden");
        assertProblem(mvc.perform(get("/api/bookings/{id}", bookingId)), 400, "validation-error");
        assertProblem(mvc.perform(get("/api/bookings/{id}", bookingId).header("X-User-Id", " ")),
                400, "validation-error");
        assertProblem(mvc.perform(get("/api/bookings/{id}", bookingId).header("X-User-Id", "stranger")),
                403, "forbidden");
        assertProblem(mvc.perform(get("/api/bookings/{id}", UUID.randomUUID()).header("X-User-Id", OWNER)),
                404, "not-found");
        assertProblem(mvc.perform(post("/api/bookings/{id}/cancel", bookingId)), 400, "validation-error");
        assertProblem(cancel(bookingId, " "), 400, "validation-error");
        assertProblem(cancel(bookingId, "stranger"), 403, "forbidden");
        assertProblem(cancel(UUID.randomUUID(), OWNER), 404, "not-found");
        assertThat(auditActions(bookingId)).containsExactly("BOOKED");
    }

    @Test
    void releasesTheOwnersHoldAndRecordsTheTransitionOnlyOnce() throws Exception {
        UUID holdId = uuid(createHold(2L, 1L), "holdId");
        assertProblem(mvc.perform(delete("/api/holds/{id}", holdId)), 400, "validation-error");
        assertProblem(mvc.perform(delete("/api/holds/{id}", holdId).param("userId", " ").header("X-User-Id", OWNER)),
                400, "validation-error");
        assertProblem(mvc.perform(delete("/api/holds/{id}", holdId).param("userId", "stranger")), 403, "forbidden");
        assertProblem(mvc.perform(delete("/api/holds/{id}", UUID.randomUUID()).param("userId", OWNER)), 404, "not-found");
        mvc.perform(delete("/api/holds/{id}", holdId).header("X-User-Id", OWNER)).andExpect(status().isNoContent());
        mvc.perform(delete("/api/holds/{id}", holdId).param("userId", OWNER)).andExpect(status().isNoContent());
        assertThat(holdStatus(holdId)).isEqualTo("RELEASED");
        assertThat(count("SELECT COUNT(*) FROM seats WHERE id IN (1, 2) AND status = 'AVAILABLE' AND hold_id IS NULL AND hold_expires_at IS NULL"))
                .isEqualTo(2);
        assertThat(auditActions(holdId)).containsExactly("HELD", "RELEASED");
        assertProblem(checkout(holdId, OWNER, "released"), 409, "hold-expired");
    }

    @Test
    void sweeperReclaimsExpiredInventoryAndAuditsOnlyOnce() throws Exception {
        JsonNode hold = createHold(1L, 2L);
        UUID holdId = uuid(hold, "holdId");
        sweeper.sweep();
        assertThat(holdStatus(holdId)).isEqualTo("ACTIVE");
        awaitExpiry(hold);
        assertProblem(checkout(holdId, OWNER, "expired"), 409, "hold-expired");
        sweeper.sweep();
        sweeper.sweep();
        assertThat(holdStatus(holdId)).isEqualTo("EXPIRED");
        assertThat(count("SELECT COUNT(*) FROM seats WHERE id IN (1, 2) AND status = 'AVAILABLE' AND hold_id IS NULL AND hold_expires_at IS NULL"))
                .isEqualTo(2);
        assertThat(auditActions(holdId)).containsExactly("HELD", "EXPIRED");
        assertThat(jdbc.queryForObject("SELECT actor FROM audit_events WHERE action = 'EXPIRED'", String.class))
                .isEqualTo("system");
        mvc.perform(delete("/api/holds/{id}", holdId).header("X-User-Id", OWNER)).andExpect(status().isNoContent());
        createHold(1L, 2L);
    }

    @Test
    void reclaimingTheLastSeatExpiresThePreviousHoldWithoutReleasingNewHolds() throws Exception {
        JsonNode original = createHold(1L, 2L);
        UUID oldId = uuid(original, "holdId");
        awaitExpiry(original);
        UUID firstReclaim = uuid(createHold(1L), "holdId");
        assertThat(holdStatus(oldId)).isEqualTo("ACTIVE");
        UUID secondReclaim = uuid(createHold(2L), "holdId");
        assertThat(holdStatus(oldId)).isEqualTo("EXPIRED");
        sweeper.sweep();
        assertThat(auditActions(oldId)).containsExactly("HELD", "EXPIRED");
        assertThat(jdbc.queryForList("SELECT hold_id FROM seats WHERE id IN (1, 2) ORDER BY id", UUID.class))
                .containsExactly(firstReclaim, secondReclaim);
    }

    @Test
    void simultaneousIdenticalCheckoutRequestsReturnOneBooking() throws Exception {
        UUID holdId = uuid(createHold(1L, 2L), "holdId");
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                start.await();
                return checkout(holdId, OWNER, "same-key");
            });
            var second = executor.submit(() -> {
                start.await();
                return checkout(holdId, OWNER, "same-key");
            });
            start.countDown();
            ResultActions firstResult = first.get(12, TimeUnit.SECONDS);
            ResultActions secondResult = second.get(12, TimeUnit.SECONDS);
            assertThat(List.of(code(firstResult), code(secondResult))).containsExactlyInAnyOrder(201, 200);
            assertThat(body(firstResult)).isEqualTo(body(secondResult));
        }
        assertThat(count("SELECT COUNT(*) FROM bookings")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE action = 'BOOKED'")).isEqualTo(1);
    }

    @Test
    void sharedKeyInsertRaceRollsBackTheLosingHoldAndReturnsConflict() throws Exception {
        try (var executor = Executors.newFixedThreadPool(2)) {
            UUID firstHold = uuid(createHold(1L), "holdId");
            UUID secondHold = uuid(createHold(2L), "holdId");
            CountDownLatch insertGate = new CountDownLatch(1);
            var first = executor.submit(() -> {
                insertGate.await();
                return checkout(firstHold, OWNER, "shared-key");
            });
            var second = executor.submit(() -> {
                insertGate.await();
                return checkout(secondHold, OWNER, "shared-key");
            });

            try {
                new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                    // SELECTs can pass while both transactions wait to insert the same key.
                    jdbc.execute("LOCK TABLE bookings IN SHARE MODE");
                    insertGate.countDown();
                    await().pollInterval(Duration.ofMillis(25)).atMost(Duration.ofSeconds(8)).until(() ->
                            count("SELECT COUNT(*) FROM pg_locks WHERE relation = 'bookings'::regclass "
                                    + "AND mode = 'RowExclusiveLock' AND NOT granted") == 2);
                });
            } finally {
                insertGate.countDown();
            }

            ResultActions firstResult = first.get(12, TimeUnit.SECONDS);
            ResultActions secondResult = second.get(12, TimeUnit.SECONDS);
            assertThat(List.of(code(firstResult), code(secondResult))).containsExactlyInAnyOrder(201, 409);
            boolean firstWon = code(firstResult) == 201;
            ResultActions loser = firstWon ? secondResult : firstResult;
            UUID losingHold = firstWon ? secondHold : firstHold;
            assertProblem(loser, 409, "idempotency-conflict");
            assertThat(holdStatus(losingHold)).isEqualTo("ACTIVE");
            assertThat(count("SELECT COUNT(*) FROM seats WHERE status = 'BOOKED'")).isEqualTo(1);
        }
        assertThat(count("SELECT COUNT(*) FROM bookings")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE action = 'BOOKED'")).isEqualTo(1);
    }

    @Test
    void migrationExpiresAnOrphanedHoldCreatedUnderV1() {
        var flyway = Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .schemas("m1_upgrade");
        flyway.target("1").load().migrate();
        UUID holdId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO m1_upgrade.holds (id, event_id, user_id, status, expires_at)
                VALUES (?, 1, ?, 'ACTIVE', NOW() - INTERVAL '1 second')
                """, holdId, OWNER);
        flyway.target("2").load().migrate();
        assertThat(jdbc.queryForObject("SELECT status FROM m1_upgrade.holds WHERE id = ?", String.class, holdId))
                .isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("SELECT action FROM m1_upgrade.audit_events WHERE entity_id = ?",
                String.class, holdId.toString())).isEqualTo("EXPIRED");
    }

    private JsonNode createHold(Long... seatIds) throws Exception {
        return body(mvc.perform(post("/api/events/1/holds").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("userId", OWNER, "seatIds", seatIds))))
                .andExpect(status().isCreated()));
    }

    private MockHttpServletRequestBuilder checkoutRequest(UUID holdId, String userId) throws Exception {
        return post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("holdId", holdId, "userId", userId, "userEmail", EMAIL)));
    }

    private ResultActions checkout(UUID holdId, String userId, String key) throws Exception {
        return mvc.perform(checkoutRequest(holdId, userId).header("Idempotency-Key", key));
    }

    private ResultActions cancel(UUID bookingId, String userId) throws Exception {
        return mvc.perform(post("/api/bookings/{id}/cancel", bookingId).header("X-User-Id", userId));
    }

    private void assertProblem(ResultActions result, int code, String type) throws Exception {
        JsonNode problem = body(result.andExpect(status().is(code))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://seatlock.dev/errors/" + type))
                .andExpect(jsonPath("$.status").value(code)));
        assertThat(problem.size()).isEqualTo(5);
        assertThat(problem.hasNonNull("title") && problem.hasNonNull("detail")).isTrue();
        assertThat(Instant.parse(problem.get("timestamp").asText())).isBeforeOrEqualTo(Instant.now());
    }

    private String holdStatus(UUID holdId) {
        return jdbc.queryForObject("SELECT status FROM holds WHERE id = ?", String.class, holdId);
    }

    private List<String> auditActions(UUID entityId) {
        return jdbc.queryForList("SELECT action FROM audit_events WHERE entity_id = ? ORDER BY id",
                String.class, entityId.toString());
    }

    private long count(String query) {
        return jdbc.queryForObject(query, Long.class);
    }

    private int code(ResultActions result) {
        return result.andReturn().getResponse().getStatus();
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private UUID uuid(JsonNode node, String field) {
        return UUID.fromString(node.get(field).asText());
    }

    private void awaitExpiry(JsonNode hold) {
        Instant expiresAt = Instant.parse(hold.get("expiresAt").asText());
        await().atMost(Duration.ofSeconds(5)).until(() -> !Instant.now().isBefore(expiresAt));
    }
}
