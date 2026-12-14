# Database Schema (PostgreSQL 16)

Conventions: UUID primary keys (`gen_random_uuid()`), all times `timestamptz` stored in **UTC**, `created_at/updated_at` on mutable tables, `version bigint` for optimistic locking where concurrent edits are possible. Migrations by **Flyway** (`V001__...sql`). Quartz tables (`QRTZ_*`) and Spring Session tables are created by their own migrations and are not shown.

## 1. Relationship diagram

```mermaid
erDiagram
    users ||--o{ interviews : "interviewer_id"
    users ||--o{ interviews : "checked_in_by"
    users ||--o{ user_tokens : has
    rooms ||--o{ interviews : "room_id"
    candidates ||--|| interviews : "candidate_id"
    interviews ||--o{ overtime_alerts : "one per cycle"
    interviews ||--o{ interview_extensions : "max 2 by default"
    overtime_alerts ||--o{ email_outbox : "alert_id"
    interviews ||--o{ email_outbox : "interview_id"
    email_outbox ||--o{ email_attempts : "each try"
    interviews ||--o{ audit_log : "interview_id"
    users ||--o{ audit_log : "actor_user_id"

    users {
      uuid id PK
      text email UK
      text role "GUARD|INTERVIEWER|ADMIN"
      boolean active
    }
    candidates {
      uuid id PK
      text full_name
      text photo_key
      timestamptz purged_at
    }
    interviews {
      uuid id PK
      text public_ref UK
      text status
      int extensions_used
      timestamptz deadline_at
    }
    overtime_alerts {
      uuid id PK
      int cycle_no
      text status "OPEN|ACKNOWLEDGED|CLOSED"
      int reminders_sent
    }
```

## 2. Tables

### users
```sql
CREATE TABLE users (
  id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  name                 text        NOT NULL,
  email                text        NOT NULL,
  phone                text,
  role                 text        NOT NULL CHECK (role IN ('GUARD','INTERVIEWER','ADMIN')),
  password_hash        text        NOT NULL,
  active               boolean     NOT NULL DEFAULT true,
  must_change_password boolean     NOT NULL DEFAULT true,
  failed_attempts      int         NOT NULL DEFAULT 0,
  locked_until         timestamptz,
  last_login_at        timestamptz,
  created_by           uuid REFERENCES users(id),
  created_at           timestamptz NOT NULL DEFAULT now(),
  updated_at           timestamptz NOT NULL DEFAULT now(),
  version              bigint      NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX ux_users_email ON users (lower(email));
```

### user_tokens
```sql
CREATE TABLE user_tokens (
  id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id    uuid NOT NULL REFERENCES users(id),
  type       text NOT NULL CHECK (type IN ('INVITE','PASSWORD_RESET')),
  token_hash text NOT NULL UNIQUE,            -- SHA-256 of the token; the token itself is never stored
  expires_at timestamptz NOT NULL,
  used_at    timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);
```

### app_settings and rooms
```sql
CREATE TABLE app_settings (
  key        text PRIMARY KEY,                -- e.g. 'default_interview_minutes'
  value      text NOT NULL,
  updated_by uuid REFERENCES users(id),
  updated_at timestamptz NOT NULL DEFAULT now(),
  version    bigint NOT NULL DEFAULT 0
);

CREATE TABLE rooms (
  id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  name          text NOT NULL,
  location_note text,
  active        boolean NOT NULL DEFAULT true,
  created_at    timestamptz NOT NULL DEFAULT now(),
  updated_at    timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX ux_rooms_name ON rooms (lower(name));
```

### candidates
```sql
CREATE TABLE candidates (
  id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  full_name            text NOT NULL,
  phone                text,
  email                text,
  id_proof_type        text,
  id_proof_number_enc  bytea,                 -- AES-256-GCM ciphertext (key id prefixed)
  id_proof_last4       text,
  photo_key            text,                  -- object-store key, e.g. photos/2026/12/<uuid>.jpg
  photo_content_type   text,
  created_at           timestamptz NOT NULL DEFAULT now(),
  purged_at            timestamptz            -- set by retention job; PII columns are NULL/'Purged' afterwards
);
```

