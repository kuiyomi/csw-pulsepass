package br.pucrs.pulsepass.analytics.domain;

import java.time.Instant;
import java.util.UUID;

public record TelemetryEvent(UUID sessionId, TelemetryType type, UUID eventoId, Instant ts) {
  public TelemetryEvent {
    if (sessionId == null) {
      throw new IllegalArgumentException("sessionId é obrigatório");
    }
    if (type == null) {
      throw new IllegalArgumentException("type é obrigatório");
    }
    if (ts == null) {
      throw new IllegalArgumentException("ts é obrigatório");
    }
  }
}
