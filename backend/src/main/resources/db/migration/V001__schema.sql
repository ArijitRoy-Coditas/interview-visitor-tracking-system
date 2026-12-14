-- Interview Visitor Tracking System: core schema (see docs/database-schema.md)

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

CREATE TABLE user_tokens (
  id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id    uuid NOT NULL REFERENCES users(id),
  type       text NOT NULL CHECK (type IN ('INVITE','PASSWORD_RESET')),
  token_hash text NOT NULL UNIQUE,
  expires_at timestamptz NOT NULL,
  used_at    timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE app_settings (
  key        text PRIMARY KEY,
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

CREATE TABLE candidates (
  id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  full_name            text NOT NULL,
  phone                text,
  email                text,
  id_proof_type        text,
  id_proof_number_enc  bytea,
  id_proof_last4       text,
  photo_key            text,
  photo_content_type   text,
  created_at           timestamptz NOT NULL DEFAULT now(),
  purged_at            timestamptz
);
CREATE INDEX ix_candidates_phone ON candidates (phone);
CREATE INDEX ix_candidates_email ON candidates (lower(email));

CREATE TABLE ref_counters (
  day date PRIMARY KEY,
  n   int NOT NULL
);

CREATE TABLE interviews (
  id                   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  public_ref           text NOT NULL UNIQUE,
  client_request_id    uuid NOT NULL UNIQUE,
  candidate_id         uuid NOT NULL REFERENCES candidates(id),
  position             text NOT NULL,
  interviewer_id       uuid NOT NULL REFERENCES users(id),
  room_id              uuid NOT NULL REFERENCES rooms(id),
  checked_in_by        uuid NOT NULL REFERENCES users(id),
  notice_acknowledged  boolean NOT NULL DEFAULT false,

  status               text NOT NULL CHECK (status IN
                        ('CHECKED_IN','IN_INTERVIEW','OVERTIME','EXTENDED','TERMINATED','EXITED')),
  allotted_minutes     int  NOT NULL CHECK (allotted_minutes BETWEEN 1 AND 480),
  max_extensions       int  NOT NULL CHECK (max_extensions >= 0),
  extensions_used      int  NOT NULL DEFAULT 0,
  current_cycle_no     int  NOT NULL DEFAULT 0,
  deadline_at          timestamptz NOT NULL,

  checked_in_at        timestamptz NOT NULL,
  started_at           timestamptz,
  overtime_started_at  timestamptz,
  terminated_at        timestamptz,
  exited_at            timestamptz,
  exited_by            uuid REFERENCES users(id),
  exit_type            text CHECK (exit_type IN ('NORMAL','AUTO_CLOSED','ADMIN_FORCED')),
  status_at_exit       text,
  exit_time_backdated  boolean NOT NULL DEFAULT false,
  left_flag            boolean NOT NULL DEFAULT false,
  exit_note            text,

  created_at           timestamptz NOT NULL DEFAULT now(),
  updated_at           timestamptz NOT NULL DEFAULT now(),
  version              bigint NOT NULL DEFAULT 0,
  CONSTRAINT ck_ext_limit CHECK (extensions_used <= max_extensions)
);
CREATE INDEX ix_iv_active_deadline  ON interviews (deadline_at) WHERE status NOT IN ('EXITED','TERMINATED');
CREATE INDEX ix_iv_status           ON interviews (status);
CREATE INDEX ix_iv_interviewer_time ON interviews (interviewer_id, checked_in_at DESC);
CREATE INDEX ix_iv_checkin          ON interviews (checked_in_at DESC);
CREATE INDEX ix_iv_room_active      ON interviews (room_id) WHERE status <> 'EXITED';
CREATE INDEX ix_iv_candidate        ON interviews (candidate_id);

CREATE TABLE interview_extensions (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  interview_id      uuid NOT NULL REFERENCES interviews(id),
  extension_no      int  NOT NULL,
  minutes           int  NOT NULL,
  extended_by       uuid NOT NULL REFERENCES users(id),
  extended_at       timestamptz NOT NULL,
  previous_deadline timestamptz NOT NULL,
  new_deadline      timestamptz NOT NULL,
  alert_id          uuid,
  UNIQUE (interview_id, extension_no)
);

CREATE TABLE overtime_alerts (
  id                        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  interview_id              uuid NOT NULL REFERENCES interviews(id),
  cycle_no                  int  NOT NULL,
  status                    text NOT NULL CHECK (status IN ('OPEN','ACKNOWLEDGED','CLOSED')),
  opened_at                 timestamptz NOT NULL,
  closed_at                 timestamptz,
  close_reason              text CHECK (close_reason IN ('EXTENDED','EXITED','TERMINATED')),
  reminder_interval_seconds int NOT NULL,
  max_reminders             int NOT NULL,
  escalate_after_reminders  int NOT NULL,
  reminders_sent            int NOT NULL DEFAULT 0,
  next_reminder_at          timestamptz,
  escalated_at              timestamptz,
  exhausted_at              timestamptz,
  ack_token_hash            text NOT NULL UNIQUE,
  ack_token_expires_at      timestamptz,
  acknowledged_at           timestamptz,
  acknowledged_by           uuid REFERENCES users(id),
  ack_method                text CHECK (ack_method IN ('EMAIL_LINK','DASHBOARD','ADMIN_ON_BEHALF')),
  ack_ip                    text,
  ack_user_agent            text,
  version                   bigint NOT NULL DEFAULT 0,
  UNIQUE (interview_id, cycle_no)
);
CREATE INDEX ix_alert_due ON overtime_alerts (next_reminder_at) WHERE status = 'OPEN';
CREATE INDEX ix_alert_interview ON overtime_alerts (interview_id);

CREATE TABLE email_outbox (
  id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  type                text NOT NULL,
  interview_id        uuid REFERENCES interviews(id),
  alert_id            uuid REFERENCES overtime_alerts(id),
  to_address          text,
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
  related_email_id    uuid REFERENCES email_outbox(id),
  created_at          timestamptz NOT NULL DEFAULT now(),
  sent_at             timestamptz
);
CREATE INDEX ix_outbox_due ON email_outbox (next_attempt_at) WHERE status = 'PENDING';
CREATE INDEX ix_outbox_interview ON email_outbox (interview_id);
CREATE INDEX ix_outbox_status ON email_outbox (status, created_at DESC);

CREATE TABLE email_attempts (
  id            bigserial PRIMARY KEY,
  email_id      uuid NOT NULL REFERENCES email_outbox(id),
  attempted_at  timestamptz NOT NULL DEFAULT now(),
  outcome       text NOT NULL CHECK (outcome IN ('OK','TEMP_FAIL','PERM_FAIL')),
  response_code text,
  response_text text,
  duration_ms   int
);
CREATE INDEX ix_attempts_email ON email_attempts (email_id);

CREATE TABLE audit_log (
  id            bigserial PRIMARY KEY,
  occurred_at   timestamptz NOT NULL DEFAULT now(),
  actor_type    text NOT NULL CHECK (actor_type IN ('USER','SYSTEM','TOKEN')),
  actor_user_id uuid,
  actor_role    text,
  actor_label   text NOT NULL,
  action        text NOT NULL,
  entity_type   text,
  entity_id     text,
  interview_id  uuid,
  details       jsonb,
  ip            text,
  user_agent    text,
  request_id    text,
  prev_hash     bytea,
  row_hash      bytea
);
CREATE INDEX ix_audit_time      ON audit_log (occurred_at DESC);
CREATE INDEX ix_audit_interview ON audit_log (interview_id, occurred_at);
CREATE INDEX ix_audit_actor     ON audit_log (actor_user_id, occurred_at DESC);
CREATE INDEX ix_audit_action    ON audit_log (action, occurred_at DESC);

-- Append-only: nobody can UPDATE or DELETE audit rows. Only the retention job may delete expired rows,
-- by setting the transaction-local flag app.audit_purge = 'on'.
CREATE OR REPLACE FUNCTION audit_log_block_mutation() RETURNS trigger AS $$
BEGIN
  IF TG_OP = 'DELETE' AND current_setting('app.audit_purge', true) = 'on' THEN
    RETURN OLD;
  END IF;
  RAISE EXCEPTION 'audit_log is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_audit_block
  BEFORE UPDATE OR DELETE ON audit_log
  FOR EACH ROW EXECUTE FUNCTION audit_log_block_mutation();
