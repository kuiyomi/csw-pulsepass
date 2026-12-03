package br.pucrs.pulsepass.analytics;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import br.pucrs.pulsepass.analytics.application.AnalyticsService;
import br.pucrs.pulsepass.analytics.application.InventoryClient;
import br.pucrs.pulsepass.messaging.DomainEvents;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AnalyticsIntegrationTest {
  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Container
  static final KafkaContainer KAFKA =
      new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
    registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    registry.add("analytics.window-flush-delay-ms", () -> "600000");
  }

  @Autowired private KafkaTemplate<String, String> kafka;
  @Autowired private JdbcTemplate db;
  @Autowired private TestRestTemplate rest;
  @Autowired private ObjectMapper json;
  @Autowired private AnalyticsService analyticsService;
  @Autowired private DomainEvents domainEvents;

  @MockBean private JwtDecoder jwtDecoder;
  @MockBean private InventoryClient inventoryClient;

  private String tokenFor(String role) {
    String token = "tok-" + role + "-" + UUID.randomUUID();
    Jwt jwt =
        Jwt.withTokenValue(token)
            .header("alg", "none")
            .subject(UUID.randomUUID().toString())
            .claim("realm_access", Map.of("roles", List.of(role)))
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(300))
            .build();
    when(jwtDecoder.decode(token)).thenReturn(jwt);
    return token;
  }

  @Test
  void consumesKafkaEventsIdempotentlyAggregatesAndServesApis() throws Exception {
    UUID eventId = UUID.randomUUID();
    UUID sessionId = UUID.randomUUID();
    Instant twoMinutesAgo =
        Instant.now().minus(2, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MINUTES).plusSeconds(15);

    // 1. Public telemetry ingestion
    var telemetryBody =
        List.of(
            Map.of(
                "sessionId",
                sessionId,
                "type",
                "EVENT_VIEW",
                "eventoId",
                eventId,
                "ts",
                twoMinutesAgo.toString()),
            Map.of(
                "sessionId",
                sessionId,
                "type",
                "EVENT_VIEW",
                "eventoId",
                eventId,
                "ts",
                twoMinutesAgo.plusSeconds(10).toString()));
    ResponseEntity<Void> telemetryRes = rest.postForEntity("/telemetry", telemetryBody, Void.class);
    assertEquals(HttpStatus.ACCEPTED, telemetryRes.getStatusCode());

    // Reject > 50 telemetry events
    List<Map<String, Object>> oversized = new ArrayList<>();
    for (int i = 0; i < 51; i++) {
      oversized.add(
          Map.of("sessionId", sessionId, "type", "PAGE_VIEW", "ts", twoMinutesAgo.toString()));
    }
    ResponseEntity<String> oversizedRes = rest.postForEntity("/telemetry", oversized, String.class);
    assertEquals(HttpStatus.BAD_REQUEST, oversizedRes.getStatusCode());

    // 2. Duplicate order.paid delivered 3 times with same eventId
    UUID duplicateEventId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    String orderPaidMsg =
        json.writeValueAsString(
            Map.of(
                "eventId",
                duplicateEventId,
                "eventType",
                "order.paid",
                "occurredAt",
                twoMinutesAgo.toString(),
                "aggregateId",
                orderId,
                "version",
                2,
                "payload",
                Map.of(
                    "pedidoId",
                    orderId,
                    "usuarioId",
                    UUID.randomUUID(),
                    "eventoId",
                    eventId,
                    "total",
                    15000L,
                    "pagoEm",
                    twoMinutesAgo.toString())));
    for (int i = 0; i < 3; i++) {
      kafka.send("order.paid", orderId.toString(), orderPaidMsg).get();
    }

    // 3. order.created, order.expired, seats-reserved (4), seats-released (1)
    kafka
        .send(
            "order.created",
            orderId.toString(),
            json.writeValueAsString(
                Map.of(
                    "eventId",
                    UUID.randomUUID(),
                    "eventType",
                    "order.created",
                    "occurredAt",
                    twoMinutesAgo.toString(),
                    "aggregateId",
                    orderId,
                    "version",
                    1,
                    "payload",
                    Map.of(
                        "pedidoId",
                        orderId,
                        "usuarioId",
                        UUID.randomUUID(),
                        "eventoId",
                        eventId,
                        "total",
                        15000L))))
        .get();

    kafka
        .send(
            "order.expired",
            orderId.toString(),
            json.writeValueAsString(
                Map.of(
                    "eventId",
                    UUID.randomUUID(),
                    "eventType",
                    "order.expired",
                    "occurredAt",
                    twoMinutesAgo.toString(),
                    "aggregateId",
                    orderId,
                    "version",
                    1,
                    "payload",
                    Map.of(
                        "pedidoId", orderId,
                        "usuarioId", UUID.randomUUID(),
                        "eventoId", eventId))))
        .get();

    UUID reservaId = UUID.randomUUID();
    kafka
        .send(
            "inventory.seats-reserved",
            reservaId.toString(),
            json.writeValueAsString(
                Map.of(
                    "eventId",
                    UUID.randomUUID(),
                    "eventType",
                    "inventory.seats-reserved",
                    "occurredAt",
                    twoMinutesAgo.toString(),
                    "aggregateId",
                    reservaId,
                    "version",
                    1,
                    "payload",
                    Map.of(
                        "reservaId",
                        reservaId,
                        "pedidoId",
                        orderId,
                        "eventoId",
                        eventId,
                        "usuarioId",
                        UUID.randomUUID(),
                        "assentos",
                        List.of(
                            Map.of("assentoId", UUID.randomUUID()),
                            Map.of("assentoId", UUID.randomUUID()),
                            Map.of("assentoId", UUID.randomUUID()),
                            Map.of("assentoId", UUID.randomUUID())),
                        "expiraEm",
                        twoMinutesAgo.plusSeconds(600).toString()))))
        .get();

    kafka
        .send(
            "inventory.seats-released",
            reservaId.toString(),
            json.writeValueAsString(
                Map.of(
                    "eventId",
                    UUID.randomUUID(),
                    "eventType",
                    "inventory.seats-released",
                    "occurredAt",
                    twoMinutesAgo.toString(),
                    "aggregateId",
                    reservaId,
                    "version",
                    1,
                    "payload",
                    Map.of(
                        "reservaId",
                        reservaId,
                        "eventoId",
                        eventId,
                        "assentoIds",
                        List.of(UUID.randomUUID()),
                        "motivo",
                        "CANCELAMENTO"))))
        .get();

    // Wait until all 6 metric types are persisted
    long deadline = System.currentTimeMillis() + 15000;
    Integer count = 0;
    while (System.currentTimeMillis() < deadline) {
      count =
          db.queryForObject(
              "SELECT count(*) FROM metrica_agregada WHERE evento_id = ?", Integer.class, eventId);
      if (count != null && count >= 6) {
        break;
      }
      Thread.sleep(200);
    }
    assertEquals(6, count);

    // 4. Flush closed windows and verify analytics.metrics published to Kafka
    int published = analyticsService.flushClosedWindows(Instant.now());
    assertTrue(published >= 1);
    assertEquals(0, analyticsService.flushClosedWindows(Instant.now()));
    domainEvents.relay();

    try (var consumer =
        new KafkaConsumer<String, String>(
            Map.of(
                "bootstrap.servers", KAFKA.getBootstrapServers(),
                "group.id", "test-metrics-" + UUID.randomUUID(),
                "auto.offset.reset", "earliest",
                "key.deserializer", StringDeserializer.class.getName(),
                "value.deserializer", StringDeserializer.class.getName()))) {
      consumer.subscribe(List.of("analytics.metrics"));
      var records = consumer.poll(Duration.ofSeconds(5));
      assertFalse(records.isEmpty());
      JsonNode publishedEnvelope = json.readTree(records.iterator().next().value());
      assertEquals("analytics.metrics", publishedEnvelope.get("eventType").asText());
      assertEquals(eventId.toString(), publishedEnvelope.get("payload").get("eventoId").asText());
    }

    // 5. Query GET /events/{id}/summary with role checks
    String ownerToken = tokenFor("ORGANIZADOR");
    String otherOrgToken = tokenFor("ORGANIZADOR");
    String adminToken = tokenFor("ADMIN");
    String clientToken = tokenFor("CLIENTE");
    String operatorToken = tokenFor("OPERADOR");

    when(inventoryClient.isOrganizerOwner(eq(eventId), eq(ownerToken))).thenReturn(true);
    when(inventoryClient.isOrganizerOwner(eq(eventId), eq(otherOrgToken))).thenReturn(false);
    when(inventoryClient.getEventCapacity(any())).thenReturn(100L);

    HttpHeaders ownerHeaders = new HttpHeaders();
    ownerHeaders.setBearerAuth(ownerToken);
    ResponseEntity<JsonNode> summaryRes =
        rest.exchange(
            "/events/" + eventId + "/summary?minutes=60",
            HttpMethod.GET,
            new HttpEntity<>(ownerHeaders),
            JsonNode.class);
    assertEquals(HttpStatus.OK, summaryRes.getStatusCode());
    JsonNode summary = summaryRes.getBody();
    assertNotNull(summary);
    assertEquals(1L, summary.get("vendidos").asLong());
    assertEquals(15000L, summary.get("receitaCentavos").asLong());
    assertEquals(2L, summary.get("visualizacoes").asLong());
    assertEquals(0.5, summary.get("conversao").asDouble());
    assertEquals(3.0, summary.get("ocupacaoPct").asDouble());

    // Non-owner organizer -> 403
    HttpHeaders otherHeaders = new HttpHeaders();
    otherHeaders.setBearerAuth(otherOrgToken);
    ResponseEntity<String> forbiddenOrg =
        rest.exchange(
            "/events/" + eventId + "/summary",
            HttpMethod.GET,
            new HttpEntity<>(otherHeaders),
            String.class);
    assertEquals(HttpStatus.FORBIDDEN, forbiddenOrg.getStatusCode());

    // Admin -> 200
    HttpHeaders adminHeaders = new HttpHeaders();
    adminHeaders.setBearerAuth(adminToken);
    ResponseEntity<JsonNode> adminSummary =
        rest.exchange(
            "/events/" + eventId + "/summary",
            HttpMethod.GET,
            new HttpEntity<>(adminHeaders),
            JsonNode.class);
    assertEquals(HttpStatus.OK, adminSummary.getStatusCode());

    // Client -> 403 on summary & overview
    HttpHeaders clientHeaders = new HttpHeaders();
    clientHeaders.setBearerAuth(clientToken);
    assertEquals(
        HttpStatus.FORBIDDEN,
        rest.exchange(
                "/events/" + eventId + "/summary",
                HttpMethod.GET,
                new HttpEntity<>(clientHeaders),
                String.class)
            .getStatusCode());
    assertEquals(
        HttpStatus.FORBIDDEN,
        rest.exchange("/overview", HttpMethod.GET, new HttpEntity<>(clientHeaders), String.class)
            .getStatusCode());

    // Operator -> 200 on overview
    HttpHeaders opHeaders = new HttpHeaders();
    opHeaders.setBearerAuth(operatorToken);
    ResponseEntity<JsonNode> overviewRes =
        rest.exchange("/overview", HttpMethod.GET, new HttpEntity<>(opHeaders), JsonNode.class);
    assertEquals(HttpStatus.OK, overviewRes.getStatusCode());
    assertEquals(1L, overviewRes.getBody().get("pedidosPagos").asLong());
    assertEquals(15000L, overviewRes.getBody().get("receitaCentavos").asLong());
  }
}
