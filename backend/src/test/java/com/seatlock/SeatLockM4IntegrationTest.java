package com.seatlock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.seatlock.hold.HoldExpirySweeper;
import com.seatlock.hold.HoldService;
import com.seatlock.realtime.SeatUpdate;
import com.seatlock.seat.SeatStatus;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(useMainMethod = SpringBootTest.UseMainMethod.ALWAYS, properties = "seatlock.sweeper.interval-ms=60000")
@Import(RedisTestSupport.Infrastructure.class)
class SeatLockM4IntegrationTest extends RedisTestSupport {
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
    @Autowired HoldService holds;
    @Autowired HoldExpirySweeper sweeper;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired ApplicationContext context;

    private final List<MvcResult> streams = new ArrayList<>();

    @BeforeEach
    void resetInventory() {
        jdbc.update("DELETE FROM booking_seats");
        jdbc.update("DELETE FROM bookings");
        jdbc.update("UPDATE seats SET status = 'AVAILABLE', hold_id = NULL, hold_expires_at = NULL WHERE status <> 'AVAILABLE'");
        jdbc.update("DELETE FROM holds");
        jdbc.update("DELETE FROM audit_events");
    }

    @AfterEach
    void closeStreams() throws IOException {
        for (MvcResult stream : List.copyOf(streams)) {
            notifyAsync(stream, AsyncListener::onComplete);
        }
    }

