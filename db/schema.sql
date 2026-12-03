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
    PRIMARY KEY (id),
    UNIQUE KEY uq_users_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Seed account admin/123456, stored as a BCrypt hash so no plaintext is ever
-- written by a fresh install. Rows left as plaintext by older builds still work:
-- LoginServlet accepts them once and rehashes on first successful login.
INSERT IGNORE INTO users (username, password) VALUES
    ('admin', '$2a$10$kRyBHy8f0kYIur0as0gSk.YP1E.U.k.lF4CSvRnL2cWI6LZJ3vMuy');
