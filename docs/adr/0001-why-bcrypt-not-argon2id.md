# ADR 0001 — Use BCrypt (cost 10) instead of Argon2id

- **Status:** Accepted
- **Date:** 2026-12-16
- **Context:** Campus Library stores reader credentials in the `users` table
  (`src/groupwork/auth/RegisterServlet.java`, `LoginServlet.java`).

## Decision

Hash passwords with **BCrypt at cost factor 10** using `org.mindrot:jbcrypt:0.4`.

## Why

- **No new runtime dependency.** `jbcrypt` is already a project dependency
  (`pom.xml`). Argon2id would pull in a new library, its native code paths, and
  packaging/ABI risk in the Tomcat image.
- **Meets the current bar.** OWASP's minimum recommended BCrypt work factor is 10;
  cost 10 is the current default in both servlets (`BCRYPT_COST = 10`) and is
  intended to be raised, never lowered, over time.
- **Well-understood and interoperable.** BCrypt is mature, widely deployed in Java,
  and the `$2a$`/`$2b$`/`$2y$` hash format is recognized by the transparent legacy
  plaintext upgrade path in `LoginServlet`.
- **Legacy-friendly.** Existing plaintext rows can be verified and silently
  rehashed to BCrypt on next successful login without a manual migration.

## Consequences

- Password length is no longer capped at 72 bytes. Inputs longer than BCrypt's
  72-byte limit are SHA-256 pre-hashed to a fixed hex string before BCrypt, so
  the whole passphrase is honored instead of silently truncated. See
  `docs/adr/0004-why-prehash-long-passwords.md` for the transformation and the
  NIST-aligned policy (min 8 chars, no composition rules, breached-password
  blocklist) that now lives in `src/groupwork/auth/PasswordPolicy.java`.
- Future work may adopt Argon2id (or Bismarck) once it is available as a
  dependency we are willing to pin and ship. That would be an additive migration,
  not a blocker today.

## Alternatives considered

- **Argon2id** — memory-hard and stronger against GPU cracking, but adds a library
  and deployment surface for marginal benefit at this project's scale.
- **PBKDF2** — available in the JDK, but BCrypt is already present and preferred.
- **Plaintext** — rejected outright; only retained as a read-only legacy path.
