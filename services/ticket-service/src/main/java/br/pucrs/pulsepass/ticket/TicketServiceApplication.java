package br.pucrs.pulsepass.ticket;

import br.pucrs.pulsepass.messaging.DomainEvents;
import br.pucrs.pulsepass.messaging.KafkaRetries;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@Import({DomainEvents.class, KafkaRetries.class})
@SpringBootApplication
public class TicketServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(TicketServiceApplication.class, args);
    }
}
