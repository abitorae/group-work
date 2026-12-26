-- Idempotent schema for the groupwork application.
-- Pin the session charset so seed rows (and any manual load) are interpreted as
-- UTF-8 even when the server default is latin1. Without this, a client that
-- negotiates latin1 stores the UTF-8 bytes double-encoded (e.g. "三体" becomes
-- "ä¸‰ä½“"), which then breaks LIKE searches from the app.
SET NAMES utf8mb4;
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

-- No login account is seeded, by design: an earlier version of this file
-- inserted a well-known "admin" / password pair, so every deployment that ran
-- it shipped with a publicly documented credential. Create the first account
-- through /register, then run db/bootstrap_staff.sql as a database operator.
-- Rows left as plaintext by older builds still work: LoginServlet accepts them
-- once and rehashes on first successful login.

-- ============================================================================
-- Reader-portal tables (P2 #16): catalogue, loans, events.
-- All additive and idempotent (CREATE TABLE IF NOT EXISTS + seed INSERT guarded
-- by NOT EXISTS), matching the style of the users table above.
-- ============================================================================

-- Catalogue: books / collections for the search box.
CREATE TABLE IF NOT EXISTS books (
    id              INT UNSIGNED NOT NULL AUTO_INCREMENT,
    title           VARCHAR(255) NOT NULL,
    author          VARCHAR(128) NOT NULL,
    isbn            VARCHAR(32)  NULL,
    call_number     VARCHAR(64)  NULL,
    subject         VARCHAR(128) NULL,
    total_count     INT UNSIGNED NOT NULL DEFAULT 1,
    available_count INT UNSIGNED NOT NULL DEFAULT 1,
    created_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uq_books_isbn (isbn),
    KEY idx_books_title (title),
    KEY idx_books_author (author)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Loans / checkout: one row per borrowed copy, linked to the reader (users.id)
-- and the catalogue item (books.id). returned_at NULL means currently on loan.
CREATE TABLE IF NOT EXISTS loans (
    id          INT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id     INT UNSIGNED NOT NULL,
    book_id     INT UNSIGNED NOT NULL,
    borrowed_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    due_date    DATE         NOT NULL,
    returned_at DATETIME     NULL,
    PRIMARY KEY (id),
    KEY idx_loans_user (user_id),
    KEY idx_loans_book (book_id),
    CONSTRAINT fk_loans_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_loans_book FOREIGN KEY (book_id) REFERENCES books (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Repair legacy double checkouts without changing unrelated shelf counts.
-- Keep the oldest active loan per reader/book. A multi-table UPDATE changes
-- each book once, restoring exactly the number of extra active rows closed.
UPDATE books b
JOIN (
    SELECT book_id, COUNT(*) - COUNT(DISTINCT user_id) AS extra
    FROM loans WHERE returned_at IS NULL GROUP BY book_id HAVING extra > 0
) d ON d.book_id = b.id
JOIN loans l ON l.book_id = b.id AND l.returned_at IS NULL
JOIN loans older ON older.book_id = l.book_id AND older.user_id = l.user_id
    AND older.id < l.id AND older.returned_at IS NULL
SET l.returned_at = NOW(), b.available_count = LEAST(b.total_count, b.available_count + d.extra);

-- Events / announcements: upcoming library activities and notices. starts_at is a
-- campus wall-clock DATETIME. The application interprets datetime-local input and
-- compares it using APP_TIME_ZONE rather than the JVM/DB default timezone.
CREATE TABLE IF NOT EXISTS events (
    id         INT UNSIGNED NOT NULL AUTO_INCREMENT,
    title      VARCHAR(255) NOT NULL,
    body       TEXT         NULL,
    starts_at  DATETIME     NOT NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uq_events_title_start (title, starts_at),
    KEY idx_events_starts (starts_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Demo catalogue rows so the home page is not empty on a fresh install.
-- The NOT EXISTS guard makes the seed strictly idempotent: it runs only while
-- the table is empty, so re-running schema.sql never duplicates rows.
INSERT INTO books (title, author, isbn, call_number, subject, total_count, available_count)
SELECT s.title, s.author, s.isbn, s.call_number, s.subject, s.total_count, s.available_count
FROM (
    SELECT '三体'               AS title, '刘慈欣'            AS author, '9787536692930' AS isbn, 'I247.5/L'   AS call_number, '科幻'   AS subject, 5 AS total_count, 3 AS available_count
    UNION ALL SELECT '活着',              '余华',               '9787506365437', 'I247.5/Y',   '小说',   3, 1
    UNION ALL SELECT '百年孤独',          '加西亚·马尔克斯',    '9787544253994', 'I775.4/G',   '小说',   2, 2
    UNION ALL SELECT '人类简史',          '尤瓦尔·赫拉利',      '9787508647357', 'K02/H',      '历史',   4, 4
    UNION ALL SELECT '算法导论',          'Thomas H. Cormen',   '9787111407010', 'TP301.6/C',  '计算机', 2, 0
    UNION ALL SELECT '小王子',            '圣埃克苏佩里',       '9787020042494', 'I565.8/S',   '童话',   6, 5
) s
WHERE NOT EXISTS (SELECT 1 FROM books);

-- Demo loans for a reader named 'admin' (id looked up by username so the seed
-- stays valid even if that row's id differs). The users table no longer seeds
-- an account, so this INSERT selects zero rows until an 'admin' reader is
-- created via /register, it becomes a one-time seed afterwards.
INSERT INTO loans (user_id, book_id, due_date, returned_at)
SELECT u.id, b.id, d.due, NULL
FROM users u
JOIN (SELECT '三体'       AS t, DATE_ADD(CURDATE(), INTERVAL 5 DAY)  AS due
      UNION ALL SELECT '活着',      DATE_SUB(CURDATE(), INTERVAL 3 DAY)
      UNION ALL SELECT '算法导论',  DATE_ADD(CURDATE(), INTERVAL 10 DAY)) d
JOIN books b ON b.title = d.t
WHERE u.username = 'admin'
  AND NOT EXISTS (SELECT 1 FROM loans l WHERE l.user_id = u.id);

-- Anchor demo dates to UTC_DATE, with fixed campus wall times independent
-- of the database session zone. Seed only while the table is empty.
INSERT INTO events (title, body, starts_at)
SELECT s.title, s.body, s.starts_at
FROM (
    SELECT '图书馆新书展'            AS title, '本馆新到一批中外文学与科技图书，欢迎到一层大厅阅览。' AS body, TIMESTAMP(UTC_DATE() + INTERVAL 2 DAY, '14:00:00') AS starts_at
    UNION ALL SELECT '期末备考延长开放时间', '期末周图书馆开放时间延长至 22:30，请合理安排自习。', TIMESTAMP(UTC_DATE() + INTERVAL 4 DAY, '09:00:00')
    UNION ALL SELECT '读书分享会：科幻之夜', '与读者共读《三体》，分享科幻阅读心得。', TIMESTAMP(UTC_DATE() + INTERVAL 6 DAY, '19:00:00')
) s
WHERE NOT EXISTS (SELECT 1 FROM events);

-- Idempotent migrations for pre-audit volumes: pre-audit databases already have
-- a users table without the auth columns, so CREATE TABLE IF NOT EXISTS is a
-- no-op there, these ALTERs add the columns on every start.
ALTER TABLE users ADD COLUMN IF NOT EXISTS failed_attempts INT NOT NULL DEFAULT 0;
ALTER TABLE users ADD COLUMN IF NOT EXISTS locked_until DATETIME NULL;

-- Loan-lifecycle migration (roadmap 1-4): a reader may renew each loan at most
-- once. The renewed flag is additive and defaulted so existing rows stay valid,
-- the IF NOT EXISTS guard makes this re-run safe via the init-file mechanism.
ALTER TABLE loans ADD COLUMN IF NOT EXISTS renewed TINYINT NOT NULL DEFAULT 0;

-- ============================================================================
-- Password-reset tokens (roadmap item 5).
-- Additive and idempotent, matching the style of the tables above. Only the
-- SHA-256 hash of a reset token is ever stored here, the raw token travels to
-- the reader in the reset link and is never persisted. A row is single-use
-- (used_at set on confirm) and time-limited (expires_at, 30 minutes).
-- ============================================================================
CREATE TABLE IF NOT EXISTS password_reset_tokens (
    id         INT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id    INT UNSIGNED NOT NULL,
    -- SHA-256 hex digest of the raw token (64 chars). Never the raw token.
    token_hash CHAR(64)     NOT NULL,
    expires_at DATETIME     NOT NULL,
    used_at    DATETIME     NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    -- One row per issued token, a leaked/duplicated row cannot be reused.
    UNIQUE KEY uq_pwreset_token (token_hash),
    KEY idx_pwreset_user (user_id),
    CONSTRAINT fk_pwreset_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- ============================================================================
-- Roadmap Should wave 6-10 (holds/waitlist, book detail, pagination/facets,
-- ISBN lookup, event RSVP). All additive and idempotent, appended after the
-- existing migration block, no existing CREATE TABLE is rewritten.
-- ============================================================================

-- Item 7: the book detail page shows an edition. `subject` (used as the genre
-- facet / related-titles key) and `isbn` already exist in the base books
-- table, so the two ALTERs below are documented no-ops on current volumes
-- (ADD COLUMN IF NOT EXISTS matches by name). They are kept explicit so a
-- deployment that predates the base table gets the same shape.
ALTER TABLE books ADD COLUMN IF NOT EXISTS edition VARCHAR(64) NULL;
ALTER TABLE books ADD COLUMN IF NOT EXISTS subject VARCHAR(128) NULL;
ALTER TABLE books ADD COLUMN IF NOT EXISTS isbn VARCHAR(13) NULL;

-- Item 6: holds / waitlist. One row per reader+book (UNIQUE) so a reader
-- cannot join the same queue twice. `position` is the FIFO slot (1 = next),
-- it is compacted by HoldDAO when a hold is released or fulfilled.
-- `notified_at` is set when a position-1 hold is fulfilled, so the reader can
-- be shown that a copy was reserved for them (no email/SMS is sent - item 11
-- is explicitly out of scope, state only). FK constraints keep queue
-- rows valid and idx_holds_book makes the per-book position lookup cheap.
CREATE TABLE IF NOT EXISTS holds (
    id          INT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id     INT UNSIGNED NOT NULL,
    book_id     INT UNSIGNED NOT NULL,
    position    INT          NOT NULL,
    created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    notified_at DATETIME     NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_holds_user_book (user_id, book_id),
    KEY idx_holds_book (book_id),
    CONSTRAINT fk_holds_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_holds_book FOREIGN KEY (book_id) REFERENCES books (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Compact pre-existing gaps and break ties by insertion order before indexing.
UPDATE holds h JOIN (
    SELECT id, ROW_NUMBER() OVER (PARTITION BY book_id ORDER BY position, id) AS slot FROM holds
) ranked ON ranked.id = h.id
SET h.position = ranked.slot WHERE h.position <> ranked.slot;
ALTER TABLE holds ADD UNIQUE KEY IF NOT EXISTS uq_holds_position (book_id, position);

-- Item 10: event RSVP. One row per reader+event (UNIQUE) so a reader cannot
-- double-register. `capacity` 0 means unlimited and `registered_count` is kept
-- in lockstep with the rsvp rows via the conditional UPDATE in EventDAO.rsvp
-- (the same atomic pattern as the loan availability decrement). Additive and
-- defaulted so existing event rows stay valid.
ALTER TABLE events ADD COLUMN IF NOT EXISTS capacity INT NOT NULL DEFAULT 0;
ALTER TABLE events ADD COLUMN IF NOT EXISTS registered_count INT NOT NULL DEFAULT 0;

CREATE TABLE IF NOT EXISTS event_rsvps (
    id         INT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id    INT UNSIGNED NOT NULL,
    event_id   INT UNSIGNED NOT NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uq_event_rsvps_user_event (user_id, event_id),
    KEY idx_event_rsvps_event (event_id),
    CONSTRAINT fk_event_rsvps_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_event_rsvps_event FOREIGN KEY (event_id) REFERENCES events (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- ============================================================================
-- Wave B: in-app notifications (roadmap item 11).
-- Additive and idempotent (CREATE TABLE IF NOT EXISTS), appended after the
-- existing tables, no existing CREATE TABLE is rewritten. One row per
-- notification. The UNIQUE key uq_notif_dedupe makes producers idempotent: an
-- overdue sweep or an RSVP/hold hook that runs twice updates the existing row
-- instead of inserting a duplicate (INSERT ... ON DUPLICATE KEY UPDATE id=id).
-- kind/channel/ref_* are short opaque codes chosen by NotificationDAO
-- (overdue | hold_ready | event_rsvp | system, channel defaults to in_app).
-- read_at NULL means unread, and sent_at stays NULL for in-app delivery and is
-- the future email-channel stamp.
-- ============================================================================
CREATE TABLE IF NOT EXISTS notifications (
    id         INT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id    INT UNSIGNED NOT NULL,
    kind       VARCHAR(32)  NOT NULL,
    title      VARCHAR(255) NOT NULL,
    body       VARCHAR(512) NULL,
    link_url   VARCHAR(255) NULL,
    ref_type   VARCHAR(32)  NULL,
    ref_id     INT UNSIGNED NULL,
    channel    VARCHAR(16)  NOT NULL DEFAULT 'in_app',
    read_at    DATETIME     NULL,
    sent_at    DATETIME     NULL,
    created_at TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_notif_user_unread (user_id, read_at, created_at),
    UNIQUE KEY uq_notif_dedupe (user_id, kind, ref_type, ref_id),
    CONSTRAINT fk_notif_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- ============================================================================
-- Wave C: admin/staff console + audit log (roadmap item 12).
-- Additive and idempotent, appended after the existing tables. No existing
-- CREATE TABLE is rewritten. The users ALTERs close the pre-audit migration
-- gap: a volume created before the auth columns existed gets them here, while
-- a current volume sees a documented no-op (ADD COLUMN IF NOT EXISTS matches
-- by name). `role` is the natural consumer of the console's role gate.
-- ============================================================================
ALTER TABLE users ADD COLUMN IF NOT EXISTS role VARCHAR(32) NOT NULL DEFAULT 'reader';
ALTER TABLE users ADD COLUMN IF NOT EXISTS email VARCHAR(255) NULL;
ALTER TABLE users ADD COLUMN IF NOT EXISTS display_name VARCHAR(128) NULL;
ALTER TABLE users ADD COLUMN IF NOT EXISTS last_login_at DATETIME NULL;

-- Staff-action audit trail. One row per privileged mutation (book.create,
-- event.create, loan.return, totp.enroll). actor_user_id is the signed-in
-- staff member (FK keeps the trail valid), actor_role is snapshotted so a
-- later role change does not rewrite history. details is a short, non-secret
-- summary (never a password, TOTP secret or code). The two indexes serve the
-- console's "recent activity" read (created_at DESC) and per-actor lookups.
CREATE TABLE IF NOT EXISTS audit_log (
    id            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    actor_user_id INT UNSIGNED    NOT NULL,
    actor_role    VARCHAR(32)     NOT NULL,
    action        VARCHAR(64)     NOT NULL,
    target_type   VARCHAR(32)     NULL,
    target_id     INT UNSIGNED    NULL,
    details       VARCHAR(1024)   NULL,
    client_ip     VARCHAR(64)     NULL,
    created_at    TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_audit_actor (actor_user_id, created_at),
    KEY idx_audit_action (action, created_at),
    CONSTRAINT fk_audit_user FOREIGN KEY (actor_user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- ============================================================================
-- Wave C: TOTP two-factor for staff (roadmap item 17).
-- Additive and idempotent. totp_secret holds the Base32 shared secret (NULL
-- until enrollment), totp_enabled flips to 1 only after the staff member
-- confirms a code from their authenticator. totp_last_used_step is the last
-- accepted 30-second counter, so a replayed code inside the +/-1 window is
-- rejected. No secret is ever written to the audit log or application logs.
-- ============================================================================
ALTER TABLE users ADD COLUMN IF NOT EXISTS totp_secret VARCHAR(64) NULL;
ALTER TABLE users ADD COLUMN IF NOT EXISTS totp_enabled TINYINT NOT NULL DEFAULT 0;
ALTER TABLE users ADD COLUMN IF NOT EXISTS totp_last_used_step BIGINT NULL;
