package br.pucrs.pulsepass.ticket;

import static org.junit.jupiter.api.Assertions.*;

import br.pucrs.pulsepass.ticket.application.TicketEmailWorker;
import br.pucrs.pulsepass.ticket.application.TicketPdfWorker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TicketEmailIntegrationTest {
  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Container
  static final KafkaContainer KAFKA =
      new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));

  @Container
  static final GenericContainer<?> MAILHOG =
      new GenericContainer<>(DockerImageName.parse("mailhog/mailhog:v1.0.1"))
          .withExposedPorts(1025, 8025)
          .waitingFor(Wait.forHttp("/api/v2/messages").forPort(8025).forStatusCode(200));

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
    registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    registry.add("spring.mail.host", MAILHOG::getHost);
    registry.add("spring.mail.port", () -> MAILHOG.getMappedPort(1025));
    registry.add("ticket.signing-secret", () -> "integration-test-secret-key-2026");
    registry.add("outbox.delay-ms", () -> "50");
    registry.add("ticket.pdf.delay-ms", () -> "60000");
    registry.add("ticket.email.delay-ms", () -> "60000");
  }

  @Autowired private KafkaTemplate<String, String> kafka;
  @Autowired private JdbcTemplate db;
  @Autowired private PlatformTransactionManager txManager;
  @Autowired private TicketPdfWorker pdfWorker;
  @Autowired private TicketEmailWorker emailWorker;
  @Autowired private ObjectMapper json;

  @MockBean private JwtDecoder jwtDecoder;

  @Test
  void orderPaidWaitsForPdfAndSendsEmailWithPdfAttachmentsToMailHog() throws Exception {
    UUID eventId = UUID.randomUUID();
    UUID pedidoId = UUID.randomUUID();
    UUID usuarioId = UUID.randomUUID();
    UUID eventoId = UUID.randomUUID();
    UUID assentoId1 = UUID.randomUUID();
    UUID assentoId2 = UUID.randomUUID();
    String recipient = "cliente-" + pedidoId.toString().substring(0, 6) + "@pulsepass.test";

    String envelope =
        json.writeValueAsString(
            Map.of(
                "eventId", eventId.toString(),
                "eventType", "order.paid",
                "occurredAt", Instant.now().toString(),
                "aggregateId", pedidoId.toString(),
                "version", 2,
                "payload",
                    Map.of(
                        "pedidoId",
                        pedidoId.toString(),
                        "usuarioId",
                        usuarioId.toString(),
                        "eventoId",
                        eventoId.toString(),
                        "eventoNome",
                        "Festival PulsePass",
                        "dataHora",
                        "2026-12-20T21:00:00Z",
                        "local",
                        "Arena Beira-Rio",
                        "titularEmail",
                        recipient,
                        "itens",
                        List.of(
                            Map.of(
                                "assentoId",
                                assentoId1.toString(),
                                "setorNome",
                                "Pista VIP",
                                "fileira",
                                "A",
                                "numero",
                                10,
                                "preco",
                                25000),
                            Map.of(
                                "assentoId",
                                assentoId2.toString(),
                                "setorNome",
                                "Pista VIP",
                                "fileira",
                                "A",
                                "numero",
                                11,
                                "preco",
                                25000)),
                        "total",
                        50000,
                        "pagoEm",
                        Instant.now().toString())));

    kafka.send("order.paid", pedidoId.toString(), envelope).get();

    awaitCondition(
        () ->
            Integer.valueOf(1)
                .equals(
                    db.queryForObject(
                        "SELECT count(*) FROM notificacao WHERE pedido_id = ?",
                        Integer.class,
                        pedidoId)),
        Duration.ofSeconds(15));

    // Sem PDF gerado, o worker não deve enviar nem incrementar tentativas
    assertEquals(0, emailWorker.processPending());
    var beforePdf =
        db.queryForMap("SELECT status, tentativas FROM notificacao WHERE pedido_id = ?", pedidoId);
    assertEquals("PENDENTE", beforePdf.get("status"));
    assertEquals(0, ((Number) beforePdf.get("tentativas")).intValue());

    // Gera os PDFs e então envia o e-mail
    assertEquals(2, pdfWorker.processPending());
    assertEquals(1, emailWorker.processPending());

    var afterEmail =
        db.queryForMap(
            "SELECT status, tentativas, enviada_em, erro FROM notificacao WHERE pedido_id = ?",
            pedidoId);
    assertEquals("ENVIADA", afterEmail.get("status"));
    assertEquals(0, ((Number) afterEmail.get("tentativas")).intValue());
    assertNotNull(afterEmail.get("enviada_em"));
    assertNull(afterEmail.get("erro"));

    // Consulta a API do MailHog e valida assunto, destinatário e anexos PDF
    String mailhogUrl =
        "http://" + MAILHOG.getHost() + ":" + MAILHOG.getMappedPort(8025) + "/api/v2/messages";
    HttpResponse<String> response =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder(URI.create(mailhogUrl)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode());

    JsonNode root = json.readTree(response.body());
    JsonNode matched = null;
    for (JsonNode item : root.path("items")) {
      String to = item.path("Content").path("Headers").path("To").toString();
      if (to.contains(recipient)) {
        matched = item;
        break;
      }
    }
    assertNotNull(matched, "E-mail para " + recipient + " não encontrado no MailHog");
    assertEquals(
        TicketEmailWorker.EMAIL_SUBJECT,
        matched.path("Content").path("Headers").path("Subject").get(0).asText());

    List<UUID> ticketIds =
        db.queryForList(
            "SELECT id FROM ingresso WHERE pedido_id = ? ORDER BY id ASC", UUID.class, pedidoId);
    assertEquals(2, ticketIds.size());

    String rawMail = matched.path("Raw").path("Data").asText();
    assertTrue(rawMail.contains("application/pdf"), "E-mail deve conter anexo application/pdf");
    for (UUID ticketId : ticketIds) {
      String shortCode = ticketId.toString().substring(0, 8).toUpperCase();
      assertTrue(
          rawMail.contains("ingresso-" + shortCode + ".pdf"),
          "Anexo PDF esperado para ingresso " + shortCode);
    }
  }

  @Test
  void smtpFailureRetriesUpToFiveTimesWithoutDuplicatingTickets() throws Exception {
    UUID eventId = UUID.randomUUID();
    UUID pedidoId = UUID.randomUUID();
    UUID usuarioId = UUID.randomUUID();
    UUID eventoId = UUID.randomUUID();
    UUID assentoId = UUID.randomUUID();

    String envelope =
        json.writeValueAsString(
            Map.of(
                "eventId", eventId.toString(),
                "eventType", "order.paid",
                "occurredAt", Instant.now().toString(),
                "aggregateId", pedidoId.toString(),
                "version", 2,
                "payload",
                    Map.of(
                        "pedidoId",
                        pedidoId.toString(),
                        "usuarioId",
                        usuarioId.toString(),
                        "eventoId",
                        eventoId.toString(),
                        "eventoNome",
                        "Show Teste SMTP",
                        "dataHora",
                        "2026-12-21T20:00:00Z",
                        "local",
                        "Teatro Central",
                        "titularEmail",
                        "falha@pulsepass.test",
                        "itens",
                        List.of(
                            Map.of(
                                "assentoId",
                                assentoId.toString(),
                                "setorNome",
                                "Plateia",
                                "fileira",
                                "B",
                                "numero",
                                5,
                                "preco",
                                12000)),
                        "total",
                        12000,
                        "pagoEm",
                        Instant.now().toString())));

    kafka.send("order.paid", pedidoId.toString(), envelope).get();

    awaitCondition(
        () ->
            Integer.valueOf(1)
                .equals(
                    db.queryForObject(
                        "SELECT count(*) FROM ingresso WHERE pedido_id = ?",
                        Integer.class,
                        pedidoId)),
        Duration.ofSeconds(15));

    assertEquals(1, pdfWorker.processPending());

    JavaMailSenderImpl unreachableMailSender = new JavaMailSenderImpl();
    unreachableMailSender.setHost("127.0.0.1");
    unreachableMailSender.setPort(1); // Porta fechada para simular falha de SMTP

    TicketEmailWorker failingWorker =
        new TicketEmailWorker(db, txManager, unreachableMailSender, "no-reply@pulsepass.local");
    UUID notificationId =
        db.queryForObject("SELECT id FROM notificacao WHERE pedido_id = ?", UUID.class, pedidoId);

    for (int attempt = 1; attempt <= 4; attempt++) {
      assertFalse(failingWorker.processOne(notificationId));
      var row =
          db.queryForMap(
              "SELECT status, tentativas, erro FROM notificacao WHERE id = ?", notificationId);
      assertEquals("PENDENTE", row.get("status"));
      assertEquals(attempt, ((Number) row.get("tentativas")).intValue());
      assertNotNull(row.get("erro"));
    }

    // 5ª tentativa falha -> status passa a ERRO
    assertFalse(failingWorker.processOne(notificationId));
    var finalRow =
        db.queryForMap(
            "SELECT status, tentativas, erro FROM notificacao WHERE id = ?", notificationId);
    assertEquals("ERRO", finalRow.get("status"));
    assertEquals(5, ((Number) finalRow.get("tentativas")).intValue());
    assertNotNull(finalRow.get("erro"));

    // Não tenta mais após 5 falhas
    assertFalse(failingWorker.processOne(notificationId));
    // Ingresso nunca foi duplicado nem desfeito
    assertEquals(
        1,
        db.queryForObject(
            "SELECT count(*) FROM ingresso WHERE pedido_id = ?", Integer.class, pedidoId));
  }

  private static void awaitCondition(java.util.function.BooleanSupplier check, Duration timeout)
      throws InterruptedException {
    long deadline = System.nanoTime() + timeout.toNanos();
    while (System.nanoTime() < deadline) {
      if (check.getAsBoolean()) {
        return;
      }
      Thread.sleep(100);
    }
    fail("Condição não satisfeita dentro de " + timeout);
  }
}
