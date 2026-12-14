# Module 11 — Privacy, Security and Data Retention

**Build order:** foundations in Phase 0–1 (encryption, TLS, private storage); purge job in Phase 2 · **Depends on:** 01, 03, 10 · **MVP:** security controls yes; automated purge must be live **before real candidate data is stored long-term**

## 1. Purpose

Candidates give us their face, phone, email and sometimes a government ID number. This module defines how we protect that data, who may see it, and when we delete it.

> This is an engineering plan, not legal advice. Confirm retention period and consent wording with Legal/DPO (e.g. India's DPDP Act 2023; GDPR if EU candidates are possible).

## 2. Scope

**In:** data inventory, access rules, encryption, secure photo storage, retention and purge, erasure requests, consent notice, threat model and mitigations, secure-operations checklist.
**Out:** certification (ISO 27001/SOC 2) work, DLP tooling.

## 3. User stories

**Admin / HR**
- Set how many days candidate data is kept; trust that it is deleted automatically.
- Erase a specific candidate's data immediately on request.
- See what was purged (counts) in the audit log.

**Security Guard**
- See only the candidates currently inside, nothing older.

**Candidate (indirect)**
- Is told at the gate why data is collected and for how long.

## 4. Data inventory and handling

| Data | Where | Sensitivity | Visible to | Retention |
|------|-------|-------------|------------|-----------|
| Photo | Object storage (private) | High (biometric-like) | Guard (active only), assigned Interviewer, Admin | `retention_days` (90) |
| Name | `candidates` | Medium | Guard (active), Interviewer (own), Admin | 90 d, then replaced by "Purged" |
| Phone, email | `candidates` | Medium | Admin; Guard only in detail drawer while active | 90 d |
| ID proof type/number | `candidates` (number **encrypted**) | **Very high** | Last 4 shown; full number Admin only (audited) | 90 d (consider shorter, e.g. 30 d — decision for Legal) |
| Interview facts (times, room, status) | `interviews` | Low once anonymised | Per role | Kept (anonymised) for statistics |
| Staff accounts | `users` | Medium | Admin | While employed; anonymise on request |
| Audit log | `audit_log` | Medium (staff IP/UA) | Admin | `audit_retention_days` (365) |
| Email bodies | `email_outbox` | Medium (candidate names) | Admin | 90 d (bodies), metadata longer |
| Backups | Encrypted | — | Ops only | ≤ 35 d; purged data disappears from backups as they expire (documented) |

**Minimisation:** ID proof is optional; emails exclude phone/ID; exports exclude contact details by default; SSE payloads exclude contact details; logs exclude personal data.

## 5. Functional requirements

| ID | Requirement |
|----|-------------|
| FR-PR-1 | **Retention setting** `retention_days` (default 90) in Module 02. |
| FR-PR-2 | **Nightly purge job** (02:00 company time): for candidates whose interview `exited_at < now − retention_days` (or auto-closed): delete the photo object; overwrite `full_name`→"Purged", `phone`/`email`/`id_proof_*`→NULL; set `purged_at`; blank `email_outbox` bodies and recipient addresses of candidate-related mails; keep interview rows (anonymised). Runs in batches, resumable, idempotent. |
| FR-PR-3 | **Orphan sweeper:** photo objects with no matching candidate row (from failed check-ins) are deleted after 24 h. |
| FR-PR-4 | **Erasure on request:** Admin action "Erase candidate now" performs the same purge immediately (reason required, audited as `CANDIDATE_ERASED`). Not allowed while the candidate is still inside. |
| FR-PR-5 | **Photos are never public.** Private bucket, no listing, server-side encryption (SSE-S3/KMS or MinIO SSE), keys random and PII-free. Access via the app's authorised endpoint (or ≤ 60 s signed URL). |
| FR-PR-6 | **Encryption in transit:** HTTPS only (TLS 1.2+), HSTS; DB and object-store connections use TLS. |
| FR-PR-7 | **Encryption at rest:** disk/volume encryption for PostgreSQL; AES-256-GCM **column encryption** for `id_proof_number` with key from a secret manager / KMS (key id stored with ciphertext to allow rotation). |
| FR-PR-8 | **Visibility rules enforced in queries** (not just UI): Guard queries only `status != EXITED`; Interviewer queries `interviewer_id = me`; Admin full. |
| FR-PR-9 | **Consent/notice text** shown on the check-in form, wording from Legal; the guard confirms the candidate has been informed (checkbox stored on the interview: `notice_acknowledged = true`). |
| FR-PR-10 | **Logs:** structured logs never include names, phones, emails, ID numbers, tokens or request bodies; a log-scrubbing test guards this. |
| FR-PR-11 | **Secrets** (DB password, SMTP creds, encryption keys) only from environment/secret manager, never in the repo or images. |
| FR-PR-12 | A **Privacy Impact Assessment** is completed and signed off before go-live. |

## 6. Threat model (simple)

| Threat | Mitigation |
|--------|------------|
| Stolen/guessed password | Argon2id, lockout, strong policy, per-IP rate limit; (Phase 3) SSO/2FA |
| Shared-desk tablet left logged in | Idle timeout, absolute 12 h session, kiosk mode, no password saving |
| Interviewer views another's candidates (IDOR) | Owner-filtered queries; automated authorisation tests on every endpoint |
| Forwarded acknowledge link | 256-bit single-purpose token bound to one alert; audit IP/UA; optional login requirement; limited info shown |
| Mail scanner auto-clicking | Acknowledge needs a `POST` button click |
| SQL injection | Parameterised JPA/jOOQ only; no string-built SQL |
| XSS | React escaping, strict CSP, HTML-escaped email templates, no `dangerouslySetInnerHTML` |
| CSRF | Same-site cookies + CSRF token on all state changes |
| Malicious upload (fake image, EXIF, polyglot) | Magic-byte check, decode, **re-encode**, size cap, no execution paths, bucket without public access |
| Brute-force on public ack endpoint | Rate limits, uniform responses, unguessable tokens |
| Insider misuse (admin browsing data) | Least privilege, audited sensitive views/exports, quarterly access review |
| Data left in backups/logs | Short backup retention, no PII in logs |
| Leaked photo URL | No permanent URLs; ≤ 60 s signed URLs; `Cache-Control: no-store` |
| Dependency vulnerabilities | Dependabot/OWASP Dependency-Check + SBOM in CI; patch window policy |
| DoS | Reverse-proxy rate limit, request size limits, SSE connection caps |

## 7. Data

Columns: `candidates.purged_at`, `candidates.id_proof_number_enc` (+ key id), `interviews.notice_acknowledged`. Tables for the purge job itself: none (state in `purged_at`), run summary in audit.

## 8. API

| Method | Path | Role | Purpose |
|--------|------|------|---------|
| POST | `/api/admin/candidates/{id}/erase` | ADMIN | Immediate erasure `{reason}` |
| GET | `/api/admin/candidates/{id}/id-number` | ADMIN | Reveal full ID number (audited) |
| GET | `/api/admin/privacy/retention-status` | ADMIN | Next run, last run counts, candidates due |
| POST | `/api/admin/privacy/retention-run` | ADMIN | Run purge now (dry-run option) |

## 9. Low-level design (Java)

```
privacy/
  RetentionService           // purgeCandidate(id), findDue(cutoff, batch), dryRun
  RetentionJob               // Quartz cron 02:00, batches of 100, stops on error and reports
  OrphanPhotoSweeper         // lists object store prefix, compares with DB, deletes old orphans
  FieldEncryptor             // AES-GCM, random 96-bit IV, keyId prefix; KeyProvider (env / KMS)
  ErasureController, PrivacyAdminController
  LogSanitizer / ArchUnit tests  // forbid logging entity fields marked @Personal
common/
  @Personal annotation       // marks PII fields; used by log filter, DTO review checklist and ArchUnit rules
```

Purge order for one candidate (idempotent): 1) delete photo object (ignore "not found") → 2) in one DB transaction: blank PII, set `purged_at`, blank related email bodies, write audit → so a crash between steps just means the next run finishes the job.

