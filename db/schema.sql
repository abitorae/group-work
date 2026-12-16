-- Idempotent schema for the groupwork application.
CREATE DATABASE IF NOT EXISTS groupwork
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

USE groupwork;

CREATE TABLE IF NOT EXISTS users (
    id         INT UNSIGNED NOT NULL AUTO_INCREMENT,
    username   VARCHAR(64)  NOT NULL,
    -- BCrypt hash (always 60 chars). Plaintext rows written by older builds are
    -- accepted once and transparently rehashed by LoginServlet on first login.
    password   VARCHAR(255) NOT NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    -- Additive columns for future auth / rate-limit / feature work (P0 #1/#3).
    -- All nullable or defaulted so existing rows stay valid and the current
    -- username+password login/register flow is unaffected.
    email          VARCHAR(255) NULL,
    display_name   VARCHAR(128) NULL,
    role           VARCHAR(32)  NOT NULL DEFAULT 'reader',
    last_login_at  DATETIME     NULL,
    failed_attempts INT         NOT NULL DEFAULT 0,
    locked_until   DATETIME     NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_users_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Seed account admin / ChangeMe-Strong-2026! (dev-only), stored as a BCrypt
-- hash so no plaintext is ever written by a fresh install. This is a dev seed
-- only: change it before any non-dev deployment. Rows left as plaintext by
-- older builds still work: LoginServlet accepts them once and rehashes on first
-- successful login.
INSERT IGNORE INTO users (username, password) VALUES
    ('admin', '$2a$10$s/0hB1ZRsY7kck02bZloFe1boevZHCJ9AWbLGBz9rsJroXFUy7w2i');
