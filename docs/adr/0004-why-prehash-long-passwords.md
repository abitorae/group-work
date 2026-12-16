# ADR 0004 — SHA-256 pre-hash for passwords longer than BCrypt's 72-byte limit

- **Status:** Accepted
- **Date:** 2026-12-16
- **Context:** Passwords are hashed with BCrypt at cost 10 (ADR 0001).
  `org.mindrot:jbcrypt:0.4` only consumes the first **72 UTF-8 bytes** of its
  input; every byte after that is silently ignored. The previous policy worked
  around this by rejecting any password longer than 72 bytes, but a modern
  NIST-aligned policy should honor the whole passphrase and must not impose a
  low arbitrary cap (NIST SP 800-63B §5.1.1.2 recommends allowing at least 64
  characters and offers no upper bound for user-chosen secrets).

## Decision

In `src/groupwork/auth/PasswordPolicy.java`, transform the password into the
exact string handed to BCrypt:

1. Encode the password as UTF-8.
2. If the result is **≤ 72 bytes**, pass the original string to BCrypt unchanged
   (existing hashes keep verifying).
3. If it is **> 72 bytes**, compute `SHA-256` over the UTF-8 bytes and pass the
   **64-character lowercase hex digest** to BCrypt.

Both the register path (`PasswordPolicy.hash`) and the login path
(`PasswordPolicy.check`) go through the same private `prepare(...)` method, so a
long password hashes and verifies reproducibly. The rule lives in one helper;
the two servlets contain no duplicated transformation logic.

## Why

- **No truncation, no collision.** A 100-byte password now contributes all of
  its entropy instead of behaving identically to any longer password sharing
  the first 72 bytes.
- **Deterministic and dependency-free.** SHA-256 is in the JDK; no new library.
- **Backward compatible.** Inputs ≤ 72 bytes are untouched, so every hash the
  application has ever written still verifies.
- **Defense in depth.** The digest is fixed-length ASCII, which also neutralizes
  any BCrypt implementation quirk around NUL bytes after the policy already
  rejects NUL characters.

This is the same technique used by Django's `BCryptSHA256PasswordHasher` and
other frameworks that must bridge a >72-byte input to BCrypt.

## Policy implications (NIST SP 800-63B alignment)

Checked in `PasswordPolicy.validate` and mirrored by the client checklist in
`web/register.html`:

- Minimum length: **8 characters** (NIST's floor for user-chosen secrets).
- **No composition rules** (uppercase / lowercase / digit). They were dropped
  because they do not add meaningful entropy and push users toward predictable
  patterns.
- NUL bytes are rejected.
- All-whitespace passwords are rejected.
- Passwords on the vendored breached-password blocklist
  (`src/main/resources/groupwork/auth/breached-passwords.txt`) are rejected
  case-insensitively (NIST §5.1.1.2). Provenance is recorded in the file header.

## Consequences

- The WAR ships one ~1 KB resource, `breached-passwords.txt` (hand-picked from
  public worst-password/breach lists), under `WEB-INF/classes/groupwork/auth/`.
- The client keeps a small subset of the blocklist for instant checklist
  feedback; the server list is authoritative.
- The `weak` error code remains for generic policy failures and a new
  `breached` code is added for blocklist hits; both are mapped in
  `web/register.html` and `STRINGS.zh`/`STRINGS.en`.
