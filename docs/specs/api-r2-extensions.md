# Extensões de R2 em serviços existentes

## order-service
- **US-407** `POST /orders/{id}/cancel` (CLIENTE dono, Idempotency-Key). Só em `RESERVADO` (ou `CRIADO`): chama `DELETE /reservations/{id}` no inventory, move o pedido para `EXPIRADO` com `motivo=CANCELADO_PELO_CLIENTE` (mantém a máquina de estados do enunciado) e publica `order.expired` com `motivo`. `PAGO`: 409. Já `EXPIRADO`: 200 idempotente.
- **US-408** `GET /orders?page=0&size=20&status=` (CLIENTE: só os seus; ADMIN: filtro por `usuarioId`) -> `{itens:[{id,eventoNome,status,total,criadoEm,qtdIngressos}], pagina, total}`.
- `order.paid` passa a levar `eventoNome`, `dataHora`, `local`, `titularEmail` (versão 2 do evento, campos novos opcionais).

## iam-admin-service
- **US-106** `GET /audit?ator=&acao=&de=&ate=&page=` (ADMIN) -> registros de `AuditoriaRegistro` (aprovações, rejeições, logins administrativos relevantes).

## inventory-service
- **US-206** Evento ganha `vendasAbremEm` (opcional) no `POST /events`. Antes desse instante: `GET /events` mostra `disponibilidade:"EM_BREVE"` e `POST /reservations` responde 409 com `tipo=VENDAS_NAO_ABERTAS`. Após, abre automaticamente (sem job).
- **US-306** Leituras do catálogo (`GET /events`, `GET /events/{id}`) não tocam o banco quando o cache Redis está quente; invalidar o cache em publicação/alteração. Cabeçalhos `Cache-Control: public, max-age=5`. Critério medido no k6.

## realtime-service
Novos consumos: `order.paid` -> `/user/queue/orders {type:"ORDER_PAID"}`; `ticket.issued` -> `{type:"TICKET_ISSUED", ingressoIds}`; `analytics.metrics` -> destinos de métricas (ver api-analytics.md).

## api-gateway
Rotas novas: `/api/tickets/**`, `/api/analytics/**` (`POST /api/analytics/telemetry` público com rate limit).
