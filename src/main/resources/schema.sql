-- Created on startup (spring.sql.init.mode=always). IF NOT EXISTS makes it safe to run every time.
-- One table doesn't need a migration tool yet; add Flyway when the schema starts changing.
CREATE TABLE IF NOT EXISTS users (
    id             UUID         PRIMARY KEY,
    email          VARCHAR(254) NOT NULL,
    password_hash  VARCHAR(100) NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_users_email UNIQUE (email)
);
