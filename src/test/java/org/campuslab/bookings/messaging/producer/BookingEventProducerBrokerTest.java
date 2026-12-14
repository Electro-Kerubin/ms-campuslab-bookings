package org.campuslab.bookings.messaging.producer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.campuslab.bookings.messaging.outbox.OutboxMessage;
import org.campuslab.bookings.messaging.outbox.OutboxRelay;
import org.campuslab.bookings.messaging.outbox.OutboxRepository;
import org.campuslab.bookings.messaging.outbox.OutboxWriter;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.ApplicationContext;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.campuslab.bookings.config.KafkaTopicConfig;
import org.campuslab.bookings.entity.Booking;
import org.campuslab.bookings.entity.BookingStatus;
import org.campuslab.bookings.security.Actor;
import org.campuslab.bookings.security.ActorProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/**
 * El productor contra un broker Kafka REAL (embebido en la JVM del test, sin Docker) y con el application.yml REAL:
 * comprueba que la configuración del cliente (acks, idempotencia, compresión...) está activa, que el tópico se declara con
 * sus particiones y configuración, y que el evento llega con la clave, los headers y el JSON que esperan los consumidores.
 */
@SpringJUnitConfig
@EmbeddedKafka(partitions = 1, count = 1)
class BookingEventProducerBrokerTest {

    @Configuration
    static class Beans {
        @Bean
        ActorProvider actorProvider() {
            ActorProvider provider = mock(ActorProvider.class);
            when(provider.current()).thenReturn(new Actor("tec@duocuc.cl", "Rodrigo Muñoz", "TECNICO", "200.1.2.3"));
            return provider;
        }

        // Outbox en memoria: lo que guarda el productor es lo que el relay publica
        @Bean
        OutboxRepository outboxRepository() {
            List<OutboxMessage> pending = new ArrayList<>();
            OutboxRepository repository = mock(OutboxRepository.class);
            when(repository.save(any(OutboxMessage.class))).thenAnswer(call -> {
                OutboxMessage message = call.getArgument(0);
                if (!pending.contains(message)) pending.add(message);
                return message;
            });
            when(repository.findTop50BySentAtIsNullOrderByIdAsc()).thenAnswer(
                    call -> pending.stream().filter(m -> m.getSentAt() == null).toList());
            return repository;
        }

        @Bean
        RabbitTemplate rabbitTemplate() {
            return mock(RabbitTemplate.class);
        }
    }

    private static void publish(ApplicationContext context, BookingStatus status) {
        context.getBean(BookingEventProducer.class).publishBookingEvent(reserva(), status);
        context.getBean(OutboxRelay.class).publishPending();
    }

    @Autowired
    private EmbeddedKafkaBroker broker;

    // El contexto usa los application.yml de verdad (ConfigDataApplicationContextInitializer) y solo cambia el broker
    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withInitializer(new org.springframework.boot.test.context.ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
                .withUserConfiguration(Beans.class, KafkaTopicConfig.class, BookingEventProducer.class,
                        OutboxWriter.class, OutboxRelay.class)
                .withPropertyValues(
                        "spring.kafka.bootstrap-servers=" + broker.getBrokersAsString(),
                        "campuslab.kafka.topics.replicas=1",                         // el broker de prueba tiene 1 nodo
                        "campuslab.kafka.topics.bookings-events.name=bookings.events.it-" + UUID.randomUUID().toString().substring(0, 8));
    }

    private static Booking reserva() {
        return Booking.builder()
                .id(42L).resourceId(3L).studentEmail("alumno@duocuc.cl").status(BookingStatus.SOLICITADA)
                .startTime(LocalDateTime.of(2026, 10, 20, 10, 0)).endTime(LocalDateTime.of(2026, 10, 20, 12, 0))
                .build();
    }

    @Test
    void laConfiguracionDelClienteDelApplicationYmlEstaActiva() {
        runner().run(context -> {
            @SuppressWarnings("unchecked")
            ProducerFactory<String, Object> factory = context.getBean(ProducerFactory.class);
            Map<String, Object> config = factory.getConfigurationProperties();

            assertThat(String.valueOf(config.get("bootstrap.servers"))).contains(broker.getBrokersAsString());
            assertThat(config.get("acks")).isEqualTo("all");
            assertThat(String.valueOf(config.get("enable.idempotence"))).isEqualTo("true");
            assertThat(config.get("compression.type")).isEqualTo("snappy");
            assertThat(String.valueOf(config.get("batch.size"))).isEqualTo("32768");
            assertThat(String.valueOf(config.get("linger.ms"))).isEqualTo("20");
            assertThat(String.valueOf(config.get("delivery.timeout.ms"))).isEqualTo("30000");
            assertThat(String.valueOf(config.get("max.in.flight.requests.per.connection"))).isEqualTo("5");
            assertThat(String.valueOf(config.get("retries"))).isEqualTo("2147483647");
            assertThat(config.get("key.serializer").toString()).contains("StringSerializer");
            assertThat(config.get("value.serializer").toString()).contains("JsonSerializer");
        });
    }

