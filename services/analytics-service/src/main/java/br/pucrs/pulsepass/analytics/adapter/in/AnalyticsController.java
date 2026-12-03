package br.pucrs.pulsepass.analytics.adapter.in;

import br.pucrs.pulsepass.analytics.application.AnalyticsService;
import br.pucrs.pulsepass.analytics.application.InventoryClient;
import br.pucrs.pulsepass.analytics.domain.TelemetryEvent;
import br.pucrs.pulsepass.analytics.domain.WindowAggregator;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class AnalyticsController {
  private final AnalyticsService analytics;
  private final InventoryClient inventory;

  public AnalyticsController(AnalyticsService analytics, InventoryClient inventory) {
    this.analytics = analytics;
    this.inventory = inventory;
  }

  @PostMapping("/telemetry")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public void telemetry(@RequestBody List<TelemetryEvent> events) {
    try {
      analytics.ingestTelemetry(events);
    } catch (IllegalArgumentException ex) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
    }
  }

  @PreAuthorize("hasAnyRole('ORGANIZADOR','ADMIN')")
  @GetMapping("/events/{id}/summary")
  public WindowAggregator.EventSummary eventSummary(
      @PathVariable UUID id,
      @RequestParam(defaultValue = "60") int minutes,
      @AuthenticationPrincipal Jwt jwt,
      Authentication auth) {
    boolean isAdmin =
        auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    if (!isAdmin && !inventory.isOrganizerOwner(id, jwt.getTokenValue())) {
      throw new ResponseStatusException(
          HttpStatus.FORBIDDEN, "Acesso restrito ao organizador dono do evento.");
    }
    return analytics.getEventSummary(id, minutes);
  }

  @PreAuthorize("hasAnyRole('OPERADOR','ADMIN')")
  @GetMapping("/overview")
  public WindowAggregator.OverviewSummary overview(@RequestParam(defaultValue = "60") int minutes) {
    return analytics.getOverview(minutes);
  }
}
