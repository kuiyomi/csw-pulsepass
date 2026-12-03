package br.pucrs.pulsepass.analytics.application;

import java.util.UUID;

public interface InventoryClient {
  boolean isOrganizerOwner(UUID eventId, String bearerToken);

  long getEventCapacity(UUID eventId);
}