### interviews (one row per visit)
```sql
CREATE TABLE interviews (
  id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  public_ref           text NOT NULL UNIQUE,                    -- IV-20261214-0007
  client_request_id    uuid NOT NULL UNIQUE,                    -- check-in idempotency
  candidate_id         uuid NOT NULL REFERENCES candidates(id),
  position             text NOT NULL,
  interviewer_id       uuid NOT NULL REFERENCES users(id),
  room_id              uuid NOT NULL REFERENCES rooms(id),
  checked_in_by        uuid NOT NULL REFERENCES users(id),
  notice_acknowledged  boolean NOT NULL DEFAULT false,          -- guard confirmed privacy notice was shown

  status               text NOT NULL CHECK (status IN
                        ('CHECKED_IN','IN_INTERVIEW','OVERTIME','EXTENDED','TERMINATED','EXITED')),
  allotted_minutes     int  NOT NULL CHECK (allotted_minutes BETWEEN 5 AND 480),
  max_extensions       int  NOT NULL CHECK (max_extensions >= 0),   -- snapshot of the setting at check-in
  extensions_used      int  NOT NULL DEFAULT 0 CHECK (extensions_used <= max_extensions),
  current_cycle_no     int  NOT NULL DEFAULT 0,                  -- 0 = first deadline, n = after nth extension
  deadline_at          timestamptz NOT NULL,                     -- the current deadline (source of truth for timers)

  checked_in_at        timestamptz NOT NULL,
  started_at           timestamptz,
  overtime_started_at  timestamptz,                              -- first time it went over
  terminated_at        timestamptz,
  exited_at            timestamptz,
  exited_by            uuid REFERENCES users(id),
  exit_type            text CHECK (exit_type IN ('NORMAL','AUTO_CLOSED','ADMIN_FORCED')),
  status_at_exit       text,
  exit_time_backdated  boolean NOT NULL DEFAULT false,
  left_flag            boolean NOT NULL DEFAULT false,           -- interviewer says candidate already left (Phase 2)
  exit_note            text,

  created_at           timestamptz NOT NULL DEFAULT now(),
  updated_at           timestamptz NOT NULL DEFAULT now(),
  version              bigint NOT NULL DEFAULT 0
);
CREATE INDEX ix_iv_active_deadline  ON interviews (deadline_at) WHERE status <> 'EXITED' AND status <> 'TERMINATED';
CREATE INDEX ix_iv_status           ON interviews (status);
CREATE INDEX ix_iv_interviewer_time ON interviews (interviewer_id, checked_in_at DESC);
CREATE INDEX ix_iv_checkin          ON interviews (checked_in_at DESC);
CREATE INDEX ix_iv_room_active      ON interviews (room_id) WHERE status <> 'EXITED';
-- Duplicate protection: one live interview per candidate identity is checked in code (phone/email on candidates).
```

### interview_extensions
```sql
CREATE TABLE interview_extensions (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  interview_id     uuid NOT NULL REFERENCES interviews(id),
  extension_no     int  NOT NULL,                  -- 1, 2
  minutes          int  NOT NULL,
  extended_by      uuid NOT NULL REFERENCES users(id),
  extended_at      timestamptz NOT NULL,
  previous_deadline timestamptz NOT NULL,
  new_deadline     timestamptz NOT NULL,
  alert_id         uuid,                            -- the acknowledged alert that allowed it
  UNIQUE (interview_id, extension_no)               -- hard guarantee against double extension
);
```

### overtime_alerts (one per interview per cycle)
```sql
CREATE TABLE overtime_alerts (
  id                       uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  interview_id             uuid NOT NULL REFERENCES interviews(id),
  cycle_no                 int  NOT NULL,
  status                   text NOT NULL CHECK (status IN ('OPEN','ACKNOWLEDGED','CLOSED')),
  opened_at                timestamptz NOT NULL,
  closed_at                timestamptz,
  close_reason             text CHECK (close_reason IN ('EXTENDED','EXITED','TERMINATED')),

  -- settings snapshot taken when the alert opens
  reminder_interval_seconds int NOT NULL,
  max_reminders             int NOT NULL,
  escalate_after_reminders  int NOT NULL,

  reminders_sent           int NOT NULL DEFAULT 0,
  next_reminder_at         timestamptz,
  escalated_at             timestamptz,
  exhausted_at             timestamptz,

  ack_token_hash           text NOT NULL UNIQUE,
  ack_token_expires_at     timestamptz,
  acknowledged_at          timestamptz,
  acknowledged_by          uuid REFERENCES users(id),     -- NULL when done via token link
  ack_method               text CHECK (ack_method IN ('EMAIL_LINK','DASHBOARD','ADMIN_ON_BEHALF')),
  ack_ip                   inet,
  ack_user_agent           text,
  version                  bigint NOT NULL DEFAULT 0,
  UNIQUE (interview_id, cycle_no)
);
CREATE INDEX ix_alert_due ON overtime_alerts (next_reminder_at) WHERE status = 'OPEN';
CREATE INDEX ix_alert_interview ON overtime_alerts (interview_id);
```

