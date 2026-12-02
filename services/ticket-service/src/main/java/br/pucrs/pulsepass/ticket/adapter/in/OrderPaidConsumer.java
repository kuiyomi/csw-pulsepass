package br.pucrs.pulsepass.ticket.adapter.in;

import br.pucrs.pulsepass.ticket.application.TicketService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class OrderPaidConsumer {
    private final TicketService ticketService;
    private final ObjectMapper json;

    public OrderPaidConsumer(TicketService ticketService, ObjectMapper json) {
        this.ticketService = ticketService;
        this.json = json;
    }

    @KafkaListener(topics = "order.paid", groupId = TicketService.CONSUMER_GROUP)
    public void onOrderPaid(String message) {
        JsonNode envelope;
        try {
            envelope = json.readTree(message);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Envelope JSON inválido em order.paid", ex);
        }
        UUID eventId = UUID.fromString(envelope.required("eventId").asText());
        JsonNode payload = envelope.required("payload");
        ticketService.issueFromOrderPaid(eventId, payload);
    }
}
