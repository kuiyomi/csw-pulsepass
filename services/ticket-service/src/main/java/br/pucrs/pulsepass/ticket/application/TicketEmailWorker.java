package br.pucrs.pulsepass.ticket.application;

import jakarta.mail.internet.MimeMessage;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Worker assíncrono que envia o e-mail "Seu ingresso PulsePass" com os PDFs anexos após a geração
 * dos PDFs, com até 5 tentativas em caso de falha de SMTP.
 */
@Component
public class TicketEmailWorker {
  public static final int MAX_ATTEMPTS = 5;
  public static final String EMAIL_SUBJECT = "Seu ingresso PulsePass";
  private static final int BATCH_SIZE = 20;
  private static final DateTimeFormatter BR_DATE =
      DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(ZoneId.of("America/Sao_Paulo"));
  private static final Logger log = LoggerFactory.getLogger(TicketEmailWorker.class);

  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final JavaMailSender mailSender;
  private final String fromAddress;

  public TicketEmailWorker(
      JdbcTemplate db,
      PlatformTransactionManager txManager,
      JavaMailSender mailSender,
      @Value("${ticket.mail.from:no-reply@pulsepass.local}") String fromAddress) {
    this.db = db;
    this.tx = new TransactionTemplate(txManager);
    this.mailSender = mailSender;
    this.fromAddress = fromAddress;
  }

  @Scheduled(fixedDelayString = "${ticket.email.delay-ms:500}")
  public void runScheduled() {
    processPending();
  }

  public int processPending() {
    List<UUID> pendingIds =
        db.queryForList(
            """
            SELECT id
            FROM notificacao
            WHERE canal = 'EMAIL' AND status = 'PENDENTE' AND tentativas < ?
            ORDER BY criado_em ASC
            LIMIT ?
            """,
            UUID.class,
            MAX_ATTEMPTS,
            BATCH_SIZE);
    int sent = 0;
    for (UUID id : pendingIds) {
      if (processOne(id)) {
        sent++;
      }
    }
    return sent;
  }

  public boolean processOne(UUID notificationId) {
    Boolean result =
        tx.execute(
            status -> {
              var notifRows =
                  db.queryForList(
                      """
                      SELECT id, pedido_id, tentativas
                      FROM notificacao
                      WHERE id = ? AND canal = 'EMAIL' AND status = 'PENDENTE' AND tentativas < ?
                      FOR UPDATE SKIP LOCKED
                      """,
                      notificationId,
                      MAX_ATTEMPTS);
              if (notifRows.isEmpty()) {
                return false;
              }
              var notif = notifRows.getFirst();
              UUID pedidoId = (UUID) notif.get("pedido_id");
              int attempts = ((Number) notif.get("tentativas")).intValue();

              var ticketRows =
                  db.queryForList(
                      """
                      SELECT id, evento_nome, data_hora, local_evento,
                             setor_nome, fileira, numero, titular_email, pdf, tentativas_pdf
                      FROM ingresso
                      WHERE pedido_id = ?
                      ORDER BY setor_nome ASC NULLS LAST, fileira ASC NULLS LAST, numero ASC NULLS LAST, id ASC
                      """,
                      pedidoId);
              if (ticketRows.isEmpty()) {
                return false;
              }

              for (var row : ticketRows) {
                if (row.get("pdf") == null) {
                  int pdfAttempts = ((Number) row.get("tentativas_pdf")).intValue();
                  if (pdfAttempts >= TicketPdfWorker.MAX_ATTEMPTS) {
                    markPermanentError(
                        notificationId, attempts, "PDF não disponível após máximo de tentativas.");
                  }
                  return false;
                }
              }

              String recipient = findRecipient(ticketRows);
              if (recipient == null || recipient.isBlank()) {
                markPermanentError(notificationId, attempts, "E-mail do titular ausente.");
                return false;
              }

              try {
                MimeMessage message = buildMessage(pedidoId, recipient, ticketRows);
                mailSender.send(message);
                db.update(
                    """
                    UPDATE notificacao
                    SET status = 'ENVIADA', enviada_em = clock_timestamp(), erro = NULL
                    WHERE id = ?
                    """,
                    notificationId);
                return true;
              } catch (Exception ex) {
                int nextAttempt = attempts + 1;
                String error = truncateError(ex);
                if (nextAttempt >= MAX_ATTEMPTS) {
                  markPermanentError(notificationId, nextAttempt, error);
                  log.error(
                      "Falha definitiva ao enviar e-mail do pedido {} após {} tentativas: {}",
                      pedidoId,
                      nextAttempt,
                      error,
                      ex);
                } else {
                  db.update(
                      """
                      UPDATE notificacao
                      SET tentativas = ?, erro = ?
                      WHERE id = ?
                      """,
                      nextAttempt,
                      error,
                      notificationId);
                  log.warn(
                      "Falha ao enviar e-mail do pedido {} (tentativa {}/{}): {}",
                      pedidoId,
                      nextAttempt,
                      MAX_ATTEMPTS,
                      error);
                }
                return false;
              }
            });
    return Boolean.TRUE.equals(result);
  }

