package br.pucrs.pulsepass.ticket.application;

import br.pucrs.pulsepass.ticket.domain.Ticket;

/** Porta de saída para geração do PDF do ingresso com QR Code. */
public interface TicketPdfGenerator {
  byte[] generate(Ticket ticket);
}
