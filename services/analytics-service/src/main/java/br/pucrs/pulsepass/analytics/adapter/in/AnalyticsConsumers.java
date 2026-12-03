package br.pucrs.pulsepass.analytics.adapter.in;

import br.pucrs.pulsepass.analytics.application.AnalyticsService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class AnalyticsConsumers {
  private final AnalyticsService analytics;
  private final ObjectMapper json;

  public AnalyticsConsumers(AnalyticsService analytics, ObjectMapper json) {
    this.analytics = analytics;
    this.json = json;
  }

  @KafkaListener(topics = "telemetry.navigation", groupId = AnalyticsService.CONSUMER_GROUP)
  public void onTelemetryNavigation(String message) {
    JsonNode envelope = parseEnvelope(message, "telemetry.navigation");
    analytics.recordTelemetryNavigation(
        UUID.fromString(envelope.required("eventId").asText()),
        Instant.parse(envelope.required("occurredAt").asText()),
        envelope.required("payload"));
  }

  @KafkaListener(topics = "order.created", groupId = AnalyticsService.CONSUMER_GROUP)
  public void onOrderCreated(String message) {
    JsonNode envelope = parseEnvelope(message, "order.created");
    analytics.recordOrderCreated(
        UUID.fromString(envelope.required("eventId").asText()),
        Instant.parse(envelope.required("occurredAt").asText()),
        envelope.required("payload"));
  }

  @KafkaListener(topics = "order.paid", groupId = AnalyticsService.CONSUMER_GROUP)
  public void onOrderPaid(String message) {
    JsonNode envelope = parseEnvelope(message, "order.paid");
    analytics.recordOrderPaid(
        UUID.fromString(envelope.required("eventId").asText()),
        Instant.parse(envelope.required("occurredAt").asText()),
        envelope.required("payload"));
  }

  @KafkaListener(topics = "order.expired", groupId = AnalyticsService.CONSUMER_GROUP)
  public void onOrderExpired(String message) {
    JsonNode envelope = parseEnvelope(message, "order.expired");
    analytics.recordOrderExpired(
        UUID.fromString(envelope.required("eventId").asText()),
        Instant.parse(envelope.required("occurredAt").asText()),
        envelope.required("payload"));
  }

  @KafkaListener(topics = "inventory.seats-reserved", groupId = AnalyticsService.CONSUMER_GROUP)
  public void onSeatsReserved(String message) {
    JsonNode envelope = parseEnvelope(message, "inventory.seats-reserved");
    analytics.recordSeatsReserved(
        UUID.fromString(envelope.required("eventId").asText()),
        Instant.parse(envelope.required("occurredAt").asText()),
        envelope.required("payload"));
  }

  @KafkaListener(topics = "inventory.seats-released", groupId = AnalyticsService.CONSUMER_GROUP)
  public void onSeatsReleased(String message) {
    JsonNode envelope = parseEnvelope(message, "inventory.seats-released");
    analytics.recordSeatsReleased(
        UUID.fromString(envelope.required("eventId").asText()),
        Instant.parse(envelope.required("occurredAt").asText()),
        envelope.required("payload"));
  }

  private JsonNode parseEnvelope(String message, String topic) {
    try {
      return json.readTree(message);
    } catch (JsonProcessingException ex) {
      throw new IllegalArgumentException("Envelope JSON inválido em " + topic, ex);
    }
  }
}
