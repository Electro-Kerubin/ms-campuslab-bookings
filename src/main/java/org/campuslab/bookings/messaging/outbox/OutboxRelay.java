package org.campuslab.bookings.messaging.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Publica lo pendiente del outbox, en orden, y solo lo marca como enviado cuando el broker lo confirma. Si un broker
 * falla, sus mensajes esperan al siguiente ciclo (sin adelantar los posteriores); el otro broker sigue funcionando.
 * La entrega es "al menos una vez": los consumidores descartan duplicados por eventId.
 */
@Component
@Slf4j
public class OutboxRelay {

    private static final long CONFIRM_TIMEOUT_MS = 10_000;
    private static final Duration KEEP_SENT = Duration.ofDays(7);

    private final OutboxRepository repository;
    private final RabbitTemplate rabbitTemplate;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final DefaultKafkaProducerFactory<String, String> ownFactory;
    private final ObjectMapper mapper = new ObjectMapper();

    // El JSON ya viene armado: se envía como texto, con la misma configuración (acks, idempotencia) del productor
    @Autowired
    public OutboxRelay(OutboxRepository repository, RabbitTemplate rabbitTemplate,
                       ProducerFactory<?, ?> producerFactory) {
        this.repository = repository;
        this.rabbitTemplate = rabbitTemplate;
        this.ownFactory = new DefaultKafkaProducerFactory<>(producerFactory.getConfigurationProperties(),
                new StringSerializer(), new StringSerializer());
        this.kafkaTemplate = new KafkaTemplate<>(ownFactory);
    }

    OutboxRelay(OutboxRepository repository, RabbitTemplate rabbitTemplate, KafkaTemplate<String, String> kafkaTemplate) {
        this.repository = repository;
        this.rabbitTemplate = rabbitTemplate;
        this.kafkaTemplate = kafkaTemplate;
        this.ownFactory = null;
    }

    @Scheduled(fixedDelayString = "${campuslab.outbox.delay-ms:1000}")
    public void publishPending() {
        Set<OutboxMessage.Channel> blocked = EnumSet.noneOf(OutboxMessage.Channel.class);
        for (OutboxMessage message : repository.findTop50BySentAtIsNullOrderByIdAsc()) {
            if (blocked.contains(message.getChannel())) continue;
            try {
                if (message.getChannel() == OutboxMessage.Channel.KAFKA) {
                    sendKafka(message);
                } else {
                    sendRabbit(message);
                }
                message.setSentAt(Instant.now());
                message.setLastError(null);
                log.info("Outbox {}: publicado en {} ({})", message.getId(), message.getDestination(),
                        message.getRoutingKey());
            } catch (Exception ex) {
                if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
                blocked.add(message.getChannel());
                message.setAttempts(message.getAttempts() + 1);
                message.setLastError(ex.getMessage());
                log.warn("Outbox {}: no se pudo publicar en {} (intento {}), se reintentará: {}",
                        message.getId(), message.getDestination(), message.getAttempts(), ex.getMessage());
            }
            repository.save(message);
        }
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1H")
    public void purgeSent() {
        repository.deleteBySentAtBefore(Instant.now().minus(KEEP_SENT));
    }

    private void sendKafka(OutboxMessage message) throws Exception {
        ProducerRecord<String, String> record =
                new ProducerRecord<>(message.getDestination(), message.getRoutingKey(), message.getPayload());
        JsonNode envelope = mapper.readTree(message.getPayload());
        addHeader(record, "eventType", envelope.path("type"));
        addHeader(record, "eventId", envelope.path("eventId"));
        addHeader(record, "traceId", envelope.path("traceId"));
        addHeader(record, "correlationId", envelope.path("correlationId"));
        kafkaTemplate.send(record).get(CONFIRM_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    private void sendRabbit(OutboxMessage message) {
        Message amqp = MessageBuilder.withBody(message.getPayload().getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setContentEncoding(StandardCharsets.UTF_8.name())
                .build();
        rabbitTemplate.invoke(operations -> {
            operations.send(message.getDestination(), message.getRoutingKey(), amqp);
            operations.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MS);
            return null;
        });
    }

    private static void addHeader(ProducerRecord<String, String> record, String name, JsonNode value) {
        if (value.isTextual()) {
            record.headers().add(name, value.asText().getBytes(StandardCharsets.UTF_8));
        }
    }

    @PreDestroy
    void close() {
        if (ownFactory != null) ownFactory.destroy();
    }
}