### email_outbox and email_attempts
```sql
CREATE TABLE email_outbox (
  id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  type                text NOT NULL,
  interview_id        uuid REFERENCES interviews(id),
  alert_id            uuid REFERENCES overtime_alerts(id),
  to_address          text,                       -- blanked by retention job for candidate-related mails
  cc_addresses        text,
  subject             text NOT NULL,
  body_html           text,
  body_text           text,
  status              text NOT NULL CHECK (status IN ('PENDING','SENDING','SENT','FAILED','SUPERSEDED')),
  attempts            int  NOT NULL DEFAULT 0,
  next_attempt_at     timestamptz NOT NULL DEFAULT now(),
  lease_until         timestamptz,
  last_error          text,
  provider_message_id text,
  idempotency_key     text NOT NULL UNIQUE,
  related_email_id    uuid REFERENCES email_outbox(id),   -- set on admin resend
  created_at          timestamptz NOT NULL DEFAULT now(),
  sent_at             timestamptz
);
CREATE INDEX ix_outbox_due ON email_outbox (next_attempt_at) WHERE status = 'PENDING';
CREATE INDEX ix_outbox_interview ON email_outbox (interview_id);

CREATE TABLE email_attempts (
  id            bigserial PRIMARY KEY,
  email_id      uuid NOT NULL REFERENCES email_outbox(id),
  attempted_at  timestamptz NOT NULL DEFAULT now(),
  outcome       text NOT NULL CHECK (outcome IN ('OK','TEMP_FAIL','PERM_FAIL')),
  response_code text,
  response_text text,
  duration_ms   int
);
```

### audit_log (append-only)
```sql
CREATE TABLE audit_log (
  id            bigserial PRIMARY KEY,
  occurred_at   timestamptz NOT NULL DEFAULT now(),
  actor_type    text NOT NULL CHECK (actor_type IN ('USER','SYSTEM','TOKEN')),
  actor_user_id uuid,
  actor_role    text,
  actor_label   text NOT NULL,                    -- name snapshot, e.g. 'P. Mehta' / 'Timer'
  action        text NOT NULL,
  entity_type   text,
  entity_id     text,
  interview_id  uuid,
  details       jsonb,
  ip            inet,
  user_agent    text,
  request_id    text,
  prev_hash     bytea,                            -- Phase 3 tamper-evidence
  row_hash      bytea
);
CREATE INDEX ix_audit_time      ON audit_log (occurred_at DESC);
CREATE INDEX ix_audit_interview ON audit_log (interview_id, occurred_at);
CREATE INDEX ix_audit_actor     ON audit_log (actor_user_id, occurred_at DESC);
CREATE INDEX ix_audit_action    ON audit_log (action, occurred_at DESC);
-- REVOKE UPDATE, DELETE ON audit_log FROM app_user;  + trigger blocking UPDATE/DELETE
```

## 3. Integrity rules the database enforces (belt and braces with the code)

| Rule | How |
|------|-----|
| Max extensions never exceeded | `CHECK (extensions_used <= max_extensions)` + `UNIQUE (interview_id, extension_no)` |
| One alert per deadline cycle | `UNIQUE (interview_id, cycle_no)` |
| No duplicate emails | `UNIQUE (idempotency_key)` |
| No duplicate check-in on retry | `UNIQUE (client_request_id)` |
| Valid statuses only | `CHECK` constraints |
| Audit cannot be edited | privileges + trigger |
| Case-insensitive unique email / room name | unique index on `lower(...)` |

## 4. Data volume (1 year, ~200 interviews/day)

~70k interviews, ~70k candidates, ~100k alerts, ~400k outbox rows, ~1.5M audit rows. Comfortably small for PostgreSQL on a single node.
