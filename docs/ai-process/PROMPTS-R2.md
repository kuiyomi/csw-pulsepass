# Prompts do R2 (Pacote 4) para o Antigravity CLI (`agy`)

Estado de partida: R1 integrado por Lucas Albuquerque com Codex (registrado no LOG.md). A partir daqui o desenvolvimento é conduzido com o `agy` e cada sessão deve ser registrada com a ferramenta realmente usada.
Regra: um prompt = uma branch (a partir de `develop`) = um PR. Sessão nova do `agy` por prompt. Antes de cada um: `git checkout develop && git pull && git checkout -b feature/<nome>`.
Depois: rodar o teste indicado, olhar o diff, colar o resumo no `LOG.md` (ferramenta: Antigravity CLI), abrir PR, merge por squash.
Todos os prompts herdam o `AGENTS.md`. Se o agente propuser algo fora das specs, responda: "Pare. Siga docs/specs ou liste a dúvida."
Convenção do código existente: pacotes `br.pucrs.pulsepass.<servico>`, `libs/messaging-lib` (Outbox, ProcessedMessages, KafkaRetries, DomainEvents) e `libs/security-lib`; migrations Flyway `V<N>__nome.sql`. Siga o estilo já presente nos serviços inventory e order.

Ordem: Q0 -> Q1 -> Q2 -> Q3 -> Q4 -> Q5 -> Q6a..e -> Q7 -> Q8 (Q3 e Q4 podem ser trocados de ordem).

