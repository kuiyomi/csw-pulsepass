ALTER TABLE notificacao
    ADD COLUMN IF NOT EXISTS erro text,
    ADD COLUMN IF NOT EXISTS criado_em timestamptz NOT NULL DEFAULT clock_timestamp();

CREATE UNIQUE INDEX IF NOT EXISTS notificacao_pedido_canal_uidx
    ON notificacao (pedido_id, canal);

CREATE INDEX IF NOT EXISTS notificacao_pendente_idx
    ON notificacao (criado_em)
    WHERE status = 'PENDENTE' AND tentativas < 5;