    @Test
    void elTopicoSeDeclaraConSusParticionesYConfiguracion() {
        runner().run(context -> {
            String topic = context.getBean(org.campuslab.bookings.config.KafkaTopicsProperties.class).bookingsEvents().name();
            try (AdminClient admin = AdminClient.create(Map.<String, Object>of("bootstrap.servers", broker.getBrokersAsString()))) {
                await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                    TopicDescription description = admin.describeTopics(List.of(topic)).allTopicNames().get().get(topic);
                    assertThat(description.partitions()).hasSize(3);
                });
                var resource = new ConfigResource(ConfigResource.Type.TOPIC, topic);
                var config = admin.describeConfigs(List.of(resource)).all().get().get(resource);
                assertThat(config.get("cleanup.policy").value()).isEqualTo("delete");
                assertThat(config.get("retention.ms").value()).isEqualTo("604800000");
                // con 1 réplica el mínimo de sincronizadas se ajusta a 1 (con 3 réplicas sería 2)
                assertThat(config.get("min.insync.replicas").value()).isEqualTo("1");
            }
        });
    }

    @Test
    void elEventoLlegaAlBrokerConClaveHeadersYJsonEsperados() {
        runner().run(context -> {
            String topic = context.getBean(org.campuslab.bookings.config.KafkaTopicsProperties.class).bookingsEvents().name();
            publish(context, BookingStatus.APROBADA);

            ConsumerRecord<String, String> record = firstRecord(topic);

            assertThat(record.key()).isEqualTo("42");                       // la clave es el bookingId
            assertThat(header(record, "eventType")).isEqualTo("BOOKING_APROBADA");
            JsonNode envelope = new ObjectMapper().readTree(record.value());
            assertThat(envelope.get("type").asText()).isEqualTo("BOOKING_APROBADA");
            assertThat(header(record, "eventId")).isEqualTo(envelope.get("eventId").asText());
            assertThat(header(record, "traceId")).isEqualTo(envelope.get("traceId").asText());
            assertThat(envelope.get("payload").get("bookingId").asLong()).isEqualTo(42L);
            assertThat(envelope.get("payload").get("status").asText()).isEqualTo("APROBADA");
            assertThat(envelope.get("payload").get("actorEmail").asText()).isEqualTo("tec@duocuc.cl");
            assertThat(envelope.get("payload").get("clientIp").asText()).isEqualTo("200.1.2.3");
            // el tipo Java NO viaja en headers: cada consumidor usa su propio DTO
            assertThat(record.headers().lastHeader("__TypeId__")).isNull();
        });
    }

    @Test
    void todosLosEventosDeUnaReservaCaenEnLaMismaParticionYEnOrden() {
        runner().run(context -> {
            String topic = context.getBean(org.campuslab.bookings.config.KafkaTopicsProperties.class).bookingsEvents().name();
            // esperar a que el tópico exista con sus 3 particiones antes de publicar
            try (AdminClient admin = AdminClient.create(Map.<String, Object>of("bootstrap.servers", broker.getBrokersAsString()))) {
                await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                        assertThat(admin.describeTopics(List.of(topic)).allTopicNames().get().get(topic).partitions()).hasSize(3));
            }
            List<BookingStatus> flow = List.of(BookingStatus.SOLICITADA, BookingStatus.APROBADA, BookingStatus.EN_PREPARACION,
                    BookingStatus.EN_USO, BookingStatus.DEVUELTA);
            flow.forEach(status -> publish(context, status));

            List<ConsumerRecord<String, String>> records = records(topic, flow.size());

            assertThat(records).extracting(ConsumerRecord::partition).containsOnly(records.get(0).partition());
            assertThat(records).extracting(r -> header(r, "eventType")).containsExactly(
                    "BOOKING_SOLICITADA", "BOOKING_APROBADA", "BOOKING_EN_PREPARACION", "BOOKING_EN_USO", "BOOKING_DEVUELTA");
        });
    }

    @Test
    void sinBrokersLaAplicacionArrancaRapidoYElEventoNoTumbaLaOperacion() {
        long start = System.nanoTime();
        runner().withPropertyValues("spring.kafka.bootstrap-servers=localhost:1").run(context -> {
            assertThat(context).hasNotFailed();
            // el KafkaAdmin que crea los tópicos no debe retrasar el arranque 30 s esperando un broker que no existe
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(20));
            org.assertj.core.api.Assertions.assertThatCode(
                    () -> publish(context, BookingStatus.APROBADA))
                    .doesNotThrowAnyException();
        });
    }

    // ---------- helpers ----------

    private ConsumerRecord<String, String> firstRecord(String topic) {
        return records(topic, 1).get(0);
    }

    private List<ConsumerRecord<String, String>> records(String topic, int expected) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, broker.getBrokersAsString());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(List.of(topic));
            await().atMost(Duration.ofSeconds(40)).until(() -> {
                consumer.poll(Duration.ofMillis(300)).forEach(found::add);
                return found.size() >= expected;
            });
        }
        return found;
    }

    private static String header(ConsumerRecord<?, ?> record, String name) {
        return new String(record.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }
}
