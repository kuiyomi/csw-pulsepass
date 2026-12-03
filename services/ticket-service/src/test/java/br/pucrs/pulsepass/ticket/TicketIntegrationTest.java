package br.pucrs.pulsepass.ticket;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

import br.pucrs.pulsepass.ticket.adapter.out.OpenPdfTicketGenerator;
import br.pucrs.pulsepass.ticket.application.TicketPdfGenerator;
import br.pucrs.pulsepass.ticket.application.TicketPdfWorker;
import br.pucrs.pulsepass.ticket.domain.Ticket;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import java.awt.image.BufferedImage;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PRStream;
import org.openpdf.text.pdf.PdfName;
import org.openpdf.text.pdf.PdfObject;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TicketIntegrationTest {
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
    registry.add("ticket.signing-secret", () -> "integration-test-secret-key-2026");
    registry.add("outbox.delay-ms", () -> "50");
    registry.add("ticket.pdf.delay-ms", () -> "60000");
    registry.add("ticket.email.delay-ms", () -> "60000");
  }

  @Autowired private KafkaTemplate<String, String> kafka;

  @Autowired private JdbcTemplate db;

  @Autowired private PlatformTransactionManager txManager;

  @Autowired private TicketPdfWorker pdfWorker;

  @Autowired private TestRestTemplate rest;

  @Autowired private ObjectMapper json;

  @MockBean private JwtDecoder jwtDecoder;

  private void mockJwt(String tokenValue, UUID userId, String role) {
    var jwt =
        Jwt.withTokenValue(tokenValue)
            .header("alg", "RS256")
            .subject(userId.toString())
            .claim("realm_access", Map.of("roles", List.of(role)))
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(3600))
            .build();
    when(jwtDecoder.decode(tokenValue)).thenReturn(jwt);
  }

  @Test
  void orderPaidDeliveredThreeTimesGeneratesOneTicketPerSeatAndConcurrentValidationAllowsOnlyOne()
      throws Exception {
    UUID eventId = UUID.randomUUID();
    UUID pedidoId = UUID.randomUUID();
    UUID usuarioId = UUID.randomUUID();
    UUID assento1 = UUID.randomUUID();
    UUID assento2 = UUID.randomUUID();
    UUID orderPaidEventId = UUID.randomUUID();

    var orderPaidEnvelope =
        json.writeValueAsString(
            Map.of(
                "eventId", orderPaidEventId.toString(),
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
                        eventId.toString(),
                        "eventoNome",
                        "Festival PulsePass",
                        "dataHora",
                        "2026-12-20T21:00:00Z",
                        "local",
                        "Estádio Beira-Rio",
                        "titularEmail",
                        "comprador@pulsepass.test",
                        "total",
                        22000L,
                        "pagoEm",
                        Instant.now().toString(),
                        "itens",
                        List.of(
                            Map.of(
                                "assentoId",
                                assento1.toString(),
                                "setorNome",
                                "Pista",
                                "fileira",
                                "A",
                                "numero",
                                1,
                                "preco",
                                11000L),
                            Map.of(
                                "assentoId",
                                assento2.toString(),
                                "setorNome",
                                "Pista",
                                "fileira",
                                "A",
                                "numero",
                                2,
                                "preco",
                                11000L)))));

    // Entrega o mesmo order.paid 3 vezes no Kafka
    for (int i = 0; i < 3; i++) {
      kafka.send("order.paid", pedidoId.toString(), orderPaidEnvelope).get(10, TimeUnit.SECONDS);
    }

    // Aguarda o processamento idempotente e relay do ticket.issued
    var deadline = Instant.now().plusSeconds(20);
    Integer ticketCount = 0;
    while (Instant.now().isBefore(deadline)) {
      ticketCount =
          db.queryForObject(
              "SELECT count(*) FROM ingresso WHERE pedido_id = ?", Integer.class, pedidoId);
      if (ticketCount != null && ticketCount == 2) {
        break;
      }
      Thread.sleep(100);
    }
    // Pequena janela extra para garantir que eventuais entregas duplicadas também foram processadas
    Thread.sleep(500);

    assertEquals(
        2,
        db.queryForObject(
            "SELECT count(*) FROM ingresso WHERE pedido_id = ?", Integer.class, pedidoId));
    assertEquals(
        1,
        db.queryForObject(
            "SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = 'ticket.issued'",
            Integer.class,
            pedidoId));

    // Confirma publicação de ticket.issued no Kafka
    var props = new Properties();
    props.put("bootstrap.servers", KAFKA.getBootstrapServers());
    props.put("group.id", "ticket-it-verifier-" + UUID.randomUUID());
    props.put("auto.offset.reset", "earliest");
    try (var consumer =
        new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
      consumer.subscribe(List.of("ticket.issued"));
      boolean foundIssued = false;
      var kafkaDeadline = Instant.now().plusSeconds(15);
      while (!foundIssued && Instant.now().isBefore(kafkaDeadline)) {
        for (var record : consumer.poll(Duration.ofMillis(300))) {
          JsonNode env = json.readTree(record.value());
          if (pedidoId.toString().equals(env.path("aggregateId").asText())) {
            assertEquals(2, env.path("payload").path("ingressoIds").size());
            foundIssued = true;
          }
        }
      }
      assertTrue(foundIssued, "Evento ticket.issued deve ser publicado no Kafka");
    }

    // GET /tickets como CLIENTE
    mockJwt("cliente-jwt", usuarioId, "CLIENTE");
    var clientHeaders = new HttpHeaders();
    clientHeaders.setBearerAuth("cliente-jwt");
    var listResp =
        rest.exchange("/tickets", HttpMethod.GET, new HttpEntity<>(clientHeaders), JsonNode.class);
    assertEquals(HttpStatus.OK, listResp.getStatusCode());
    assertNotNull(listResp.getBody());
    assertEquals(2, listResp.getBody().size());

    // Busca token do primeiro ingresso para validação concorrente
    String validToken =
        db.queryForObject(
            "SELECT token FROM ingresso WHERE pedido_id = ? ORDER BY assento_id LIMIT 1",
            String.class,
            pedidoId);
    assertNotNull(validToken);

    // Token adulterado = 422
    mockJwt("operador-jwt", UUID.randomUUID(), "OPERADOR");
    var opHeaders = new HttpHeaders();
    opHeaders.setBearerAuth("operador-jwt");
    opHeaders.setContentType(MediaType.APPLICATION_JSON);

    String tampered = validToken.substring(0, validToken.length() - 2) + "ZZ";
    var tamperedResp =
        rest.postForEntity(
            "/tickets/validate",
            new HttpEntity<>(Map.of("token", tampered), opHeaders),
            JsonNode.class);
    assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, tamperedResp.getStatusCode());

    // Validação concorrente do mesmo QR: 50 threads, exatamente 1 válida (200) e 49 já utilizadas
    // (409)
    int threads = 50;
    var ready = new CountDownLatch(threads);
    var start = new CountDownLatch(1);
    var pool = Executors.newFixedThreadPool(threads);
    List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
    for (int i = 0; i < threads; i++) {
      futures.add(
          pool.submit(
              () -> {
                ready.countDown();
                start.await(10, TimeUnit.SECONDS);
                return rest.postForEntity(
                    "/tickets/validate",
                    new HttpEntity<>(Map.of("token", validToken), opHeaders),
                    JsonNode.class);
              }));
    }
    assertTrue(ready.await(10, TimeUnit.SECONDS));
    start.countDown();

    int okCount = 0;
    int conflictCount = 0;
    for (var f : futures) {
      var r = f.get(15, TimeUnit.SECONDS);
      if (r.getStatusCode() == HttpStatus.OK) {
        okCount++;
        assertTrue(r.getBody().path("valido").asBoolean());
      } else if (r.getStatusCode() == HttpStatus.CONFLICT) {
        conflictCount++;
        assertFalse(r.getBody().path("valido").asBoolean());
        assertEquals("JA_UTILIZADO", r.getBody().path("motivo").asText());
      } else {
        fail("Status inesperado na validação concorrente: " + r.getStatusCode());
      }
    }
    pool.shutdown();

    assertEquals(1, okCount, "Exatamente 1 validação deve ter sucesso");
    assertEquals(49, conflictCount, "As outras 49 validações devem retornar 409 JA_UTILIZADO");
  }

  @Test
  void pdfDownloadEnforcesOwnershipReturns409WhilePendingAndRetriesOnFailure() throws Exception {
    UUID ticketId = UUID.randomUUID();
    UUID pedidoId = UUID.randomUUID();
    UUID ownerId = UUID.randomUUID();
    UUID otherUserId = UUID.randomUUID();
    UUID eventoId = UUID.randomUUID();
    UUID assentoId = UUID.randomUUID();
    Ticket ticket =
        Ticket.issue(
            pedidoId,
            ownerId,
            eventoId,
            assentoId,
            "Festival PulsePass PDF",
            Instant.parse("2026-12-20T21:00:00Z"),
            "Estádio Beira-Rio",
            "VIP",
            "C",
            7,
            "dono@pulsepass.test",
            Instant.parse("2026-12-02T20:00:00Z"),
            "integration-test-secret-key-2026");
    db.update(
        """
        INSERT INTO ingresso(
            id, pedido_id, usuario_id, evento_id, assento_id,
            evento_nome, data_hora, local_evento, setor_nome, fileira, numero,
            titular_email, token, status, emitido_em)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        ticket.id(),
        ticket.pedidoId(),
        ticket.usuarioId(),
        ticket.eventoId(),
        ticket.assentoId(),
        ticket.eventoNome(),
        java.sql.Timestamp.from(ticket.dataHora()),
        ticket.localEvento(),
        ticket.setorNome(),
        ticket.fileira(),
        ticket.numero(),
        ticket.titularEmail(),
        ticket.token(),
        ticket.status().name(),
        java.sql.Timestamp.from(ticket.emitidoEm()));

    mockJwt("owner-pdf-jwt", ownerId, "CLIENTE");
    mockJwt("other-pdf-jwt", otherUserId, "CLIENTE");
    var ownerHeaders = new HttpHeaders();
    ownerHeaders.setBearerAuth("owner-pdf-jwt");
    var otherHeaders = new HttpHeaders();
    otherHeaders.setBearerAuth("other-pdf-jwt");

    // 1. PDF ainda pendente -> dono recebe 409 com Retry-After: 2
    var pendingResp =
        rest.exchange(
            "/tickets/" + ticket.id() + "/pdf",
            HttpMethod.GET,
            new HttpEntity<>(ownerHeaders),
            byte[].class);
    assertEquals(HttpStatus.CONFLICT, pendingResp.getStatusCode());
    assertEquals("2", pendingResp.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));

    // 2. Outro usuário recebe 404
    var forbiddenResp =
        rest.exchange(
            "/tickets/" + ticket.id() + "/pdf",
            HttpMethod.GET,
            new HttpEntity<>(otherHeaders),
            byte[].class);
    assertEquals(HttpStatus.NOT_FOUND, forbiddenResp.getStatusCode());

    // 3. Falha de geração é repetida e registrada sem desfazer o ingresso
    var attempts = new AtomicInteger(0);
    TicketPdfGenerator flaky =
        t -> {
          if (attempts.incrementAndGet() < 3) {
            throw new IllegalStateException("Erro simulado de renderização");
          }
          return new OpenPdfTicketGenerator().generate(t);
        };
    var flakyWorker = new TicketPdfWorker(db, txManager, flaky);

    assertFalse(flakyWorker.processOne(ticket.id()));
    assertEquals(
        1,
        db.queryForObject(
            "SELECT tentativas_pdf FROM ingresso WHERE id = ?", Integer.class, ticket.id()));
    assertEquals(
        "Erro simulado de renderização",
        db.queryForObject("SELECT erro_pdf FROM ingresso WHERE id = ?", String.class, ticket.id()));

    assertFalse(flakyWorker.processOne(ticket.id()));
    assertEquals(
        2,
        db.queryForObject(
            "SELECT tentativas_pdf FROM ingresso WHERE id = ?", Integer.class, ticket.id()));

    assertTrue(flakyWorker.processOne(ticket.id()));
    assertNull(
        db.queryForObject("SELECT erro_pdf FROM ingresso WHERE id = ?", String.class, ticket.id()));
    assertNotNull(
        db.queryForObject(
            "SELECT pdf_gerado_em FROM ingresso WHERE id = ?",
            java.sql.Timestamp.class,
            ticket.id()));

    // 4. Dono baixa PDF válido, com texto do evento, carimbo UTC e QR decodificável
    var okResp =
        rest.exchange(
            "/tickets/" + ticket.id() + "/pdf",
            HttpMethod.GET,
            new HttpEntity<>(ownerHeaders),
            byte[].class);
    assertEquals(HttpStatus.OK, okResp.getStatusCode());
    assertEquals(MediaType.APPLICATION_PDF, okResp.getHeaders().getContentType());
    byte[] body = okResp.getBody();
    assertNotNull(body);

    try (PdfReader reader = new PdfReader(body)) {
      String text = new PdfTextExtractor(reader).getTextFromPage(1);
      assertTrue(text.contains("Festival PulsePass PDF"));
      assertTrue(text.contains(DateTimeFormatter.ISO_INSTANT.format(ticket.emitidoEm())));
      assertEquals(ticket.token(), extractQrFromPdf(reader));
    }

    // 5. Outro usuário continua recebendo 404 mesmo após o PDF pronto
    var otherAfterReady =
        rest.exchange(
            "/tickets/" + ticket.id() + "/pdf",
            HttpMethod.GET,
            new HttpEntity<>(otherHeaders),
            byte[].class);
    assertEquals(HttpStatus.NOT_FOUND, otherAfterReady.getStatusCode());
  }

  private static String extractQrFromPdf(PdfReader reader) throws Exception {
    for (int i = 1; i < reader.getXrefSize(); i++) {
      PdfObject obj = reader.getPdfObject(i);
      if (!(obj instanceof PRStream stream)
          || !PdfName.IMAGE.equals(stream.getAsName(PdfName.SUBTYPE))) {
        continue;
      }
      int width = stream.getAsNumber(PdfName.WIDTH).intValue();
      int height = stream.getAsNumber(PdfName.HEIGHT).intValue();
      byte[] raw = PdfReader.getStreamBytes(stream);
      BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
      int bpp = raw.length / (width * height);
      if (bpp == 0) {
        int rowBytes = (width + 7) / 8;
        for (int y = 0; y < height; y++) {
          for (int x = 0; x < width; x++) {
            int b = raw[y * rowBytes + (x / 8)] & 0xFF;
            boolean white = ((b >> (7 - (x % 8))) & 1) == 1;
            img.setRGB(x, y, white ? 0xFFFFFF : 0x000000);
          }
        }
      } else {
        for (int y = 0; y < height; y++) {
          for (int x = 0; x < width; x++) {
            int idx = (y * width + x) * bpp;
            int r = raw[idx] & 0xFF;
            int g = bpp >= 3 ? raw[idx + 1] & 0xFF : r;
            int b = bpp >= 3 ? raw[idx + 2] & 0xFF : r;
            img.setRGB(x, y, (r << 16) | (g << 8) | b);
          }
        }
      }
      var bitmap = new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(img)));
      return new MultiFormatReader().decode(bitmap).getText();
    }
    throw new AssertionError("QR Code não encontrado no PDF");
  }
}
