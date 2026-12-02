# analytics-service (`/api/analytics`) e observabilidade

Banco `analytics`. Pacote `br.pucrs.pulsepass.analytics`.

## Ingestão de navegação (US-601)
`POST /telemetry` (público, até 50 eventos por chamada, rate limit no gateway): `[{ "sessionId":"uuid", "type":"PAGE_VIEW|EVENT_VIEW|SEAT_SELECT|CHECKOUT_START", "eventoId":"uuid|null", "ts":"ISO" }]` -> 202. Publica direto em `telemetry.navigation` (chave `sessionId`), SEM outbox: perda eventual é aceitável (decisão AD-11 do Pacote 2). A SPA envia em lote a cada 5 s com `navigator.sendBeacon` ao sair.

## Consumo e agregação
Consumidores idempotentes (`processed_message`) de: `telemetry.navigation`, `order.created`, `order.paid`, `order.expired`, `inventory.seats-reserved`, `inventory.seats-released`.
Agregação em janelas de 1 minuto (tumbling) por `eventoId`, tabela `metrica_agregada(janela, eventoId, tipo, valor)`:
`VISUALIZACOES`, `PEDIDOS_CRIADOS`, `PEDIDOS_PAGOS`, `PEDIDOS_EXPIRADOS`, `RECEITA_CENTAVOS`, `ASSENTOS_RESERVADOS_LIQ` (reservados menos liberados). Conversão = pagos / visualizações do evento.
A cada fechamento de janela publica `analytics.metrics` (chave `eventoId`): `{eventoId, janela, valores:{...}}`.

## API
| Método e caminho | Role | Descrição |
|---|---|---|
| GET `/events/{id}/summary?minutes=60` | ORGANIZADOR (dono) ou ADMIN | Série por minuto + totais: vendidos, receita, ocupação %, conversão |
| GET `/overview` | OPERADOR ou ADMIN | Totais globais da última hora (pedidos/min, pagos, expirados, receita) |

O realtime-service consome `analytics.metrics` e publica em `/topic/events/{eventId}/metrics` e `/topic/ops/metrics`.

## Métricas operacionais e painel (US-603)
- Todos os serviços expõem `/actuator/prometheus` (Micrometer). Métricas de negócio: `pulsepass_orders_total{status}`, `pulsepass_outbox_pending`, `pulsepass_reservations_active`, `pulsepass_payment_latency_seconds`.
- Compose ganha `prometheus` (porta 9090, scrape de todos os serviços e do kafka-exporter para lag de consumidores) e `grafana` (porta 3000, datasource e dashboard provisionados em `infra/grafana/`): painéis de latência p95 HTTP por serviço, taxa de erros 5xx, lag dos consumidores, outbox pendente, DLT, pedidos por status.
- A SPA do operador/admin mostra os principais números via `/overview` e o link do Grafana.
