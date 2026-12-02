# Pendências R2 — Pacote 4

## Q1b — PDF do ingresso (`ticket-service`)
- **Campos `fileira` e `numero` em `order.paid.itens[]`**:
  - `ticket-service` já consome `fileira` e `numero` de cada item de `order.paid` e os imprime no PDF do ingresso (usando `-` como fallback quando ausentes).
  - Atualmente, `ReservationApi` no `inventory-service` retorna apenas `assentoId`, `setorId`, `setorNome` e `preco` ao reservar assentos, portanto `order-service` ainda não inclui `fileira` e `numero` nos itens de `order.paid`.
  - **Ação futura (fora do escopo de Q1b)**: incluir `s.row_label AS fileira, s.seat_number AS numero` na consulta de retorno de `ReservationApi` (`inventory-service`) para que `order.paid` traga automaticamente esses campos ao `ticket-service`.
