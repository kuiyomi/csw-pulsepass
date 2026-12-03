package br.pucrs.pulsepass.analytics;

import br.pucrs.pulsepass.messaging.DomainEvents;
import br.pucrs.pulsepass.messaging.KafkaRetries;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@Import({DomainEvents.class, KafkaRetries.class})
public class AnalyticsServiceApplication {
  public static void main(String[] args) {
    SpringApplication.run(AnalyticsServiceApplication.class, args);
  }
}
