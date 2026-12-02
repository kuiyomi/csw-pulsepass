package br.pucrs.pulsepass.ticket.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TicketRulesTest {
  private static final String SECRET = "test-ticket-signing-secret-123";

  @Test
  void issuesTicketWithValidHmacTokenAndTruncatedTimestamp() {
    var pedidoId = UUID.randomUUID();
    var usuarioId = UUID.randomUUID();
    var eventoId = UUID.randomUUID();
    var assentoId = UUID.randomUUID();
    var emitidoEm = Instant.parse("2026-12-02T20:00:00.123456789Z");

    var ticket =
        Ticket.issue(
            pedidoId,
            usuarioId,
            eventoId,
            assentoId,
            "Show Pulse",
            Instant.parse("2026-12-20T21:00:00Z"),
            "Arena PUCRS",
            "Pista",
            "A",
            12,
            "cliente@pulsepass.test",
            emitidoEm,
            SECRET);

    assertNotNull(ticket.id());
    assertEquals(ticket.id().toString().substring(0, 8).toUpperCase(), ticket.shortCode());
    assertEquals(TicketStatus.EMITIDO, ticket.status());
    assertEquals(emitidoEm.truncatedTo(ChronoUnit.MILLIS), ticket.emitidoEm());
    assertNull(ticket.utilizadoEm());
    assertEquals(ticket.id(), TicketToken.parseTicketId(ticket.token()));
    assertDoesNotThrow(
        () -> TicketToken.verify(ticket.token(), ticket.id(), ticket.emitidoEm(), SECRET));
  }

  @Test
  void tamperedOrMalformedTokenIsRejected() {
    var id = UUID.randomUUID();
    var issuedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
    var validToken = TicketToken.sign(id, issuedAt, SECRET);

    var parts = validToken.split("\\.");
    var tamperedSig = parts[0] + "." + parts[1].substring(0, parts[1].length() - 2) + "AA";
    assertThrows(
        InvalidTicketTokenException.class,
        () -> TicketToken.verify(tamperedSig, id, issuedAt, SECRET));
    assertThrows(
        InvalidTicketTokenException.class,
        () -> TicketToken.verify(validToken, id, issuedAt, "wrong-secret"));
    assertThrows(InvalidTicketTokenException.class, () -> TicketToken.parseTicketId(null));
    assertThrows(InvalidTicketTokenException.class, () -> TicketToken.parseTicketId("not-a-token"));
    assertThrows(
        InvalidTicketTokenException.class, () -> TicketToken.parseTicketId("bm90LXV1aWQ.c2ln"));
  }

  @Test
  void issueRequiresMandatoryIdentifiersAndSecret() {
    var now = Instant.now();
    assertThrows(
        NullPointerException.class,
        () ->
            Ticket.issue(
                null,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Show",
                now,
                "Local",
                "Pista",
                "A",
                1,
                "a@b.c",
                now,
                SECRET));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Ticket.issue(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Show",
                now,
                "Local",
                "Pista",
                "A",
                1,
                "a@b.c",
                now,
                "  "));
  }
}
