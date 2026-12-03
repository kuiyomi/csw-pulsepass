package br.pucrs.pulsepass.inventory.domain;

import java.time.Instant;

/** Encapsulates the sales opening rule for an event. */
public record SalesWindow(Instant salesOpenAt) {
  public boolean isOpenAt(Instant now) {
    return salesOpenAt == null || !now.isBefore(salesOpenAt);
  }

  public String availability(boolean hasFreeSeats, Instant now) {
    if (!isOpenAt(now)) {
      return "EM_BREVE";
    }
    return hasFreeSeats ? "ABERTA" : "ESGOTADO";
  }

  public void ensureOpenAt(Instant now) {
    if (!isOpenAt(now)) {
      throw new SalesNotOpenException();
    }
  }
}
