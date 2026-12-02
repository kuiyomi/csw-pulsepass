# Critérios de aceite do R2

- **US-106** Dado um ADMIN, quando consulta a auditoria com filtros de ator, ação e período, então vê as aprovações e rejeições com autor e instante; CLIENTE recebe 403.
- **US-206** Dado um evento com `vendasAbremEm` no futuro, então aparece como "Em breve" e a reserva responde 409 `VENDAS_NAO_ABERTAS`; após o instante, a reserva funciona sem intervenção.
- **US-306** Dado carga de leitura do catálogo concorrente a reservas, então p95 do `GET /events` < 200 ms e a taxa de sucesso de reservas não cai mais de 10% em relação ao cenário sem leitura (k6).
- **US-407** Dado um pedido RESERVADO, quando o cliente cancela, então o pedido vira EXPIRADO (motivo CANCELADO_PELO_CLIENTE), os assentos voltam a LIVRE, o mapa dos demais atualiza em tempo real; cancelar pedido PAGO responde 409; repetir o cancelamento é idempotente.
- **US-408** Dado um cliente com pedidos, então vê só os seus, paginados e filtráveis por status.
- **US-501** Dado `order.paid` entregue 3 vezes, então existe exatamente um ingresso por assento e um evento `ticket.issued`.
- **US-502** Dado um pedido pago, então o cliente baixa um PDF com evento, setor/fileira/número, QR e carimbo de tempo da emissão.
- **US-503** Dado um pedido pago, então um e-mail com o comprovante e o PDF chega ao MailHog; falha de SMTP é repetida sem duplicar o ingresso.
- **US-504** Dado a tela de checkout aberta, quando o pagamento é confirmado, então a tela passa a "Pago/Ingresso emitido" em até 3 s sem recarregar.
- **US-505** Dado um QR válido, quando o operador lê, então 200 "Ingresso válido" e o ingresso fica UTILIZADO; segunda leitura (inclusive simultânea) resulta em 409 "já utilizado" e exatamente uma leitura é válida; token adulterado resulta em 422.
- **US-601** Dado navegação e compras, então eventos chegam ao Kafka, são agregados por minuto e ficam consultáveis; o mesmo evento repetido não duplica contagem.
- **US-602** Dado um organizador dono do evento, então vê vendas, receita, ocupação e conversão atualizando em tempo real; organizador de outro evento recebe 403.
- **US-603** Dado operador ou admin, então vê latência p95, taxa de erros, lag de consumidores, outbox pendente e DLT no Grafana e os totais principais na SPA.
- **US-705** Dado 2000 usuários virtuais disputando 100 assentos, então vendidos <= 100, nenhum assento duplicado e p95 < 800 ms (resultado registrado em `docs/load-testing.md`).