---
## Q0 - Qualidade e CI (branch feature/infra-quality)  [US-702, 703]
```
Leia AGENTS.md, docs/specs/scope-r2.md e .github/workflows/ci.yml. Sem mudar regras de negócio: 1) adicione JaCoCo ao parent pom com gate de cobertura >= 70% (LINE) para os pacotes ..domain.. de order-service, iam-admin-service, inventory-service e ticket-service; se algum domínio hoje estiver abaixo, ESCREVA os testes unitários que faltam (transições de estado, regras de preço, decisão de organizador, regras de assento) em vez de baixar o limite. 2) Spotless (google-java-format ou palantir, o que compilar sem reformatar o repositório inteiro: use ratchetFrom ou aplique-o uma vez em um commit separado) e ESLint+Prettier no frontend. 3) No ci.yml, jobs separados: lint, test-unit (com gate JaCoCo), integracao, frontend (build + testes), secrets-scan (gitleaks) e compose, e dispare também em push para develop. 4) .github/pull_request_template.md. Rode ./mvnw -q verify no final.
```
## Q1 - ticket-service: emissão, PDF, QR e validação (branch feature/ticket-core)  [US-501, 502, 505]
```
Leia AGENTS.md, as skills outbox-pattern e idempotent-consumer, docs/specs/api-ticket.md, api-r2-extensions.md (order.paid v2) e acceptance-r2.md. Implemente o ticket-service seguindo o estilo do order-service e reutilizando libs/messaging-lib: migrations Flyway, consumidor idempotente de order.paid (criação dos ingressos + processed_message + outbox ticket.issued na MESMA transação), TicketStatus com transições (EMITIDO -> UTILIZADO atômico por UPDATE condicional), assinatura HMAC do token do QR (segredo TICKET_SIGNING_SECRET no .env.example), geração do PDF com QR (ZXing) e carimbo de tempo, worker assíncrono de PDF, GET /tickets, GET /tickets/{id}/pdf e POST /tickets/validate. Ajuste o order-service para incluir eventoNome, dataHora, local e titularEmail no order.paid (versão 2). Adicione as rotas no api-gateway e o banco/variáveis no docker-compose. ESCREVA PRIMEIRO os testes: order.paid 3x gera 1 ingresso por assento; validação concorrente do mesmo QR (50 threads, exatamente 1 válida); token adulterado = 422; cobertura de domínio >= 70%. Use Testcontainers (PostgreSQL e Kafka reais) nos de integração.
```
## Q2 - E-mail e tempo real do pagamento (branch feature/ticket-notify)  [US-503, 504]
```
Leia AGENTS.md, docs/specs/api-ticket.md (seção E-mail), api-r2-extensions.md (realtime-service) e api-realtime.md. 1) Adicione o MailHog ao docker-compose (SMTP 1025, UI 8025) e o envio do e-mail com comprovante e PDF anexo no ticket-service (Spring Mail, registro em Notificacao, até 5 tentativas, sem duplicar ingresso). 2) No realtime-service consuma order.paid e ticket.issued e publique ORDER_PAID e TICKET_ISSUED em /user/queue/orders, com consumo idempotente e autenticação JWT já existente. Testes de integração: e-mail chega ao MailHog (Testcontainers GenericContainer) e mensagem STOMP é recebida pelo dono do pedido.
```
## Q3 - Pedidos, auditoria e abertura de vendas (branch feature/order-extras)  [US-407, 408, 106, 206]
```
Leia AGENTS.md, docs/specs/api-r2-extensions.md, order-state-machine.md e acceptance-r2.md. Implemente: POST /orders/{id}/cancel idempotente (EXPIRADO com motivo CANCELADO_PELO_CLIENTE, libera a reserva, publica order.expired com motivo) e GET /orders paginado no order-service; GET /audit com filtros no iam-admin-service; vendasAbremEm no inventory-service (catálogo mostra EM_BREVE e a reserva responde 409 VENDAS_NAO_ABERTAS). Migrations Flyway. Escreva primeiro os testes de domínio (cancelar em cada estado) e de integração. Atualize docs/specs/api-*.md se algo divergir.
```
## Q4 - analytics-service (branch feature/analytics-core)  [US-601, 602]
```
Leia AGENTS.md, a skill idempotent-consumer, docs/specs/api-analytics.md, kafka-topics.md e acceptance-r2.md. Implemente o analytics-service: POST /telemetry (publica em telemetry.navigation sem outbox), consumidores idempotentes de telemetry.navigation, order.created, order.paid, order.expired, inventory.seats-reserved e inventory.seats-released, agregação em janelas de 1 minuto em metrica_agregada, publicação em analytics.metrics, GET /events/{id}/summary (organizador dono ou ADMIN) e GET /overview (OPERADOR/ADMIN). Rotas no gateway (telemetria pública com rate limit). Flyway, banco analytics no compose. Testes: agregação em janelas (unitário puro), evento repetido não duplica contagem e consumo Kafka real (Testcontainers).
```
## Q5 - Métricas operacionais e painel de tempo real (branch feature/observability)  [US-603, 602]
```
Leia AGENTS.md e docs/specs/api-analytics.md (seção Métricas operacionais). Habilite Micrometer/Prometheus em todos os serviços (/actuator/prometheus) com as métricas de negócio listadas, adicione prometheus, kafka-exporter e grafana ao docker-compose com datasource e dashboard provisionados em infra/grafana/ (latência p95, erros 5xx, lag de consumidores, outbox pendente, DLT, pedidos por status). No realtime-service consuma analytics.metrics e publique em /topic/events/{eventId}/metrics e /topic/ops/metrics. Não altere regras de negócio. Valide com docker compose up e liste as URLs.
```
## Q6 - Frontend R2 (cinco sessões; leia sempre AGENTS.md, docs/design/DESIGN.md, docs/mockups/ se existir e docs/specs/api-*.md)
```
Q6a (feature/front-tickets) [US-502, 503, 504]: tela "Meus ingressos" (lista, estado, botão Baixar PDF) e confirmação do checkout que atualiza sozinha ao receber ORDER_PAID/TICKET_ISSUED por STOMP, com fallback de consulta periódica.
Q6b (feature/front-operator) [US-505]: tela do operador para validar ingresso (colar/ler o token; aceitar leitura por câmera é opcional), resultado grande verde "Ingresso válido" ou vermelho "Ingresso inválido ou já utilizado", seguindo o DESIGN.md.
Q6c (feature/front-orders) [US-407, 408, 206]: histórico de pedidos com filtro por status, botão Cancelar com confirmação (e Idempotency-Key), rótulo "Em breve" no catálogo e no detalhe, campo "Abertura das vendas" no formulário do organizador.
Q6d (feature/front-dashboards) [US-602, 603, 106]: painel do organizador (vendas, receita, ocupação, conversão em tempo real) e do operador/admin (/overview + link do Grafana) e tela de auditoria do admin.
Q6e (feature/front-telemetry): enviar telemetria (PAGE_VIEW, EVENT_VIEW, SEAT_SELECT, CHECKOUT_START) em lote a cada 5 s e com sendBeacon.
Em todas: textos em pt-BR, Vitest + Testing Library para a lógica, e o build do frontend deve passar.
```
## Q7 - Carga e alta leitura (branch feature/load-test)  [US-705, 306]
```
Leia AGENTS.md, docs/specs/acceptance-r2.md (US-306 e US-705) e scripts/testar-compra.py. Crie infra/k6/flash-sale.js: setup cria e publica um evento com 100 assentos; 2000 VUs em rampa disputam esses assentos (cenário de reserva) enquanto outro cenário lê GET /events; thresholds p95 < 800 ms nas reservas, p95 < 200 ms na leitura do catálogo; no teardown consulte a API e FALHE se vendidos > 100 ou houver assento duplicado. Documente em docs/load-testing.md como rodar (k6 em Docker) e deixe um espaço para o resultado. Ajuste o cache do catálogo se a leitura estourar o limite (Cache-Control e Redis).
```
## Q8 - Documentação final (branch docs/pacote-4)
```
Leia AGENTS.md e docs/specs/*.md (não leia PDFs). Gere docs/pacote-4/divergencias.md comparando o código final com docs/specs e com os diagramas do Pacote 2 (serviços, tópicos, entidades, pipeline, endpoints extras como /confirm) e docs/pacote-4/estado-final.md (o que está pronto, limitações conhecidas, como rodar tudo). Atualize README e docs/c4/*.md (Mermaid) conforme o código. Não edite os PDFs.
```
