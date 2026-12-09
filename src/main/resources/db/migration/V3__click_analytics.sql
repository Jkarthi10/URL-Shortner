-- ---------------------------------------------------------------------------------------------
-- Click analytics, filled from the Kafka "clicks" topic by ClickAggregator.
-- ---------------------------------------------------------------------------------------------

-- Clicks per link per UTC day. Keyed by the link's id (not its code), so deleting a link deletes its
-- stats, and a custom alias that is freed and claimed again starts from zero.
CREATE TABLE link_clicks_daily (
    url_id BIGINT NOT NULL REFERENCES short_urls (id) ON DELETE CASCADE,
    day    DATE   NOT NULL,
    clicks BIGINT NOT NULL CHECK (clicks >= 0),

    PRIMARY KEY (url_id, day)
);

-- Exactly-once bookkeeping: for each topic partition, the next Kafka offset that has NOT been counted
-- yet. It is updated in the same transaction as link_clicks_daily, so a batch that Kafka delivers again
-- (after a crash or a rebalance) is recognised and skipped instead of being counted twice.
CREATE TABLE click_consumer_offsets (
    topic        VARCHAR(255) NOT NULL,
    partition_id INT          NOT NULL,
    next_offset  BIGINT       NOT NULL,

    PRIMARY KEY (topic, partition_id)
);
