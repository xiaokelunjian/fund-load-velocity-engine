CREATE TABLE fund_loads (
    customer_id VARCHAR NOT NULL,
    load_id VARCHAR NOT NULL,
    amount_cents BIGINT NOT NULL CHECK (amount_cents > 0),
    load_time TIMESTAMP(9) WITH TIME ZONE NOT NULL,
    accepted BOOLEAN NOT NULL,
    processed_at TIMESTAMP(9) WITH TIME ZONE NOT NULL,
    PRIMARY KEY (customer_id, load_id)
);

CREATE INDEX idx_fund_loads_velocity
    ON fund_loads (customer_id, accepted, load_time);
