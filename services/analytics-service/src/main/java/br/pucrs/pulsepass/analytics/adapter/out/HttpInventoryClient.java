package br.pucrs.pulsepass.analytics.adapter.out;

import br.pucrs.pulsepass.analytics.application.InventoryClient;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class HttpInventoryClient implements InventoryClient {
  private final RestClient client;

  public HttpInventoryClient(
      @Value("${analytics.inventory-url:http://inventory-service:8080}") String baseUrl) {
    this.client = RestClient.builder().baseUrl(baseUrl).build();
  }

  @Override
  public boolean isOrganizerOwner(UUID eventId, String bearerToken) {
    try {
      JsonNode events =
          client
              .get()
              .uri("/organizer/events")
              .header("Authorization", "Bearer " + bearerToken)
              .retrieve()
              .body(JsonNode.class);
      if (events == null || !events.isArray()) {
        return false;
      }
      String target = eventId.toString();
      for (JsonNode ev : events) {
        if (target.equals(ev.path("id").asText())) {
          return true;
        }
      }
      return false;
    } catch (Exception ex) {
      return false;
    }
  }

  @Override
  public long getEventCapacity(UUID eventId) {
    try {
      JsonNode detail = client.get().uri("/events/{id}", eventId).retrieve().body(JsonNode.class);
      if (detail == null || !detail.has("setores")) {
        return 0L;
      }
      long capacity = 0L;
      for (JsonNode sector : detail.get("setores")) {
        capacity += sector.path("capacidade").asLong(0L);
      }
      return capacity;
    } catch (Exception ex) {
      return 0L;
    }
  }
}
