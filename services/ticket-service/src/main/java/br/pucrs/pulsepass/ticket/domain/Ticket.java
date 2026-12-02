package br.pucrs.pulsepass.ticket.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/** Entidade de domínio de ingresso emitido após confirmação de pagamento. */
public record Ticket(
        UUID id,
        UUID pedidoId,
        UUID usuarioId,
        UUID eventoId,
        UUID assentoId,
        String eventoNome,
        Instant dataHora,
        String localEvento,
        String setorNome,
        String fileira,
        Integer numero,
        String titularEmail,
        String token,
        TicketStatus status,
        Instant emitidoEm,
        Instant utilizadoEm) {

    public static Ticket issue(
            UUID pedidoId,
            UUID usuarioId,
            UUID eventoId,
            UUID assentoId,
            String eventoNome,
            Instant dataHora,
            String localEvento,
            String setorNome,
            String fileira,
            Integer numero,
            String titularEmail,
            Instant emitidoEm,
            String signingSecret) {
        Objects.requireNonNull(pedidoId, "pedidoId");
        Objects.requireNonNull(usuarioId, "usuarioId");
        Objects.requireNonNull(eventoId, "eventoId");
        Objects.requireNonNull(assentoId, "assentoId");
        Objects.requireNonNull(emitidoEm, "emitidoEm");
        if (signingSecret == null || signingSecret.isBlank()) {
            throw new IllegalArgumentException("Segredo de assinatura obrigatório.");
        }
        UUID id = UUID.randomUUID();
        Instant issuedAt = emitidoEm.truncatedTo(ChronoUnit.MILLIS);
        String token = TicketToken.sign(id, issuedAt, signingSecret);
        return new Ticket(
                id,
                pedidoId,
                usuarioId,
                eventoId,
                assentoId,
                eventoNome,
                dataHora,
                localEvento,
                setorNome,
                fileira,
                numero,
                titularEmail,
                token,
                TicketStatus.EMITIDO,
                issuedAt,
                null);
    }
}
