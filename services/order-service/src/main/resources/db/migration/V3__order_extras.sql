ALTER TABLE purchase_order
    ADD COLUMN created_at timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN reason text,
    ADD COLUMN event_name text;
