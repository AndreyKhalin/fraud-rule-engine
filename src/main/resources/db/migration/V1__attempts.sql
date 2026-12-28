CREATE TABLE attempts (
    id varchar(64) PRIMARY KEY,
    card_id varchar(64) NOT NULL,
    amount numeric(18,2) NOT NULL CHECK (amount > 0),
    country varchar(2) NOT NULL,
    occurred_at timestamptz NOT NULL,
    result jsonb NOT NULL
);
CREATE INDEX attempts_card_time ON attempts (card_id, occurred_at);
