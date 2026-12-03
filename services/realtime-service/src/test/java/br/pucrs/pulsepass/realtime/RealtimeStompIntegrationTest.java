package br.pucrs.pulsepass.realtime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RealtimeStompIntegrationTest {
  @Container
  static final KafkaContainer KAFKA =
      new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
  }

  @LocalServerPort private int port;

  @Autowired private KafkaTemplate<String, String> kafka;

  @Autowired private ObjectMapper json;

  @MockBean private JwtDecoder jwtDecoder;

  private void mockJwt(String tokenValue, UUID userId) {
    var jwt =
        Jwt.withTokenValue(tokenValue)
            .header("alg", "RS256")
            .subject(userId.toString())
            .claim("realm_access", Map.of("roles", List.of("CLIENTE")))
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(3600))
            .build();
    when(jwtDecoder.decode(tokenValue)).thenReturn(jwt);
  }

  private StompSession connectAndSubscribe(String token, BlockingQueue<Map<?, ?>> receivedMessages)
      throws Exception {
    WebSocketStompClient stompClient = new WebSocketStompClient(new StandardWebSocketClient());
    stompClient.setMessageConverter(new MappingJackson2MessageConverter());

    StompHeaders connectHeaders = new StompHeaders();
    connectHeaders.add("Authorization", "Bearer " + token);

    String url = "ws://localhost:" + port + "/ws?access_token=" + token;
    StompSession session =
        stompClient
            .connectAsync(
                url,
                new WebSocketHttpHeaders(),
                connectHeaders,
                new StompSessionHandlerAdapter() {
                  @Override
                  public void handleException(
                      StompSession s, StompCommand c, StompHeaders h, byte[] p, Throwable ex) {
                    throw new RuntimeException(ex);
                  }
                })
            .get(10, TimeUnit.SECONDS);

    session.subscribe(
        "/user/queue/orders",
        new StompFrameHandler() {
          @Override
          public Type getPayloadType(StompHeaders headers) {
            return Map.class;
          }

          @Override
          public void handleFrame(StompHeaders headers, Object payload) {
            receivedMessages.add((Map<?, ?>) payload);
          }
        });

    // Pequena pausa para garantir que o broker registrou a assinatura antes dos envios Kafka
    Thread.sleep(300);
    return session;
  }

  @Test
  void orderPaidAndTicketIssuedDeliveredOnlyToOrderOwnerAndDeduplicatedByEventId()
      throws Exception {
    UUID ownerId = UUID.randomUUID();
    UUID otherUserId = UUID.randomUUID();
    UUID pedidoId = UUID.randomUUID();
    UUID eventoId = UUID.randomUUID();
    UUID ticketId = UUID.randomUUID();

    mockJwt("token-owner", ownerId);
    mockJwt("token-other", otherUserId);

    BlockingQueue<Map<?, ?>> ownerMessages = new LinkedBlockingQueue<>();
    BlockingQueue<Map<?, ?>> otherMessages = new LinkedBlockingQueue<>();

    StompSession ownerSession = connectAndSubscribe("token-owner", ownerMessages);
    StompSession otherSession = connectAndSubscribe("token-other", otherMessages);

    try {
      String paidEventId = UUID.randomUUID().toString();
      String orderPaidEnvelope =
          json.writeValueAsString(
              Map.of(
                  "eventId",
                  paidEventId,
                  "eventType",
                  "order.paid",
                  "occurredAt",
                  Instant.now().toString(),
                  "aggregateId",
                  pedidoId.toString(),
                  "version",
                  2,
                  "payload",
                  Map.of(
                      "pedidoId", pedidoId.toString(),
                      "usuarioId", ownerId.toString(),
                      "eventoId", eventoId.toString())));

      // Envia o mesmo eventId duas vezes para validar idempotência em memória
      kafka.send("order.paid", pedidoId.toString(), orderPaidEnvelope).get();
      kafka.send("order.paid", pedidoId.toString(), orderPaidEnvelope).get();

      Map<?, ?> firstMsg = ownerMessages.poll(10, TimeUnit.SECONDS);
      assertNotNull(firstMsg, "Dono do pedido deveria receber ORDER_PAID");
      JsonNode paidNode = json.valueToTree(firstMsg);
      assertEquals("ORDER_PAID", paidNode.path("type").asText());
      assertEquals(pedidoId.toString(), paidNode.path("orderId").asText());
      assertEquals("PAGO", paidNode.path("status").asText());

      String ticketIssuedEnvelope =
          json.writeValueAsString(
              Map.of(
                  "eventId", UUID.randomUUID().toString(),
                  "eventType", "ticket.issued",
                  "occurredAt", Instant.now().toString(),
                  "aggregateId", pedidoId.toString(),
                  "version", 1,
                  "payload",
                      Map.of(
                          "pedidoId", pedidoId.toString(),
                          "usuarioId", ownerId.toString(),
                          "eventoId", eventoId.toString(),
                          "ingressoIds", List.of(ticketId.toString()))));

      kafka.send("ticket.issued", pedidoId.toString(), ticketIssuedEnvelope).get();

      Map<?, ?> secondMsg = ownerMessages.poll(10, TimeUnit.SECONDS);
      assertNotNull(secondMsg, "Dono do pedido deveria receber TICKET_ISSUED");
      JsonNode issuedNode = json.valueToTree(secondMsg);
      assertEquals("TICKET_ISSUED", issuedNode.path("type").asText());
      assertEquals(pedidoId.toString(), issuedNode.path("orderId").asText());
      assertEquals(ticketId.toString(), issuedNode.path("ingressoIds").get(0).asText());

      // Garante que o evento duplicado de order.paid não gerou 3ª mensagem e que outro usuário não
      // recebeu nada
      assertNull(ownerMessages.poll(1, TimeUnit.SECONDS), "Evento duplicado não deve reenviar");
      assertNull(
          otherMessages.poll(1, TimeUnit.SECONDS),
          "Outro usuário não deve receber notificações de pedido alheio");
    } finally {
      ownerSession.disconnect();
      otherSession.disconnect();
    }
  }
}
