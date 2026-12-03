package br.pucrs.pulsepass.analytics.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

public final class MinuteWindow {
  private MinuteWindow() {}

  public static Instant truncate(Instant instant) {
    if (instant == null) {
      throw new IllegalArgumentException("instant é obrigatório");
    }
    return instant.truncatedTo(ChronoUnit.MINUTES);
  }
}
