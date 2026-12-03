package br.pucrs.pulsepass.inventory.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class SalesWindowTest {
  @Test
  void openWhenSalesOpenAtIsNullOrReached() {
    Instant now = Instant.parse("2026-12-01T12:00:00Z");

    SalesWindow immediate = new SalesWindow(null);
    assertTrue(immediate.isOpenAt(now));
    assertDoesNotThrow(() -> immediate.ensureOpenAt(now));
    assertEquals("ABERTA", immediate.availability(true, now));
    assertEquals("ESGOTADO", immediate.availability(false, now));

    SalesWindow exact = new SalesWindow(now);
    assertTrue(exact.isOpenAt(now));
    assertDoesNotThrow(() -> exact.ensureOpenAt(now));

    SalesWindow past = new SalesWindow(now.minusSeconds(60));
    assertTrue(past.isOpenAt(now));
    assertEquals("ABERTA", past.availability(true, now));
  }

  @Test
  void closedBeforeSalesOpenAt() {
    Instant now = Instant.parse("2026-12-01T12:00:00Z");
    SalesWindow future = new SalesWindow(now.plusSeconds(300));

    assertFalse(future.isOpenAt(now));
    assertEquals("EM_BREVE", future.availability(true, now));
    assertEquals("EM_BREVE", future.availability(false, now));
    SalesNotOpenException ex =
        assertThrows(SalesNotOpenException.class, () -> future.ensureOpenAt(now));
    assertEquals("VENDAS_NAO_ABERTAS", ex.tipo());
  }
}
