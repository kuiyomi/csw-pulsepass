CREATE TABLE ingresso (
    id uuid PRIMARY KEY,
    pedido_id uuid NOT NULL,
    usuario_id uuid NOT NULL,
    evento_id uuid NOT NULL,
    assento_id uuid NOT NULL,
    evento_nome text,
    data_hora timestamptz,
    local_evento text,
    setor_nome text,
    fileira text,
    numero integer,
    titular_email text,
    token text NOT NULL,
    status text NOT NULL CHECK (status IN ('EMITIDO', 'UTILIZADO')),
    emitido_em timestamptz NOT NULL,
    utilizado_em timestamptz,
    pdf bytea,
    tentativas_pdf integer NOT NULL DEFAULT 0,
    UNIQUE (pedido_id, assento_id)
);

CREATE INDEX ingresso_usuario_idx ON ingresso (usuario_id, emitido_em DESC);

CREATE TABLE notificacao (
    id uuid PRIMARY KEY,
    pedido_id uuid NOT NULL,
    canal text NOT NULL CHECK (canal IN ('EMAIL')),
    status text NOT NULL CHECK (status IN ('PENDENTE', 'ENVIADA', 'ERRO')),
    tentativas integer NOT NULL DEFAULT 0,
    enviada_em timestamptz
);
