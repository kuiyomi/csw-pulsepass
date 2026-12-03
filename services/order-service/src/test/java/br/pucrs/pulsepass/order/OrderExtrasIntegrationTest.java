package br.pucrs.pulsepass.order;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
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
class OrderExtrasIntegrationTest {
  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Container
  static final KafkaContainer KAFKA =
      new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));

  static final List<String> INVENTORY_DELETES = new CopyOnWriteArrayList<>();
  static final HttpServer INVENTORY_STUB = startInventoryStub();

  private static HttpServer startInventoryStub() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
      server.createContext(
          "/reservations/",
          exchange -> {
            if ("DELETE".equals(exchange.getRequestMethod())) {
              INVENTORY_DELETES.add(exchange.getRequestURI().getPath());
              exchange.sendResponseHeaders(204, -1);
            } else {
              exchange.sendResponseHeaders(405, -1);
            }
            exchange.close();
          });
      server.start();
      return server;
    } catch (IOException ex) {
      throw new IllegalStateException(ex);
    }
  }

  @AfterAll
  static void stopStub() {
    INVENTORY_STUB.stop(0);
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
    registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    registry.add(
        "inventory.url", () -> "http://localhost:" + INVENTORY_STUB.getAddress().getPort());
    registry.add("outbox.delay-ms", () -> "60000");
  }

  @Autowired private JdbcTemplate db;
  @Autowired private TestRestTemplate rest;
  @MockBean private JwtDecoder jwtDecoder;

  private HttpHeaders authHeaders(UUID userId, String role, UUID idempotencyKey) {
    String token = userId + "-" + role;
    Jwt jwt =
        Jwt.withTokenValue(token)
            .header("alg", "RS256")
            .subject(userId.toString())
            .claim("realm_access", Map.of("roles", List.of(role)))
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(3600))
            .build();
    when(jwtDecoder.decode(token)).thenReturn(jwt);
    var headers = new HttpHeaders();
    headers.setBearerAuth(token);
    if (idempotencyKey != null) {
      headers.set("Idempotency-Key", idempotencyKey.toString());
    }
    return headers;
  }

  private UUID insertOrder(
      UUID userId, UUID eventId, String eventName, String status, long total, int seats) {
    UUID id = UUID.randomUUID();
    StringBuilder itemsJson = new StringBuilder("[");
    for (int i = 0; i < seats; i++) {
      if (i > 0) itemsJson.append(",");
      itemsJson
          .append("{\"assentoId\":\"")
          .append(UUID.randomUUID())
          .append("\",\"setorNome\":\"Pista\",\"preco\":1000}");
    }
    itemsJson.append("]");
    db.update(
        """
        INSERT INTO purchase_order(id,user_id,event_id,event_name,status,items,subtotal,fee,total,expires_at,created_at)
        VALUES(?,?,?,?,?,?::jsonb,?,?,?,?,?)
        """,
        id,
        userId,
        eventId,
        eventName,
        status,
        itemsJson.toString(),
        total,
        0,
        total,
        Timestamp.from(Instant.now().plusSeconds(600)),
        Timestamp.from(Instant.now()));
    return id;
  }

  @Test
  void cancelReservadoIsIdempotentAndPaidReturns409() {
    UUID user = UUID.randomUUID();
    UUID event = UUID.randomUUID();
    UUID reservadoId = insertOrder(user, event, "Rock Show", "RESERVADO", 2200L, 2);
    UUID pagoId = insertOrder(user, event, "Rock Show", "PAGO", 1100L, 1);

    UUID key1 = UUID.randomUUID();
    var resp1 =
        rest.exchange(
            "/orders/" + reservadoId + "/cancel",
            HttpMethod.POST,
            new HttpEntity<>(authHeaders(user, "CLIENTE", key1)),
            JsonNode.class);
    assertEquals(HttpStatus.OK, resp1.getStatusCode());
    assertEquals("EXPIRADO", resp1.getBody().get("status").asText());
    assertEquals("CANCELADO_PELO_CLIENTE", resp1.getBody().get("motivo").asText());
    assertTrue(INVENTORY_DELETES.contains("/reservations/" + reservadoId));

    Integer outboxCount =
        db.queryForObject(
            "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = 'order.expired'",
            Integer.class,
            reservadoId);
    assertEquals(1, outboxCount);
    String outboxPayload =
        db.queryForObject(
            "SELECT envelope::text FROM outbox_event WHERE aggregate_id = ? AND event_type = 'order.expired'",
            String.class,
            reservadoId);
    assertTrue(outboxPayload.contains("CANCELADO_PELO_CLIENTE"));

    // Repeated cancel with same key and with new key -> 200 idempotent, still 1 outbox event
    var replay =
        rest.exchange(
            "/orders/" + reservadoId + "/cancel",
            HttpMethod.POST,
            new HttpEntity<>(authHeaders(user, "CLIENTE", key1)),
            JsonNode.class);
    assertEquals(HttpStatus.OK, replay.getStatusCode());
    assertEquals("EXPIRADO", replay.getBody().get("status").asText());

    var repeatNewKey =
        rest.exchange(
            "/orders/" + reservadoId + "/cancel",
            HttpMethod.POST,
            new HttpEntity<>(authHeaders(user, "CLIENTE", UUID.randomUUID())),
            JsonNode.class);
    assertEquals(HttpStatus.OK, repeatNewKey.getStatusCode());
    assertEquals("EXPIRADO", repeatNewKey.getBody().get("status").asText());
    assertEquals(
        1,
        db.queryForObject(
            "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = 'order.expired'",
            Integer.class,
            reservadoId));

    // Cancel PAGO -> 409
    var paidResp =
        rest.exchange(
            "/orders/" + pagoId + "/cancel",
            HttpMethod.POST,
            new HttpEntity<>(authHeaders(user, "CLIENTE", UUID.randomUUID())),
            JsonNode.class);
    assertEquals(HttpStatus.CONFLICT, paidResp.getStatusCode());
  }

  @Test
  void orderHistoryShowsOnlyOwnerForClienteAndAllowsUsuarioIdFilterForAdmin() {
    UUID owner = UUID.randomUUID();
    UUID other = UUID.randomUUID();
    UUID admin = UUID.randomUUID();
    UUID event = UUID.randomUUID();

    UUID ownerOrder = insertOrder(owner, event, "Festival A", "PAGO", 3300L, 3);
    insertOrder(owner, event, "Festival B", "EXPIRADO", 1100L, 1);
    UUID otherOrder = insertOrder(other, event, "Festival C", "PAGO", 2200L, 2);

    // CLIENTE sees only their own orders (even if usuarioId=other is passed)
    var clienteResp =
        rest.exchange(
            "/orders?page=0&size=20&status=PAGO&usuarioId=" + other,
            HttpMethod.GET,
            new HttpEntity<>(authHeaders(owner, "CLIENTE", null)),
            JsonNode.class);
    assertEquals(HttpStatus.OK, clienteResp.getStatusCode());
    assertEquals(1, clienteResp.getBody().get("total").asInt());
    var item = clienteResp.getBody().get("itens").get(0);
    assertEquals(ownerOrder.toString(), item.get("id").asText());
    assertEquals("Festival A", item.get("eventoNome").asText());
    assertEquals("PAGO", item.get("status").asText());
    assertEquals(3300L, item.get("total").asLong());
    assertNotNull(item.get("criadoEm"));
    assertEquals(3, item.get("qtdIngressos").asInt());

    // ADMIN can filter by usuarioId=other
    var adminResp =
        rest.exchange(
            "/orders?page=0&size=20&usuarioId=" + other,
            HttpMethod.GET,
            new HttpEntity<>(authHeaders(admin, "ADMIN", null)),
            JsonNode.class);
    assertEquals(HttpStatus.OK, adminResp.getStatusCode());
    assertEquals(1, adminResp.getBody().get("total").asInt());
    assertEquals(otherOrder.toString(), adminResp.getBody().get("itens").get(0).get("id").asText());
  }
}
