package br.pucrs.pulsepass.iamadmin;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

import br.pucrs.pulsepass.iamadmin.adapter.RealmAdmin;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuditIntegrationTest {
  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
    registry.add("outbox.delay-ms", () -> "60000");
  }

  @Autowired private TestRestTemplate rest;
  @MockBean private JwtDecoder jwtDecoder;
  @MockBean private RealmAdmin realmAdmin;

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
  void auditRequiresAdminAndSupportsFilters() {
    UUID cliente1 = UUID.randomUUID();
    UUID cliente2 = UUID.randomUUID();
    UUID admin1 = UUID.randomUUID();
    UUID admin2 = UUID.randomUUID();

    // Two organizer requests
    var req1 =
        rest.exchange(
            "/organizer-requests",
            HttpMethod.POST,
            new HttpEntity<>(
                Map.of(
                    "nomeFantasia",
                    "Produtora Um",
                    "documento",
                    "12345678901",
                    "justificativa",
                    "Eventos"),
                authHeaders(cliente1, "CLIENTE")),
            JsonNode.class);
    assertEquals(HttpStatus.CREATED, req1.getStatusCode());
    String id1 = req1.getBody().get("id").asText();

    var req2 =
        rest.exchange(
            "/organizer-requests",
            HttpMethod.POST,
            new HttpEntity<>(
                Map.of(
                    "nomeFantasia",
                    "Produtora Dois",
                    "documento",
                    "98765432100",
                    "justificativa",
                    "Festivais"),
                authHeaders(cliente2, "CLIENTE")),
            JsonNode.class);
    assertEquals(HttpStatus.CREATED, req2.getStatusCode());
    String id2 = req2.getBody().get("id").asText();

    // Approve req1 by admin1, reject req2 by admin2
    assertEquals(
        HttpStatus.OK,
        rest.exchange(
                "/organizer-requests/" + id1 + "/approve",
                HttpMethod.POST,
                new HttpEntity<>(authHeaders(admin1, "ADMIN")),
                JsonNode.class)
            .getStatusCode());
    assertEquals(
        HttpStatus.OK,
        rest.exchange(
                "/organizer-requests/" + id2 + "/reject",
                HttpMethod.POST,
                new HttpEntity<>(
                    Map.of("motivo", "Documentação incompleta"), authHeaders(admin2, "ADMIN")),
                JsonNode.class)
            .getStatusCode());

    // CLIENTE receives 403
    var forbidden =
        rest.exchange(
            "/audit",
            HttpMethod.GET,
            new HttpEntity<>(authHeaders(cliente1, "CLIENTE")),
            JsonNode.class);
    assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());

    // ADMIN queries with filters ator, acao, de, ate, page
    Instant de = Instant.now().minusSeconds(60);
    Instant ate = Instant.now().plusSeconds(60);
    var adminResp =
        rest.exchange(
            "/audit?ator=" + admin1 + "&acao=APROVADA&de=" + de + "&ate=" + ate + "&page=0",
            HttpMethod.GET,
            new HttpEntity<>(authHeaders(admin1, "ADMIN")),
            JsonNode.class);
    assertEquals(HttpStatus.OK, adminResp.getStatusCode());
    assertEquals(1, adminResp.getBody().get("total").asInt());
    var item = adminResp.getBody().get("itens").get(0);
    assertEquals(admin1.toString(), item.get("ator").asText());
    assertEquals("APROVADA", item.get("acao").asText());
    assertEquals(id1, item.get("alvo").asText());
    assertNotNull(item.get("instante"));
  }
}