    @Test
    void onlyCommittedSeatChangesReachSseClients() throws Exception {
        MvcResult stream = openStream(1);
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            holds.createHold(1, "rolled-back", List.of(1L));
            assertNoUpdates(stream);
            status.setRollbackOnly();
        });
        assertNoUpdates(stream);

        UUID holdId = transaction.execute(status -> {
            UUID id = holds.createHold(1, "committed", List.of(2L)).holdId();
            assertNoUpdates(stream);
            return id;
        });
        JsonNode update = awaitUpdate(stream, 0);
        assertUpdate(update, 1, "HELD", "HELD", List.of(2L));
        assertThat(update.at("/seats/0/holdId").asText()).isEqualTo(holdId.toString());
        assertThat(jdbc.queryForObject("SELECT status FROM seats WHERE id = 1", String.class)).isEqualTo("AVAILABLE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE actor = 'rolled-back'", Long.class))
                .isZero();
    }

    @Test
    void redisFansOutEveryTransitionToBothClientsOfTheMatchingEvent() throws Exception {
        MvcResult first = openStream(1);
        MvcResult second = openStream(1);
        MvcResult otherEvent = openStream(2);

        JsonNode hold = body(mvc.perform(holdRequest(1, "owner", 2, 1)).andExpect(status().isCreated()));
        String holdId = hold.get("holdId").asText();
        JsonNode held = assertBoth(first, second, 0, "HELD", "HELD", List.of(1L, 2L));
        for (JsonNode seat : held.get("seats")) {
            assertThat(seat.get("holdId").asText()).isEqualTo(holdId);
            assertThat(seat.get("holdExpiresAt").asText()).isEqualTo(hold.get("expiresAt").asText());
        }

        mvc.perform(delete("/api/holds/{id}", holdId).header("X-User-Id", "owner"))
                .andExpect(status().isNoContent());
        assertBoth(first, second, 1, "RELEASED", "AVAILABLE", List.of(1L, 2L));

        JsonNode newHold = body(mvc.perform(holdRequest(1, "owner", 1)).andExpect(status().isCreated()));
        assertBoth(first, second, 2, "HELD", "HELD", List.of(1L));
        JsonNode booking = body(mvc.perform(post("/api/bookings").contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "m4-checkout")
                .content(json.writeValueAsString(Map.of("holdId", newHold.get("holdId").asText(),
                        "userId", "owner", "userEmail", "owner@seatlock.test"))))
                .andExpect(status().isCreated()));
        assertBoth(first, second, 3, "BOOKED", "BOOKED", List.of(1L));
        mvc.perform(post("/api/bookings/{id}/cancel", booking.get("bookingId").asText()).header("X-User-Id", "owner"))
                .andExpect(status().isOk());
        assertBoth(first, second, 4, "CANCELLED", "AVAILABLE", List.of(1L));

        JsonNode expiring = body(mvc.perform(holdRequest(1, "owner", 3)).andExpect(status().isCreated()));
        assertBoth(first, second, 5, "HELD", "HELD", List.of(3L));
        Timestamp expiredAt = Timestamp.from(Instant.now().minusSeconds(1));
        jdbc.update("UPDATE holds SET expires_at = ? WHERE id = ?", expiredAt,
                UUID.fromString(expiring.get("holdId").asText()));
        jdbc.update("UPDATE seats SET hold_expires_at = ? WHERE id = 3", expiredAt);
        sweeper.sweep();
        assertBoth(first, second, 6, "EXPIRED", "AVAILABLE", List.of(3L));

        var remote = new SeatUpdate(2, SeatUpdate.Reason.RELEASED,
                List.of(new SeatUpdate.SeatState(41, SeatStatus.AVAILABLE, null, null)), Instant.now());
        assertThat(redis.convertAndSend("event:2:seats", json.writeValueAsString(remote))).isPositive();
        assertUpdate(awaitUpdate(otherEvent, 0), 2, "RELEASED", "AVAILABLE", List.of(41L));
        assertThat(frames(first)).hasSize(7);
        assertThat(frames(second)).hasSize(7);
        assertThat(frames(otherEvent)).hasSize(1);
    }

    @Test
    void heartbeatAndServletCallbacksMaintainTheEmitterRegistry() throws Exception {
        MvcResult completed = openStream(1);
        MvcResult timedOut = openStream(1);
        MvcResult disconnected = openStream(2);
        Object registry = context.getBean("seatStreams");
        var emitters = (Map<?, ?>) ReflectionTestUtils.getField(registry, "emitters");
        assertThat((Set<?>) emitters.get(1L)).hasSize(2);
        assertThat((Set<?>) emitters.get(2L)).hasSize(1);

        ReflectionTestUtils.invokeMethod(registry, "keepAlive");
        assertThat(wire(completed)).contains(":keepalive\n\n");
        assertThat(wire(timedOut)).contains(":keepalive\n\n");
        assertThat(wire(disconnected)).contains(":keepalive\n\n");

        notifyAsync(completed, AsyncListener::onComplete);
        assertThat((Set<?>) emitters.get(1L)).hasSize(1);
        notifyAsync(timedOut, AsyncListener::onTimeout);
        assertThat(emitters.containsKey(1L)).isFalse();
        notifyAsync(disconnected, AsyncListener::onError);
        assertThat(emitters).isEmpty();
    }

    @Test
    void burstUsesOneAtomicQuotaPerUserAndReturnsRemainingRetryTime() throws Exception {
        List<Future<ResultActions>> pending = new ArrayList<>();
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(12)) {
            for (int i = 1; i <= 12; i++) {
                MockHttpServletRequestBuilder hold = holdRequest(1, "quota", i);
                pending.add(executor.submit(() -> {
                    start.await();
                    return mvc.perform(hold);
                }));
            }
            start.countDown();
            int accepted = 0;
            for (var response : pending) {
                ResultActions result = response.get(15, TimeUnit.SECONDS);
                if (result.andReturn().getResponse().getStatus() == 201) {
                    accepted++;
                } else {
                    assertThrottled(result, 60);
                }
            }
            assertThat(accepted).isEqualTo(10);
        }
        String key = "ratelimit:holds:quota";
        assertThat(redis.opsForValue().get(key)).isEqualTo("12");
        assertThrottled(mvc.perform(holdRequest(2, "quota", 41)), 60);
        mvc.perform(holdRequest(2, "independent", 41)).andExpect(status().isCreated());

        assertThat(redis.expire(key, Duration.ofSeconds(3))).isTrue();
        assertThrottled(mvc.perform(holdRequest(2, "quota", 42)), 3);
        assertThat(redis.getExpire(key, TimeUnit.MILLISECONDS)).isBetween(1L, 3_000L);
        await().atMost(Duration.ofSeconds(6)).until(() -> Boolean.FALSE.equals(redis.hasKey(key)));
        mvc.perform(holdRequest(2, "quota", 42)).andExpect(status().isCreated());
        assertThat(redis.opsForValue().get(key)).isEqualTo("1");
        assertThat(redis.getExpire(key, TimeUnit.SECONDS)).isBetween(1L, 60L);
    }

    @Test
    void simulatorExercisesLocksWithoutConsumingHttpHoldQuota() throws Exception {
        redis.opsForValue().set("ratelimit:holds:sim-user-1", "10", Duration.ofMinutes(1));
        redis.opsForValue().set("ratelimit:holds:sim-user-2", "10", Duration.ofMinutes(1));
        mvc.perform(post("/api/events/1/simulate").contentType(MediaType.APPLICATION_JSON)
                .content("{\"seatId\":1,\"concurrency\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeeded").value(1))
                .andExpect(jsonPath("$.conflicts").value(1))
                .andExpect(jsonPath("$.rateLimited").value(0));
        assertThat(redis.opsForValue().get("ratelimit:holds:sim-user-1")).isEqualTo("10");
        assertThat(redis.opsForValue().get("ratelimit:holds:sim-user-2")).isEqualTo("10");
    }

    @Test
    void streamReturnsProblemDetailForAnUnknownEvent() throws Exception {
        mvc.perform(get("/api/events/999/stream").accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://seatlock.dev/errors/not-found"));
    }

    private MvcResult openStream(long eventId) throws Exception {
        MvcResult stream = mvc.perform(get("/api/events/{id}/stream", eventId).accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andReturn();
        streams.add(stream);
        assertThat(wire(stream)).contains(":connected\n\n");
        return stream;
    }

    private void assertNoUpdates(MvcResult stream) {
        await().during(Duration.ofMillis(250)).atMost(Duration.ofSeconds(2)).until(() -> frames(stream).isEmpty());
    }

    private JsonNode assertBoth(MvcResult first, MvcResult second, int index, String reason, String status,
                                List<Long> seatIds) throws Exception {
        JsonNode update = awaitUpdate(first, index);
        assertThat(awaitUpdate(second, index)).isEqualTo(update);
        assertUpdate(update, 1, reason, status, seatIds);
        return update;
    }

    private JsonNode awaitUpdate(MvcResult stream, int index) throws Exception {
        await().atMost(Duration.ofSeconds(8)).until(() -> frames(stream).size() > index);
        assertThat(wire(stream)).contains("event:seat_updated");
        return json.readTree(frames(stream).get(index));
    }

    private void assertUpdate(JsonNode update, long eventId, String reason, String status, List<Long> seatIds) {
        assertThat(update.size()).isEqualTo(4);
        assertThat(update.get("eventId").asLong()).isEqualTo(eventId);
        assertThat(update.get("reason").asText()).isEqualTo(reason);
        assertThat(Instant.parse(update.get("timestamp").asText())).isBeforeOrEqualTo(Instant.now());
        JsonNode seats = update.get("seats");
        assertThat(seats.size()).isEqualTo(seatIds.size());
        for (int i = 0; i < seatIds.size(); i++) {
            JsonNode seat = seats.get(i);
            assertThat(seat.size()).isEqualTo(4);
            assertThat(seat.get("id").asLong()).isEqualTo(seatIds.get(i));
            assertThat(seat.get("status").asText()).isEqualTo(status);
            if (!status.equals("HELD")) {
                assertThat(seat.get("holdId").isNull()).isTrue();
                assertThat(seat.get("holdExpiresAt").isNull()).isTrue();
            }
        }
    }

    private MockHttpServletRequestBuilder holdRequest(long eventId, String userId, long... seats) throws Exception {
        return post("/api/events/{id}/holds", eventId).contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                .content(json.writeValueAsString(Map.of("userId", userId, "seatIds", seats)));
    }

    private void assertThrottled(ResultActions result, long maximumRetry) throws Exception {
        JsonNode problem = body(result.andExpect(status().isTooManyRequests())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, "Retry-After"))
                .andExpect(jsonPath("$.type").value("https://seatlock.dev/errors/rate-limit-exceeded"))
                .andExpect(jsonPath("$.status").value(429)));
        assertThat(problem.size()).isEqualTo(5);
        String retryAfter = result.andReturn().getResponse().getHeader(HttpHeaders.RETRY_AFTER);
        assertThat(Long.parseLong(retryAfter)).isBetween(1L, maximumRetry);
    }

    private void notifyAsync(MvcResult stream, AsyncCallback callback) throws IOException {
        var async = (MockAsyncContext) stream.getRequest().getAsyncContext();
        var event = new AsyncEvent(async, stream.getRequest(), stream.getResponse(), new IOException("client disconnected"));
        for (AsyncListener listener : List.copyOf(async.getListeners())) {
            callback.run(listener, event);
        }
        streams.remove(stream);
    }

    private List<String> frames(MvcResult stream) {
        return wire(stream).lines().filter(line -> line.startsWith("data:")).map(line -> line.substring(5)).toList();
    }

    private String wire(MvcResult stream) {
        return new String(stream.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    @FunctionalInterface
    private interface AsyncCallback {
        void run(AsyncListener listener, AsyncEvent event) throws IOException;
    }
}
