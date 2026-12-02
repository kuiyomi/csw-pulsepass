package br.pucrs.pulsepass.ticket.domain;

public class InvalidTicketTokenException extends RuntimeException {
    public InvalidTicketTokenException(String message) {
        super(message);
    }
}
