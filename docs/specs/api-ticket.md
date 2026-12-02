# ticket-service (`/api/tickets`)

Banco `tickets`. Pacote `br.pucrs.pulsepass.ticket` (adapter.in, application, domain, adapter.out). Reutiliza `libs/messaging-lib` (Outbox, ProcessedMessages, KafkaRetries, DomainEvents) e `libs/security-lib`.

## Consumo: `order.paid` (grupo `ticket-service`)
Na MESMA transação: inserir em `processed_message`, criar um `Ingresso` por item do pedido (único por `pedidoId + assentoId`), gerar `token` do QR e gravar `ticket.issued` na outbox (um evento por pedido: `{pedidoId, usuarioId, eventoId, ingressoIds}`). Repetir o mesmo `eventId` não cria nada. PDF e e-mail são gerados de forma assíncrona depois do commit (um worker lê ingressos sem PDF/sem notificação); falha no PDF/e-mail não desfaz o ingresso e é repetida (máx. 5 tentativas, depois fica em erro visível em log e na tabela).
Se faltar dado no payload do evento (nome do evento, data, local, e-mail do cliente), usar `payload` de `order.paid`; se o contrato precisar crescer, ampliar `order.paid` com `version: 2` retrocompatível e documentar em `kafka-topics.md`.

## Modelo
`Ingresso(id, pedidoId, usuarioId, eventoId, assentoId, setorNome, fileira, numero, titularEmail, token, status EMITIDO|UTILIZADO, emitidoEm, utilizadoEm, pdf bytea ou caminho, tentativasPdf)`
`Notificacao(id, pedidoId, canal EMAIL, status PENDENTE|ENVIADA|ERRO, tentativas, enviadaEm)`

## QR Code e PDF
- `token` = `base64url(ingressoId) + "." + base64url(HMAC-SHA256(ingressoId + "|" + emitidoEm, segredo))`. Segredo em variável de ambiente `TICKET_SIGNING_SECRET` (nunca no repositório; valor de demo no `.env.example`).
- PDF (OpenPDF ou PDFBox + ZXing para o QR): nome do evento, data/local, setor, fileira e número, titular, código curto, QR com o token e **carimbo de tempo da emissão** (UTC, formato ISO). Layout simples no estilo do DESIGN.md (pode ser claro para impressão).

## Endpoints
| Método e caminho | Role | Descrição |
|---|---|---|
| GET `/tickets` | CLIENTE | Lista meus ingressos `[{id, eventoNome, dataHora, setor, fileira, numero, status}]` |
| GET `/tickets/{id}/pdf` | CLIENTE (dono) | `application/pdf`; 404 se não for dono; 409 se o PDF ainda não foi gerado (`Retry-After: 2`) |
| POST `/tickets/validate` | OPERADOR | Corpo `{ "token": "..." }`. 200 `{valido:true, ingressoId, evento, setor, fileira, numero}` e marca UTILIZADO; 409 `{valido:false, motivo:"JA_UTILIZADO", utilizadoEm}`; 422 token adulterado/inválido (assinatura); 404 ingresso inexistente |

Validação é atômica: `UPDATE ingresso SET status='UTILIZADO' WHERE id=? AND status='EMITIDO'`; duas leituras simultâneas do mesmo QR, só uma vence.

## E-mail (US-503)
Spring Mail para `mailhog:1025` (UI em `:8025`). Assunto "Seu ingresso PulsePass", corpo em pt-BR com resumo do pedido e PDFs anexos. Registra `Notificacao`. O compose ganha o serviço `mailhog`.

## Gateway
Rota `/api/tickets/**` -> `ticket-service`; `/tickets/validate` exige role OPERADOR.

## Eventos
Consome `order.paid`. Publica `ticket.issued` (chave `pedidoId`). O realtime-service encaminha `ticket.issued` e `order.paid` ao dono do pedido.
