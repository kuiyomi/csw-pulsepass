package br.pucrs.pulsepass.analytics.domain;

import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

public final class WindowAggregator {
  public record MetricDelta(Instant janela, UUID eventoId, MetricType tipo, long delta) {}

  public record WindowKey(Instant janela, UUID eventoId) implements Comparable<WindowKey> {
    @Override
    public int compareTo(WindowKey other) {
      int cmp = this.janela.compareTo(other.janela);
      return cmp != 0 ? cmp : this.eventoId.compareTo(other.eventoId);
    }
  }

  public record WindowPoint(Instant janela, Map<MetricType, Long> valores) {}

  public record EventSummary(
      UUID eventoId,
      long vendidos,
      long receitaCentavos,
      double ocupacaoPct,
      double conversao,
      long visualizacoes,
      long pedidosCriados,
      long pedidosPagos,
      long pedidosExpirados,
      long assentosReservadosLiq,
      List<WindowPoint> serie) {}

  public record OverviewSummary(
      double pedidosPorMinuto,
      long pedidosCriados,
      long pedidosPagos,
      long pedidosExpirados,
      long receitaCentavos) {}

  public Map<WindowKey, Map<MetricType, Long>> aggregate(List<MetricDelta> deltas) {
    Map<WindowKey, Map<MetricType, Long>> result = new TreeMap<>();
    for (MetricDelta d : deltas) {
      WindowKey key = new WindowKey(MinuteWindow.truncate(d.janela()), d.eventoId());
      result
          .computeIfAbsent(key, ignored -> new EnumMap<>(MetricType.class))
          .merge(d.tipo(), d.delta(), Long::sum);
    }
    return result;
  }

  public EventSummary summarizeEvent(UUID eventoId, List<MetricDelta> entries, long totalCapacity) {
    Map<Instant, Map<MetricType, Long>> byMinute = new TreeMap<>();
    Map<MetricType, Long> totals = new EnumMap<>(MetricType.class);
    for (MetricDelta entry : entries) {
      Instant minute = MinuteWindow.truncate(entry.janela());
      byMinute
          .computeIfAbsent(minute, ignored -> new EnumMap<>(MetricType.class))
          .merge(entry.tipo(), entry.delta(), Long::sum);
      totals.merge(entry.tipo(), entry.delta(), Long::sum);
    }
    List<WindowPoint> serie =
        byMinute.entrySet().stream()
            .map(e -> new WindowPoint(e.getKey(), new LinkedHashMap<>(e.getValue())))
            .toList();
    long visualizacoes = totals.getOrDefault(MetricType.VISUALIZACOES, 0L);
    long pedidosCriados = totals.getOrDefault(MetricType.PEDIDOS_CRIADOS, 0L);
    long pedidosPagos = totals.getOrDefault(MetricType.PEDIDOS_PAGOS, 0L);
    long pedidosExpirados = totals.getOrDefault(MetricType.PEDIDOS_EXPIRADOS, 0L);
    long receitaCentavos = totals.getOrDefault(MetricType.RECEITA_CENTAVOS, 0L);
    long assentosLiq = totals.getOrDefault(MetricType.ASSENTOS_RESERVADOS_LIQ, 0L);
    long occupied = Math.max(0L, assentosLiq);
    double ocupacaoPct =
        totalCapacity > 0
            ? Math.min(100.0, Math.round(occupied * 10000.0 / totalCapacity) / 100.0)
            : 0.0;
    double conversao =
        visualizacoes > 0 ? Math.round(pedidosPagos * 10000.0 / visualizacoes) / 10000.0 : 0.0;
    return new EventSummary(
        eventoId,
        pedidosPagos,
        receitaCentavos,
        ocupacaoPct,
        conversao,
        visualizacoes,
        pedidosCriados,
        pedidosPagos,
        pedidosExpirados,
        assentosLiq,
        serie);
  }

  public OverviewSummary summarizeOverview(List<MetricDelta> entries, int windowMinutes) {
    Map<MetricType, Long> totals = new EnumMap<>(MetricType.class);
    for (MetricDelta entry : entries) {
      totals.merge(entry.tipo(), entry.delta(), Long::sum);
    }
    long criados = totals.getOrDefault(MetricType.PEDIDOS_CRIADOS, 0L);
    long pagos = totals.getOrDefault(MetricType.PEDIDOS_PAGOS, 0L);
    long expirados = totals.getOrDefault(MetricType.PEDIDOS_EXPIRADOS, 0L);
    long receita = totals.getOrDefault(MetricType.RECEITA_CENTAVOS, 0L);
    int minutes = Math.max(1, windowMinutes);
    double pedidosPorMinuto = Math.round(criados * 100.0 / minutes) / 100.0;
    return new OverviewSummary(pedidosPorMinuto, criados, pagos, expirados, receita);
  }
}
