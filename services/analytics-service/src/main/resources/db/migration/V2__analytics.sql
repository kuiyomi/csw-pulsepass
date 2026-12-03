CREATE TABLE metrica_agregada (
    janela TIMESTAMP WITH TIME ZONE NOT NULL,
    evento_id UUID NOT NULL,
    tipo VARCHAR(64) NOT NULL,
    valor BIGINT NOT NULL DEFAULT 0,
    atualizado_em TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    PRIMARY KEY (janela, evento_id, tipo)
);

CREATE INDEX idx_metrica_agregada_evento_janela ON metrica_agregada (evento_id, janela);
CREATE INDEX idx_metrica_agregada_janela ON metrica_agregada (janela);

CREATE TABLE janela_publicada (
    janela TIMESTAMP WITH TIME ZONE NOT NULL,
    evento_id UUID NOT NULL,
    publicado_em TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    PRIMARY KEY (janela, evento_id)
);
