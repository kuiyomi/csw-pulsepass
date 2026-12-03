# Escopo do Pacote 4 (R2, produto completo)

Estado de partida (22/11/2026): R1 integrado na `main`. `ticket-service` e `analytics-service` são esqueletos; o realtime só cobre assentos e expiração; frontend cobre login, catálogo, mapa, checkout e governança.

| Épico | Histórias R2 | Onde |
|---|---|---|
| E1 | US-106 consulta de auditoria | iam-admin-service, SPA admin |
| E2 | US-206 agendar abertura das vendas | inventory-service, SPA |
| E3 | US-306 catálogo de alta leitura sem degradar reservas | inventory-service, k6 |
| E4 | US-407 cancelar pedido, US-408 histórico | order-service, SPA |
| E5 | US-501 a 505 | ticket-service, realtime-service, SPA |
| E6 | US-601 a 603 | analytics-service, Prometheus, Grafana, SPA |
| E7 | US-705 carga (bônus) | infra/k6 |

Também no R2 (qualidade): gate de cobertura JaCoCo >= 70% no domínio, lint Java (Spotless), branch `develop` com proteção, relatórios 1 e 2 atualizados com o que foi construído.

## Definição de pronto do produto
1. Compra completa gera ingresso em PDF (QR + carimbo de tempo), e-mail no MailHog e atualização em tempo real da tela.
2. Operador valida o QR: primeira leitura válida, segunda inválida.
3. Painéis do organizador (vendas/ocupação) e do operador/admin (métricas operacionais) funcionando.
4. Cancelamento e histórico de pedidos funcionando.
5. Teste k6 mostra zero sobre-venda e p95 dentro do limite.
6. CI verde; `docker compose up -d --build` sobe tudo, incluindo MailHog, Prometheus e Grafana.
7. Tag `v1.0.0`; Pacotes 1 e 2 atualizados; `LOG.md` completo e fiel (ferramenta realmente usada em cada sessão).
