-- ---------------------------------------------------------------------------------------------
-- Accounts
-- ---------------------------------------------------------------------------------------------
CREATE TABLE users (
    id            BIGINT        PRIMARY KEY,           -- Snowflake ID
    email         VARCHAR(254)  NOT NULL,              -- stored lower-cased
    password_hash VARCHAR(100)  NOT NULL,              -- {bcrypt}$2a$... (DelegatingPasswordEncoder format)
    role          VARCHAR(16)   NOT NULL DEFAULT 'USER',
    created_at    TIMESTAMPTZ   NOT NULL,

    CONSTRAINT uk_users_email UNIQUE (email),
    CONSTRAINT ck_users_role CHECK (role IN ('USER', 'ADMIN'))
);

-- Personal API keys. Only a SHA-256 hash of the key is stored; the key itself is shown once.
-- (A fast hash is fine here because keys are 256-bit random values, unlike human-chosen passwords.)
CREATE TABLE api_keys (
    id           BIGINT       PRIMARY KEY,
    user_id      BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name         VARCHAR(64)  NOT NULL,
    prefix       VARCHAR(16)  NOT NULL,                -- first characters, shown in the UI to tell keys apart
    key_hash     VARCHAR(64)  NOT NULL,                -- hex SHA-256 of the full key
    created_at   TIMESTAMPTZ  NOT NULL,
    last_used_at TIMESTAMPTZ,
    revoked_at   TIMESTAMPTZ,

    CONSTRAINT uk_api_keys_key_hash UNIQUE (key_hash)
);
CREATE INDEX idx_api_keys_user ON api_keys (user_id);

-- ---------------------------------------------------------------------------------------------
-- Link ownership, moderation and safety scanning
-- ---------------------------------------------------------------------------------------------
ALTER TABLE short_urls
    ADD COLUMN owner_id          BIGINT REFERENCES users (id) ON DELETE SET NULL,
    ADD COLUMN disabled_at       TIMESTAMPTZ,
    ADD COLUMN disabled_reason   VARCHAR(255),
    ADD COLUMN safety_checked_at TIMESTAMPTZ;

-- "My links", newest first (Snowflake IDs are time-ordered, so id DESC = newest first).
CREATE INDEX idx_short_urls_owner ON short_urls (owner_id, id DESC) WHERE owner_id IS NOT NULL;

-- The re-scan job picks the least recently checked active links.
CREATE INDEX idx_short_urls_safety_checked ON short_urls (safety_checked_at NULLS FIRST, id)
    WHERE disabled_at IS NULL;

-- ---------------------------------------------------------------------------------------------
-- Abuse reports
-- ---------------------------------------------------------------------------------------------
CREATE TABLE link_reports (
    id          BIGINT        PRIMARY KEY,
    short_code  VARCHAR(32)   NOT NULL,                -- not a foreign key: the report outlives a deleted link
    reason      VARCHAR(16)   NOT NULL,
    details     VARCHAR(1000),
    status      VARCHAR(16)   NOT NULL DEFAULT 'OPEN',
    created_at  TIMESTAMPTZ   NOT NULL,
    resolved_at TIMESTAMPTZ,

    CONSTRAINT ck_link_reports_reason CHECK (reason IN ('PHISHING', 'MALWARE', 'SPAM', 'OTHER')),
    CONSTRAINT ck_link_reports_status CHECK (status IN ('OPEN', 'RESOLVED'))
);
CREATE INDEX idx_link_reports_open ON link_reports (created_at DESC) WHERE status = 'OPEN';
CREATE INDEX idx_link_reports_code ON link_reports (short_code);
