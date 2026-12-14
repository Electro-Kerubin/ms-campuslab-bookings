package org.campuslab.bookings.messaging.outbox;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Un mensaje solo se marca como enviado si el broker lo recibió; un broker caído no detiene al otro. */
@SuppressWarnings("unchecked")
class OutboxRelayTest {

    private final OutboxRepository repository = mock(OutboxRepository.class);
    private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final OutboxRelay relay = new OutboxRelay(repository, rabbit, kafka);

    @Test
    void siKafkaFallaSusMensajesQuedanPendientesEnOrdenYRabbitSigue() {
        OutboxMessage first = message(1L, OutboxMessage.Channel.KAFKA);
        OutboxMessage second = message(2L, OutboxMessage.Channel.KAFKA);
        OutboxMessage command = message(3L, OutboxMessage.Channel.RABBIT);
        when(repository.findTop50BySentAtIsNullOrderByIdAsc()).thenReturn(List.of(first, second, command));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(
                CompletableFuture.<SendResult<String, String>>failedFuture(new IllegalStateException("sin líder")));

        relay.publishPending();

        assertThat(first.getSentAt()).isNull();
        assertThat(first.getAttempts()).isEqualTo(1);
        assertThat(first.getLastError()).contains("sin líder");
        assertThat(second.getAttempts()).isZero();          // no se adelanta al primero
        assertThat(command.getSentAt()).isNotNull();
        verify(kafka, times(1)).send(any(ProducerRecord.class));
    }

    @Test
    void alConfirmarElBrokerSeMarcaComoEnviado() {
        OutboxMessage event = message(1L, OutboxMessage.Channel.KAFKA);
        when(repository.findTop50BySentAtIsNullOrderByIdAsc()).thenReturn(List.of(event));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));

        relay.publishPending();

        assertThat(event.getSentAt()).isNotNull();
        verify(repository).save(event);
    }

    private static OutboxMessage message(Long id, OutboxMessage.Channel channel) {
        return OutboxMessage.builder().id(id).channel(channel).destination("destino").routingKey("clave")
                .payload("{\"type\":\"X\",\"eventId\":\"e-" + id + "\"}").createdAt(Instant.now()).build();
    }
}
