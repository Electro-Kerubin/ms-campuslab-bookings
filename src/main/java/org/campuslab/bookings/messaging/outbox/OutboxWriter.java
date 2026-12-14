package org.campuslab.bookings.messaging.outbox;

import org.campuslab.bookings.messaging.producer.EventEnvelope;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * Anota un mensaje para publicarlo después. Se llama dentro de la transacción de la reserva: si esta se deshace, el
 * mensaje desaparece con ella. El JSON se genera con los mismos serializadores que se usaban para enviar directo.
 */
@Component
public class OutboxWriter {

    private final OutboxRepository repository;
    private final JsonSerializer<Object> kafkaSerializer = new JsonSerializer<>().noTypeInfo();
    private final Jackson2JsonMessageConverter rabbitConverter = new Jackson2JsonMessageConverter();

    public OutboxWriter(OutboxRepository repository) {
        this.repository = repository;
    }

    public void kafka(String topic, String key, EventEnvelope<?> envelope) {
        byte[] json = kafkaSerializer.serialize(topic, envelope);
        save(OutboxMessage.Channel.KAFKA, topic, key, json);
    }

    public void rabbit(String exchange, String routingKey, EventEnvelope<?> envelope) {
        byte[] json = rabbitConverter.toMessage(envelope, new MessageProperties()).getBody();
        save(OutboxMessage.Channel.RABBIT, exchange, routingKey, json);
    }

    private void save(OutboxMessage.Channel channel, String destination, String routingKey, byte[] json) {
        repository.save(OutboxMessage.builder()
                .channel(channel)
                .destination(destination)
                .routingKey(routingKey)
                .payload(new String(json, StandardCharsets.UTF_8))
                .createdAt(Instant.now())
                .build());
    }
}
