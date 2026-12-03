package br.pucrs.pulsepass.ticket.application;

import br.pucrs.pulsepass.messaging.DomainEvents;
import br.pucrs.pulsepass.messaging.ProcessedMessages;
import br.pucrs.pulsepass.ticket.domain.Ticket;
import br.pucrs.pulsepass.ticket.domain.TicketToken;
import com.fasterxml.jackson.databind.JsonNode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TicketService {
  public static final String CONSUMER_GROUP = "ticket-service";

  public record TicketSummary(
      UUID id,
      String eventoNome,
      Instant dataHora,
      String setor,
      String fileira,
      Integer numero,
      String status) {}

  public sealed interface ValidationResult
      permits ValidationResult.Valid, ValidationResult.AlreadyUsed {
    record Valid(UUID ingressoId, String evento, String setor, String fileira, Integer numero)
        implements ValidationResult {}

    record AlreadyUsed(Instant utilizadoEm) implements ValidationResult {}
  }

  public sealed interface PdfResult permits PdfResult.Ready, PdfResult.Pending {
    record Ready(byte[] content) implements PdfResult {}

    record Pending() implements PdfResult {}
  }

  public static class TicketNotFoundException extends RuntimeException {
    public TicketNotFoundException(UUID id) {
      super("Ingresso não encontrado: " + id);
    }
  }

  private final JdbcTemplate db;
  private final DomainEvents events;
  private final String signingSecret;
  private final ProcessedMessages processed = new ProcessedMessages();

  public TicketService(
      JdbcTemplate db,
      DomainEvents events,
      @Value("${ticket.signing-secret}") String signingSecret) {
    this.db = db;
    this.events = events;
    this.signingSecret = signingSecret;
  }

  @Transactional
  public void issueFromOrderPaid(UUID eventId, JsonNode payload) {
    db.execute(
        (ConnectionCallback<Boolean>)
            connection ->
                processed.applyOnce(
                    connection,
                    CONSUMER_GROUP,
                    eventId,
                    tx -> {
                      UUID pedidoId = UUID.fromString(payload.required("pedidoId").asText());
                      UUID usuarioId = UUID.fromString(payload.required("usuarioId").asText());
                      UUID eventoId = UUID.fromString(payload.required("eventoId").asText());
                      String eventoNome = optionalText(payload, "eventoNome");
                      Instant dataHora = optionalInstant(payload, "dataHora");
                      String local = optionalText(payload, "local");
                      String titularEmail = optionalText(payload, "titularEmail");

                      Instant now = Instant.now();
                      List<UUID> ingressoIds = new ArrayList<>();
                      JsonNode itens = payload.required("itens");
                      for (JsonNode item : itens) {
                        UUID assentoId = UUID.fromString(item.required("assentoId").asText());
                        String setorNome = optionalText(item, "setorNome");
                        String fileira = optionalText(item, "fileira");
                        Integer numero =
                            item.hasNonNull("numero") ? item.get("numero").asInt() : null;

                        Ticket ticket =
                            Ticket.issue(
                                pedidoId,
                                usuarioId,
                                eventoId,
                                assentoId,
                                eventoNome,
                                dataHora,
                                local,
                                setorNome,
                                fileira,
                                numero,
                                titularEmail,
                                now,
                                signingSecret);

                        try (var insert =
                            tx.prepareStatement(
                                """
                                INSERT INTO ingresso(
                                    id, pedido_id, usuario_id, evento_id, assento_id,
                                    evento_nome, data_hora, local_evento, setor_nome, fileira, numero,
                                    titular_email, token, status, emitido_em)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                ON CONFLICT (pedido_id, assento_id) DO NOTHING
                                """)) {
                          insert.setObject(1, ticket.id());
                          insert.setObject(2, ticket.pedidoId());
                          insert.setObject(3, ticket.usuarioId());
                          insert.setObject(4, ticket.eventoId());
                          insert.setObject(5, ticket.assentoId());
                          insert.setString(6, ticket.eventoNome());
                          insert.setTimestamp(
                              7,
                              ticket.dataHora() == null ? null : Timestamp.from(ticket.dataHora()));
                          insert.setString(8, ticket.localEvento());
                          insert.setString(9, ticket.setorNome());
                          insert.setString(10, ticket.fileira());
                          if (ticket.numero() == null) {
                            insert.setNull(11, java.sql.Types.INTEGER);
                          } else {
                            insert.setInt(11, ticket.numero());
                          }
                          insert.setString(12, ticket.titularEmail());
                          insert.setString(13, ticket.token());
                          insert.setString(14, ticket.status().name());
                          insert.setTimestamp(15, Timestamp.from(ticket.emitidoEm()));
                          if (insert.executeUpdate() > 0) {
                            ingressoIds.add(ticket.id());
                          }
                        }
                      }

                      try (var insertNotif =
                          tx.prepareStatement(
                              """
                              INSERT INTO notificacao(id, pedido_id, canal, status, tentativas)
                              VALUES (?, ?, 'EMAIL', 'PENDENTE', 0)
                              ON CONFLICT (pedido_id, canal) DO NOTHING
                              """)) {
                        insertNotif.setObject(1, UUID.randomUUID());
                        insertNotif.setObject(2, pedidoId);
                        insertNotif.executeUpdate();
                      }

                      events.record(
                          "ticket.issued",
                          pedidoId,
                          Map.of(
                              "pedidoId", pedidoId,
                              "usuarioId", usuarioId,
                              "eventoId", eventoId,
                              "ingressoIds", ingressoIds));
                    }));
  }

  public List<TicketSummary> listForUser(UUID usuarioId) {
    return db.query(
        """
                SELECT id, evento_nome, data_hora, setor_nome, fileira, numero, status
                FROM ingresso
                WHERE usuario_id = ?
                ORDER BY emitido_em DESC
                """,
        (rs, rowNum) ->
            new TicketSummary(
                rs.getObject("id", UUID.class),
                rs.getString("evento_nome"),
                rs.getTimestamp("data_hora") == null
                    ? null
                    : rs.getTimestamp("data_hora").toInstant(),
                rs.getString("setor_nome"),
                rs.getString("fileira"),
                rs.getObject("numero", Integer.class),
                rs.getString("status")),
        usuarioId);
  }

  @Transactional
  public ValidationResult validate(String token) {
    UUID ticketId = TicketToken.parseTicketId(token);
    var rows =
        db.queryForList(
            """
                SELECT evento_nome, setor_nome, fileira, numero, emitido_em
                FROM ingresso
                WHERE id = ?
                """,
            ticketId);
    if (rows.isEmpty()) {
      throw new TicketNotFoundException(ticketId);
    }
    var row = rows.getFirst();
    Instant emitidoEm =
        ((Timestamp) row.get("emitido_em")).toInstant().truncatedTo(ChronoUnit.MILLIS);
    TicketToken.verify(token, ticketId, emitidoEm, signingSecret);

    int updated =
        db.update(
            """
                UPDATE ingresso
                SET status = 'UTILIZADO', utilizado_em = clock_timestamp()
                WHERE id = ? AND status = 'EMITIDO'
                """,
            ticketId);
    if (updated == 1) {
      return new ValidationResult.Valid(
          ticketId,
          (String) row.get("evento_nome"),
          (String) row.get("setor_nome"),
          (String) row.get("fileira"),
          (Integer) row.get("numero"));
    }

    Timestamp usedAt =
        db.queryForObject(
            "SELECT utilizado_em FROM ingresso WHERE id = ?", Timestamp.class, ticketId);
    return new ValidationResult.AlreadyUsed(usedAt == null ? null : usedAt.toInstant());
  }

  public PdfResult getPdfForOwner(UUID ticketId, UUID usuarioId) {
    var rows = db.queryForList("SELECT usuario_id, pdf FROM ingresso WHERE id = ?", ticketId);
    if (rows.isEmpty() || !usuarioId.equals(rows.getFirst().get("usuario_id"))) {
      throw new TicketNotFoundException(ticketId);
    }
    byte[] pdf = (byte[]) rows.getFirst().get("pdf");
    return pdf == null ? new PdfResult.Pending() : new PdfResult.Ready(pdf);
  }

  private static String optionalText(JsonNode node, String field) {
    return node.hasNonNull(field) ? node.get(field).asText() : null;
  }

  private static Instant optionalInstant(JsonNode node, String field) {
    return node.hasNonNull(field) ? Instant.parse(node.get(field).asText()) : null;
  }
}
