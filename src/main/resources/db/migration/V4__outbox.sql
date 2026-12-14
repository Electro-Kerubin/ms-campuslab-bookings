-- Patrón Outbox: los mensajes para Kafka y RabbitMQ se guardan en la MISMA transacción que la reserva y un proceso
-- aparte los publica. Así no sale un aviso de algo que se deshizo ni se pierde uno si el broker está caído.
CREATE TABLE outbox_messages (
    id          BIGSERIAL PRIMARY KEY,
    channel     VARCHAR(10)  NOT NULL,            -- KAFKA o RABBIT
    destination VARCHAR(150) NOT NULL,            -- tópico o exchange
    routing_key VARCHAR(150) NOT NULL,            -- clave de Kafka o routing key
    payload     TEXT         NOT NULL,            -- el sobre completo en JSON, tal como viaja
    created_at  TIMESTAMPTZ  NOT NULL,
    sent_at     TIMESTAMPTZ,
    attempts    INTEGER      NOT NULL DEFAULT 0,
    last_error  TEXT
);

CREATE INDEX idx_outbox_pending ON outbox_messages (id) WHERE sent_at IS NULL;
