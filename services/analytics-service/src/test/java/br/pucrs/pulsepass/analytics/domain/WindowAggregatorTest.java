package br.pucrs.pulsepass.analytics.domain;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WindowAggregatorTest {
  private final WindowAggregator aggregator = new WindowAggregator();

  @Test
  void truncatesTimestampsToOneMinuteTumblingWindows() {
    UUID eventId = UUID.randomUUID();
    Instant t1 = Instant.parse("2026-11-20T18:30:12Z");
    Instant t2 = Instant.parse("2026-11-20T18:30:59Z");
    Instant t3 = Instant.parse("2026-11-20T18:31:00Z");

    var result =
        aggregator.aggregate(
            List.of(
                new WindowAggregator.MetricDelta(t1, eventId, MetricType.VISUALIZACOES, 1),
                new WindowAggregator.MetricDelta(t2, eventId, MetricType.VISUALIZACOES, 2),
                new WindowAggregator.MetricDelta(t3, eventId, MetricType.PEDIDOS_PAGOS, 1),
                new WindowAggregator.MetricDelta(
                    t1, eventId, MetricType.ASSENTOS_RESERVADOS_LIQ, 3),
                new WindowAggregator.MetricDelta(
                    t2, eventId, MetricType.ASSENTOS_RESERVADOS_LIQ, -1)));

    assertEquals(2, result.size());
    var w1 =
        result.get(new WindowAggregator.WindowKey(Instant.parse("2026-11-20T18:30:00Z"), eventId));
    assertEquals(3L, w1.get(MetricType.VISUALIZACOES));
    assertEquals(2L, w1.get(MetricType.ASSENTOS_RESERVADOS_LIQ));
    var w2 =
        result.get(new WindowAggregator.WindowKey(Instant.parse("2026-11-20T18:31:00Z"), eventId));
    assertEquals(1L, w2.get(MetricType.PEDIDOS_PAGOS));
  }

  @Test
  void summarizesEventConversionOccupancyAndSeries() {
    UUID eventId = UUID.randomUUID();
    Instant m1 = Instant.parse("2026-11-20T18:30:00Z");
    Instant m2 = Instant.parse("2026-11-20T18:31:00Z");

    var summary =
        aggregator.summarizeEvent(
            eventId,
            List.of(
                new WindowAggregator.MetricDelta(m1, eventId, MetricType.VISUALIZACOES, 10),
                new WindowAggregator.MetricDelta(m1, eventId, MetricType.PEDIDOS_CRIADOS, 4),
                new WindowAggregator.MetricDelta(m2, eventId, MetricType.PEDIDOS_PAGOS, 2),
                new WindowAggregator.MetricDelta(m2, eventId, MetricType.RECEITA_CENTAVOS, 30000),
                new WindowAggregator.MetricDelta(
                    m2, eventId, MetricType.ASSENTOS_RESERVADOS_LIQ, 5)),
            100);

    assertEquals(2L, summary.vendidos());
    assertEquals(30000L, summary.receitaCentavos());
    assertEquals(5.0, summary.ocupacaoPct());
    assertEquals(0.2, summary.conversao());
    assertEquals(2, summary.serie().size());
  }

  @Test
  void summarizesOverviewTotalsAndOrdersPerMinute() {
    UUID eventId = UUID.randomUUID();
    Instant m1 = Instant.parse("2026-11-20T18:30:00Z");

    var overview =
        aggregator.summarizeOverview(
            List.of(
                new WindowAggregator.MetricDelta(m1, eventId, MetricType.PEDIDOS_CRIADOS, 30),
                new WindowAggregator.MetricDelta(m1, eventId, MetricType.PEDIDOS_PAGOS, 20),
                new WindowAggregator.MetricDelta(m1, eventId, MetricType.PEDIDOS_EXPIRADOS, 5),
                new WindowAggregator.MetricDelta(m1, eventId, MetricType.RECEITA_CENTAVOS, 150000)),
            60);

    assertEquals(0.5, overview.pedidosPorMinuto());
    assertEquals(30L, overview.pedidosCriados());
    assertEquals(20L, overview.pedidosPagos());
    assertEquals(5L, overview.pedidosExpirados());
    assertEquals(150000L, overview.receitaCentavos());
  }

  @Test
  void validatesTelemetryEventAndMinuteWindowInputs() {
    UUID sessionId = UUID.randomUUID();
    Instant now = Instant.now();
    assertThrows(
        IllegalArgumentException.class,
        () -> new TelemetryEvent(null, TelemetryType.PAGE_VIEW, null, now));
    assertThrows(
        IllegalArgumentException.class, () -> new TelemetryEvent(sessionId, null, null, now));
    assertThrows(
        IllegalArgumentException.class,
        () -> new TelemetryEvent(sessionId, TelemetryType.PAGE_VIEW, null, null));
    assertThrows(IllegalArgumentException.class, () -> MinuteWindow.truncate(null));
    var valid = new TelemetryEvent(sessionId, TelemetryType.EVENT_VIEW, UUID.randomUUID(), now);
    assertEquals(sessionId, valid.sessionId());
  }
}
