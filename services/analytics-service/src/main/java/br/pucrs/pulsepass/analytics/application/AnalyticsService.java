package br.pucrs.pulsepass.analytics.application;

import br.pucrs.pulsepass.analytics.domain.MetricType;
import br.pucrs.pulsepass.analytics.domain.MinuteWindow;
import br.pucrs.pulsepass.analytics.domain.TelemetryEvent;
import br.pucrs.pulsepass.analytics.domain.TelemetryType;
import br.pucrs.pulsepass.analytics.domain.WindowAggregator;
import br.pucrs.pulsepass.messaging.Outbox;
import br.pucrs.pulsepass.messaging.ProcessedMessages;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AnalyticsService {
  public static final String CONSUMER_GROUP = "analytics-service";
  public static final int MAX_TELEMETRY_BATCH = 50;

  private final JdbcTemplate db;
  private final KafkaTemplate<String, String> kafka;
  private final ObjectMapper json;
  private final InventoryClient inventory;
  private final ProcessedMessages processed = new ProcessedMessages();
  private final Outbox outbox = new Outbox();
  private final WindowAggregator aggregator = new WindowAggregator();

  public AnalyticsService(
      JdbcTemplate db,
      KafkaTemplate<String, String> kafka,
      ObjectMapper json,
      InventoryClient inventory) {
    this.db = db;
    this.kafka = kafka;
    this.json = json;
    this.inventory = inventory;
  }

  public void ingestTelemetry(List<TelemetryEvent> events) {
    if (events == null || events.isEmpty() || events.size() > MAX_TELEMETRY_BATCH) {
      throw new IllegalArgumentException(
          "Lote de telemetria deve conter entre 1 e " + MAX_TELEMETRY_BATCH + " eventos.");
    }
    for (TelemetryEvent event : events) {
      UUID eventId = UUID.randomUUID();
      Map<String, Object> payload = new HashMap<>();
      payload.put("sessionId", event.sessionId());
      payload.put("type", event.type().name());
      payload.put("eventoId", event.eventoId());
      payload.put("ts", event.ts().toString());
      String envelope =
          serializeEnvelope(
              eventId, "telemetry.navigation", event.ts(), event.sessionId(), 1, payload);
      try {
        kafka
            .send("telemetry.navigation", event.sessionId().toString(), envelope)
            .get(5, TimeUnit.SECONDS);
      } catch (Exception ex) {
        throw new IllegalStateException("Falha ao publicar telemetria no Kafka", ex);
      }
    }
  }

  @Transactional
  public void recordTelemetryNavigation(UUID eventId, Instant occurredAt, JsonNode payload) {
    applyIdempotent(
        eventId,
        conn -> {
          String eventoText = payload.path("eventoId").asText(null);
          if (eventoText == null || eventoText.isBlank() || "null".equals(eventoText)) {
            return;
          }
          String typeText = payload.path("type").asText("");
          if (!TelemetryType.EVENT_VIEW.name().equals(typeText)
              && !TelemetryType.PAGE_VIEW.name().equals(typeText)) {
            return;
          }
          UUID eventoId = UUID.fromString(eventoText);
          Instant ts = parseInstant(payload.path("ts").asText(null), occurredAt);
          upsertMetric(conn, MinuteWindow.truncate(ts), eventoId, MetricType.VISUALIZACOES, 1L);
        });
  }

  @Transactional
  public void recordOrderCreated(UUID eventId, Instant occurredAt, JsonNode payload) {
    applyIdempotent(
        eventId,
        conn -> {
          UUID eventoId = UUID.fromString(payload.required("eventoId").asText());
          upsertMetric(
              conn, MinuteWindow.truncate(occurredAt), eventoId, MetricType.PEDIDOS_CRIADOS, 1L);
        });
  }

  @Transactional
  public void recordOrderPaid(UUID eventId, Instant occurredAt, JsonNode payload) {
    applyIdempotent(
        eventId,
        conn -> {
          UUID eventoId = UUID.fromString(payload.required("eventoId").asText());
          Instant ts = parseInstant(payload.path("pagoEm").asText(null), occurredAt);
          Instant window = MinuteWindow.truncate(ts);
          upsertMetric(conn, window, eventoId, MetricType.PEDIDOS_PAGOS, 1L);
          long total = payload.path("total").asLong(0L);
          if (total != 0L) {
            upsertMetric(conn, window, eventoId, MetricType.RECEITA_CENTAVOS, total);
          }
        });
  }

  @Transactional
  public void recordOrderExpired(UUID eventId, Instant occurredAt, JsonNode payload) {
    applyIdempotent(
        eventId,
        conn -> {
          UUID eventoId = UUID.fromString(payload.required("eventoId").asText());
          upsertMetric(
              conn, MinuteWindow.truncate(occurredAt), eventoId, MetricType.PEDIDOS_EXPIRADOS, 1L);
        });
  }

  @Transactional
  public void recordSeatsReserved(UUID eventId, Instant occurredAt, JsonNode payload) {
    applyIdempotent(
        eventId,
        conn -> {
          UUID eventoId = UUID.fromString(payload.required("eventoId").asText());
          int count = payload.path("assentos").size();
          if (count > 0) {
            upsertMetric(
                conn,
                MinuteWindow.truncate(occurredAt),
                eventoId,
                MetricType.ASSENTOS_RESERVADOS_LIQ,
                count);
          }
        });
  }

  @Transactional
  public void recordSeatsReleased(UUID eventId, Instant occurredAt, JsonNode payload) {
    applyIdempotent(
        eventId,
        conn -> {
          UUID eventoId = UUID.fromString(payload.required("eventoId").asText());
          int count = payload.path("assentoIds").size();
          if (count > 0) {
            upsertMetric(
                conn,
                MinuteWindow.truncate(occurredAt),
                eventoId,
                MetricType.ASSENTOS_RESERVADOS_LIQ,
                -count);
          }
        });
  }

  @Scheduled(fixedDelayString = "${analytics.window-flush-delay-ms:10000}")
  @Transactional
  public void flushClosedWindowsScheduled() {
    flushClosedWindows(Instant.now());
  }

  @Transactional
  public int flushClosedWindows(Instant now) {
    Instant currentWindow = MinuteWindow.truncate(now);
    List<Map<String, Object>> pending =
        db.queryForList(
            """
            SELECT DISTINCT m.janela, m.evento_id
            FROM metrica_agregada m
            WHERE m.janela < ?
              AND NOT EXISTS (
                SELECT 1 FROM janela_publicada p
                WHERE p.janela = m.janela AND p.evento_id = m.evento_id
              )
            ORDER BY m.janela ASC
            """,
            Timestamp.from(currentWindow));

    int published = 0;
    for (Map<String, Object> row : pending) {
      Instant janela = ((Timestamp) row.get("janela")).toInstant();
      UUID eventoId = (UUID) row.get("evento_id");
      List<Map<String, Object>> metrics =
          db.queryForList(
              "SELECT tipo, valor FROM metrica_agregada WHERE janela = ? AND evento_id = ?",
              Timestamp.from(janela),
              eventoId);
      Map<String, Long> valores = new LinkedHashMap<>();
      for (Map<String, Object> m : metrics) {
        valores.put((String) m.get("tipo"), ((Number) m.get("valor")).longValue());
      }
      Map<String, Object> payload = new LinkedHashMap<>();
      payload.put("eventoId", eventoId);
      payload.put("janela", janela.toString());
      payload.put("valores", valores);
      UUID eventId = UUID.randomUUID();
      String envelope = serializeEnvelope(eventId, "analytics.metrics", now, eventoId, 1, payload);
      db.execute(
          (ConnectionCallback<Void>)
              conn -> {
                try {
                  outbox.append(
                      conn, new Outbox.Event(eventId, "analytics.metrics", eventoId, envelope));
                } catch (SQLException ex) {
                  throw new IllegalStateException(
                      "Falha ao registrar analytics.metrics na outbox", ex);
                }
                return null;
              });
      db.update(
          "INSERT INTO janela_publicada(janela, evento_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
          Timestamp.from(janela),
          eventoId);
      published++;
    }
    return published;
  }

  public WindowAggregator.EventSummary getEventSummary(UUID eventId, int minutes) {
    int safeMinutes = Math.max(1, Math.min(minutes, 1440));
    Instant since = MinuteWindow.truncate(Instant.now().minus(safeMinutes, ChronoUnit.MINUTES));
    List<WindowAggregator.MetricDelta> rows =
        db.query(
            """
            SELECT janela, evento_id, tipo, valor
            FROM metrica_agregada
            WHERE evento_id = ? AND janela >= ?
            ORDER BY janela ASC
            """,
            (rs, rowNum) ->
                new WindowAggregator.MetricDelta(
                    rs.getTimestamp("janela").toInstant(),
                    rs.getObject("evento_id", UUID.class),
                    MetricType.valueOf(rs.getString("tipo")),
                    rs.getLong("valor")),
            eventId,
            Timestamp.from(since));
    long capacity = inventory.getEventCapacity(eventId);
    return aggregator.summarizeEvent(eventId, rows, capacity);
  }

  public WindowAggregator.OverviewSummary getOverview(int minutes) {
    int safeMinutes = Math.max(1, Math.min(minutes, 1440));
    Instant since = MinuteWindow.truncate(Instant.now().minus(safeMinutes, ChronoUnit.MINUTES));
    List<WindowAggregator.MetricDelta> rows =
        db.query(
            """
            SELECT janela, evento_id, tipo, valor
            FROM metrica_agregada
            WHERE janela >= ?
            ORDER BY janela ASC
            """,
            (rs, rowNum) ->
                new WindowAggregator.MetricDelta(
                    rs.getTimestamp("janela").toInstant(),
                    rs.getObject("evento_id", UUID.class),
                    MetricType.valueOf(rs.getString("tipo")),
                    rs.getLong("valor")),
            Timestamp.from(since));
    return aggregator.summarizeOverview(rows, safeMinutes);
  }

  private void applyIdempotent(UUID eventId, ProcessedMessages.DatabaseEffect effect) {
    db.execute(
        (ConnectionCallback<Boolean>)
            conn -> {
              try {
                return processed.applyOnce(conn, CONSUMER_GROUP, eventId, effect);
              } catch (SQLException ex) {
                throw new IllegalStateException("Erro ao processar evento idempotente", ex);
              }
            });
  }

  private static void upsertMetric(
      Connection conn, Instant janela, UUID eventoId, MetricType tipo, long delta)
      throws SQLException {
    try (var stmt =
        conn.prepareStatement(
            """
            INSERT INTO metrica_agregada(janela, evento_id, tipo, valor)
            VALUES (?, ?, ?, ?)
            ON CONFLICT (janela, evento_id, tipo)
            DO UPDATE SET valor = metrica_agregada.valor + EXCLUDED.valor, atualizado_em = now()
            """)) {
      stmt.setTimestamp(1, Timestamp.from(janela));
      stmt.setObject(2, eventoId);
      stmt.setString(3, tipo.name());
      stmt.setLong(4, delta);
      stmt.executeUpdate();
    }
  }

  private static Instant parseInstant(String text, Instant fallback) {
    if (text == null || text.isBlank() || "null".equals(text)) {
      return fallback;
    }
    return Instant.parse(text);
  }

  private String serializeEnvelope(
      UUID eventId,
      String eventType,
      Instant occurredAt,
      UUID aggregateId,
      int version,
      Map<String, Object> payload) {
    try {
      Map<String, Object> envelope = new LinkedHashMap<>();
      envelope.put("eventId", eventId);
      envelope.put("eventType", eventType);
      envelope.put("occurredAt", occurredAt.toString());
      envelope.put("aggregateId", aggregateId);
      envelope.put("version", version);
      envelope.put("payload", payload);
      return json.writeValueAsString(envelope);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Falha ao serializar envelope Kafka", ex);
    }
  }
}
