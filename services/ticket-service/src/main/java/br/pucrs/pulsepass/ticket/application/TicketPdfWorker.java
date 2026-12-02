package br.pucrs.pulsepass.ticket.application;

import br.pucrs.pulsepass.ticket.domain.Ticket;
import br.pucrs.pulsepass.ticket.domain.TicketStatus;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Worker assíncrono que gera o PDF dos ingressos pendentes com até 5 tentativas. */
@Component
public class TicketPdfWorker {
  public static final int MAX_ATTEMPTS = 5;
  private static final int BATCH_SIZE = 20;
  private static final Logger log = LoggerFactory.getLogger(TicketPdfWorker.class);

  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final TicketPdfGenerator pdfGenerator;

  public TicketPdfWorker(
      JdbcTemplate db, PlatformTransactionManager txManager, TicketPdfGenerator pdfGenerator) {
    this.db = db;
    this.tx = new TransactionTemplate(txManager);
    this.pdfGenerator = pdfGenerator;
  }

  @Scheduled(fixedDelayString = "${ticket.pdf.delay-ms:500}")
  public void runScheduled() {
    processPending();
  }

  public int processPending() {
    List<UUID> pendingIds =
        db.queryForList(
            """
            SELECT id
            FROM ingresso
            WHERE pdf IS NULL AND tentativas_pdf < ?
            ORDER BY emitido_em ASC
            LIMIT ?
            """,
            UUID.class,
            MAX_ATTEMPTS,
            BATCH_SIZE);
    int generated = 0;
    for (UUID id : pendingIds) {
      if (processOne(id)) {
        generated++;
      }
    }
    return generated;
  }

  public boolean processOne(UUID ticketId) {
    Boolean result =
        tx.execute(
            status -> {
              var rows =
                  db.queryForList(
                      """
                      SELECT id, pedido_id, usuario_id, evento_id, assento_id,
                             evento_nome, data_hora, local_evento, setor_nome, fileira, numero,
                             titular_email, token, status, emitido_em, utilizado_em, tentativas_pdf
                      FROM ingresso
                      WHERE id = ? AND pdf IS NULL AND tentativas_pdf < ?
                      FOR UPDATE SKIP LOCKED
                      """,
                      ticketId,
                      MAX_ATTEMPTS);
              if (rows.isEmpty()) {
                return false;
              }
              var row = rows.getFirst();
              int attempts = ((Number) row.get("tentativas_pdf")).intValue();
              Ticket ticket = toTicket(row);
              try {
                byte[] pdf = pdfGenerator.generate(ticket);
                db.update(
                    """
                    UPDATE ingresso
                    SET pdf = ?, pdf_gerado_em = clock_timestamp(), erro_pdf = NULL
                    WHERE id = ?
                    """,
                    pdf,
                    ticketId);
                return true;
              } catch (Exception ex) {
                int nextAttempt = attempts + 1;
                String error = truncateError(ex);
                db.update(
                    """
                    UPDATE ingresso
                    SET tentativas_pdf = ?, erro_pdf = ?
                    WHERE id = ?
                    """,
                    nextAttempt,
                    error,
                    ticketId);
                if (nextAttempt >= MAX_ATTEMPTS) {
                  log.error(
                      "Falha definitiva ao gerar PDF do ingresso {} após {} tentativas: {}",
                      ticketId,
                      nextAttempt,
                      error,
                      ex);
                } else {
                  log.warn(
                      "Falha ao gerar PDF do ingresso {} (tentativa {}/{}): {}",
                      ticketId,
                      nextAttempt,
                      MAX_ATTEMPTS,
                      error);
                }
                return false;
              }
            });
    return Boolean.TRUE.equals(result);
  }

  private static Ticket toTicket(java.util.Map<String, Object> row) {
    Timestamp dataHoraTs = (Timestamp) row.get("data_hora");
    Timestamp emitidoTs = (Timestamp) row.get("emitido_em");
    Timestamp utilizadoTs = (Timestamp) row.get("utilizado_em");
    return new Ticket(
        (UUID) row.get("id"),
        (UUID) row.get("pedido_id"),
        (UUID) row.get("usuario_id"),
        (UUID) row.get("evento_id"),
        (UUID) row.get("assento_id"),
        (String) row.get("evento_nome"),
        dataHoraTs == null ? null : dataHoraTs.toInstant(),
        (String) row.get("local_evento"),
        (String) row.get("setor_nome"),
        (String) row.get("fileira"),
        (Integer) row.get("numero"),
        (String) row.get("titular_email"),
        (String) row.get("token"),
        TicketStatus.valueOf((String) row.get("status")),
        emitidoTs.toInstant(),
        utilizadoTs == null ? null : utilizadoTs.toInstant());
  }

  private static String truncateError(Exception ex) {
    String msg = ex.getMessage();
    if (msg == null || msg.isBlank()) {
      msg = ex.getClass().getSimpleName();
    }
    return msg.length() <= 500 ? msg : msg.substring(0, 500);
  }
}
