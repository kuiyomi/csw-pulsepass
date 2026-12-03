ALTER TABLE ingresso
    ADD COLUMN IF NOT EXISTS pdf bytea,
    ADD COLUMN IF NOT EXISTS tentativas_pdf integer NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS pdf_gerado_em timestamptz,
    ADD COLUMN IF NOT EXISTS erro_pdf text;

CREATE INDEX IF NOT EXISTS ingresso_pdf_pendente_idx
    ON ingresso (emitido_em)
    WHERE pdf IS NULL AND tentativas_pdf < 5;