## 10. Secure-operations checklist (go-live)

- [ ] HTTPS with valid certificate; HSTS; camera works on tablet.
- [ ] DB not reachable from the internet; app has least-privilege DB role; audit role separation applied.
- [ ] Object store private; encryption on; lifecycle rule as backstop at `retention_days + 7`.
- [ ] Secrets in secret manager; rotated; no secrets in Git (secret scanning on).
- [ ] Backups encrypted, restore tested, ≤ 35-day retention.
- [ ] Admin MFA via company SSO (Phase 3) or strong-password + monitored access until then.
- [ ] Penetration test / security review finished; findings fixed.
- [ ] PIA signed; notice text approved; retention period approved.
- [ ] Incident response contact and breach-notification steps documented.
- [ ] Monitoring: failed logins spike, purge job failure, outbox FAILED, timers overdue.

## 11. Edge cases

| Case | Behaviour |
|------|-----------|
| Purge job fails halfway | Resumes next run; idempotent; alert raised if a candidate is overdue by > 2 days |
| Candidate still inside after retention (absurd) | Never purged while not EXITED |
| Retention shortened from 90 to 30 | Next run purges the newly eligible; confirmation dialog warns about irreversible deletion |
| Retention lengthened | No effect on already purged data |
| Key rotation | New key id for new writes; old ciphertext re-encrypted by a background task; old key kept until done |
| Legal hold on a candidate | Out of scope for MVP; a `legal_hold` flag is a Phase 3 option |
| Erasure requested but interview still referenced in reports | Stats remain (anonymised) |
| Staff leaves company | Deactivate; anonymise name/email on request while keeping audit continuity via user id |

## 12. Acceptance criteria

1. A candidate exited 91 days ago has no photo object, name "Purged", no phone/email/ID after the nightly run; their interview still counts in reports.
2. A guard cannot retrieve an exited candidate's photo (403/404).
3. ID number is unreadable in the database dump; the UI shows only the last 4 characters.
4. No PII appears in application logs during a full E2E run (automated scan).
5. Photo URLs stop working after 60 s / without a session.
6. Purge run and erasures appear in the audit log with counts.

## 13. Tests

Unit: encryptor round-trip + key rotation, retention cutoff maths. Integration: purge with MinIO + Postgres, crash between steps, idempotent re-run, visibility rules per role. Security: OWASP ZAP baseline scan in CI, authorisation matrix test, log-scrub test, upload fuzz (polyglot/EXIF samples).

## 14. Effort

Foundations (TLS config, encryption, private storage) ~3 d · Purge/erasure/sweeper ~5 d · Admin UI ~1.5 d · Security hardening + tests ~5 d · PIA/pen-test support (non-dev) ~ → **≈ 14.5 person-days** (spread over phases).
