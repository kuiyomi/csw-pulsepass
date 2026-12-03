package br.pucrs.pulsepass.inventory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@ActiveProfiles("catalog")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SalesOpeningIntegrationTest {
  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Container
  static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
    registry.add("spring.data.redis.host", REDIS::getHost);
    registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    registry.add("outbox.delay-ms", () -> "60000");
    registry.add("inventory.sweep-ms", () -> "60000");
  }

  @Autowired private JdbcTemplate db;
  @Autowired private TestRestTemplate rest;
  @MockBean private JwtDecoder jwtDecoder;

  private HttpHeaders authHeaders(UUID userId, String role) {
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
    return headers;
  }

  @Test
  void reservationReturns409BeforeOpeningAnd201AfterWithoutJob() {
    UUID organizer = UUID.randomUUID();
    UUID cliente = UUID.randomUUID();
    Instant future = Instant.now().plusSeconds(3600);

    // Create event with vendasAbremEm in the future
    var created =
        rest.exchange(
            "/events",
            HttpMethod.POST,
            new HttpEntity<>(
                Map.of(
                    "nome",
                    "Show Futuro",
                    "descricao",
                    "Abertura programada",
                    "dataHora",
                    Instant.now().plusSeconds(86400).toString(),
                    "local",
                    "Arena",
                    "vendasAbremEm",
                    future.toString()),
                authHeaders(organizer, "ORGANIZADOR")),
            JsonNode.class);
    assertEquals(HttpStatus.CREATED, created.getStatusCode());
    UUID eventId = UUID.fromString(created.getBody().get("id").asText());

    // Add sector + publish
    var sector =
        rest.exchange(
            "/events/" + eventId + "/sectors",
            HttpMethod.POST,
            new HttpEntity<>(
                Map.of(
                    "nome",
                    "Pista",
                    "preco",
                    5000,
                    "fileiras",
                    1,
                    "assentosPorFileira",
                    2,
                    "acessivel",
                    false),
                authHeaders(organizer, "ORGANIZADOR")),
            JsonNode.class);
    assertEquals(HttpStatus.CREATED, sector.getStatusCode());

    var published =
        rest.exchange(
            "/events/" + eventId + "/publish",
            HttpMethod.POST,
            new HttpEntity<>(authHeaders(organizer, "ORGANIZADOR")),
            JsonNode.class);
    assertEquals(HttpStatus.OK, published.getStatusCode());

    // Catalog shows EM_BREVE
    var catalogBefore = rest.getForEntity("/events?q=Show+Futuro", JsonNode.class);
    assertEquals(HttpStatus.OK, catalogBefore.getStatusCode());
    assertEquals(
        "EM_BREVE", catalogBefore.getBody().get("itens").get(0).get("disponibilidade").asText());

    UUID seatId =
        db.queryForObject(
            "SELECT s.id FROM seat s JOIN sector sec ON sec.id = s.sector_id WHERE sec.event_id = ? LIMIT 1",
            UUID.class,
            eventId);

    // Reservation before opening -> 409 VENDAS_NAO_ABERTAS
    var reserveBefore =
        rest.exchange(
            "/reservations",
            HttpMethod.POST,
            new HttpEntity<>(
                Map.of(
                    "reservationId",
                    UUID.randomUUID(),
                    "eventoId",
                    eventId,
                    "usuarioId",
                    cliente,
                    "assentoIds",
                    List.of(seatId)),
                authHeaders(cliente, "CLIENTE")),
            JsonNode.class);
    assertEquals(HttpStatus.CONFLICT, reserveBefore.getStatusCode());
    assertEquals("VENDAS_NAO_ABERTAS", reserveBefore.getBody().get("tipo").asText());

    // Simulate time passing past sales_open_at (no job needed!)
    db.update(
        "UPDATE venue_event SET sales_open_at = ? WHERE id = ?",
        Timestamp.from(Instant.now().minusSeconds(5)),
        eventId);

    // Reservation after opening -> 201
    var reserveAfter =
        rest.exchange(
            "/reservations",
            HttpMethod.POST,
            new HttpEntity<>(
                Map.of(
                    "reservationId",
                    UUID.randomUUID(),
                    "eventoId",
                    eventId,
                    "usuarioId",
                    cliente,
                    "assentoIds",
                    List.of(seatId)),
                authHeaders(cliente, "CLIENTE")),
            JsonNode.class);
    assertEquals(HttpStatus.CREATED, reserveAfter.getStatusCode());
  }
}