  private void markPermanentError(UUID notificationId, int attempts, String error) {
    db.update(
        """
        UPDATE notificacao
        SET tentativas = ?, status = 'ERRO', erro = ?
        WHERE id = ?
        """,
        attempts,
        error,
        notificationId);
  }

  private MimeMessage buildMessage(
      UUID pedidoId, String recipient, List<Map<String, Object>> ticketRows) throws Exception {
    MimeMessage mime = mailSender.createMimeMessage();
    MimeMessageHelper helper = new MimeMessageHelper(mime, true, "UTF-8");
    helper.setFrom(fromAddress);
    helper.setTo(recipient);
    helper.setSubject(EMAIL_SUBJECT);
    helper.setText(buildBody(pedidoId, ticketRows), false);

    for (var row : ticketRows) {
      UUID ticketId = (UUID) row.get("id");
      byte[] pdf = (byte[]) row.get("pdf");
      String shortCode = ticketId.toString().substring(0, 8).toUpperCase();
      helper.addAttachment(
          "ingresso-" + shortCode + ".pdf", new ByteArrayResource(pdf), "application/pdf");
    }
    return mime;
  }

  static String buildBody(UUID pedidoId, List<Map<String, Object>> ticketRows) {
    var first = ticketRows.getFirst();
    String eventoNome = textOrDefault((String) first.get("evento_nome"), "Evento PulsePass");
    Timestamp dataHoraTs = (Timestamp) first.get("data_hora");
    String dataHora = dataHoraTs == null ? "A confirmar" : formatInstant(dataHoraTs.toInstant());
    String local = textOrDefault((String) first.get("local_evento"), "Local a confirmar");

    StringBuilder sb = new StringBuilder();
    sb.append("Olá!\n\n");
    sb.append("Seu pagamento foi confirmado e seus ingressos PulsePass estão anexos em PDF.\n\n");
    sb.append("Resumo do pedido\n");
    sb.append("Pedido: ").append(pedidoId).append('\n');
    sb.append("Evento: ").append(eventoNome).append('\n');
    sb.append("Data/Hora: ").append(dataHora).append('\n');
    sb.append("Local: ").append(local).append('\n');
    sb.append("Quantidade de ingressos: ").append(ticketRows.size()).append("\n\n");
    sb.append("Ingressos:\n");
    for (var row : ticketRows) {
      UUID ticketId = (UUID) row.get("id");
      String shortCode = ticketId.toString().substring(0, 8).toUpperCase();
      String setor = textOrDefault((String) row.get("setor_nome"), "Geral");
      String fileira = (String) row.get("fileira");
      Integer numero = (Integer) row.get("numero");
      sb.append("- Código ").append(shortCode).append(" | Setor: ").append(setor);
      if (fileira != null && !fileira.isBlank()) {
        sb.append(" | Fileira: ").append(fileira);
      }
      if (numero != null) {
        sb.append(" | Assento: ").append(numero);
      }
      sb.append('\n');
    }
    sb.append("\nApresente o QR Code do PDF na entrada do evento.\n");
    sb.append("Equipe PulsePass\n");
    return sb.toString();
  }

  private static String formatInstant(Instant instant) {
    return BR_DATE.format(instant) + " (BRT)";
  }

  private static String findRecipient(List<Map<String, Object>> ticketRows) {
    for (var row : ticketRows) {
      String email = (String) row.get("titular_email");
      if (email != null && !email.isBlank()) {
        return email.trim();
      }
    }
    return null;
  }

  private static String textOrDefault(String value, String fallback) {
    return value == null || value.isBlank() ? fallback : value;
  }

  private static String truncateError(Exception ex) {
    String msg = ex.getMessage();
    if (msg == null || msg.isBlank()) {
      msg = ex.getClass().getSimpleName();
    }
    return msg.length() <= 500 ? msg : msg.substring(0, 500);
  }
}
