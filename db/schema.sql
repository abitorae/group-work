-- Idempotent schema for the groupwork application.
CREATE DATABASE IF NOT EXISTS groupwork
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

USE groupwork;

CREATE TABLE IF NOT EXISTS users (
    id         INT UNSIGNED NOT NULL AUTO_INCREMENT,
    username   VARCHAR(64)  NOT NULL,
    password   VARCHAR(255) NOT NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uq_users_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT IGNORE INTO users (username, password) VALUES ('admin', '123456');
