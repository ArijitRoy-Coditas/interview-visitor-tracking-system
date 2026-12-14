# Module 03 — Candidate Check-in and Photo Capture

**Build order:** 3 · **Depends on:** 01, 02, 04 (creates the interview), 10 · **MVP:** yes

## 1. Purpose

Let the guard register an arriving candidate quickly and reliably: live photo, details, interviewer, room and allotted time. Saving the form starts the interview clock.

## 2. Scope

**In:** the check-in form and API, camera capture in the browser, photo validation/storage, candidate record creation, duplicate protection, starting the interview (via Module 04) and its timer (via Module 05).
**Out:** HR pre-registration, repeat-candidate lookup, badge printing, face detection (all later ideas).

## 3. User stories

**Security Guard**
- As a guard, I take a photo with the tablet/PC camera and see a preview, so I can retake it if blurry.
- As a guard, I fill name, phone, email, position, interviewer and room, with the duration already filled with the default.
- As a guard, I want the form to protect me from double-submitting if I tap twice or the network blinks.
- As a guard, if the candidate is already inside, I'm told right away so I don't create a duplicate.
- As a guard, I can use my phone's camera if the desk PC has none.

**Interviewer**
- As an interviewer, when my candidate is checked in, I see them appear on my dashboard with the photo and room (live, Module 07).

**Admin / HR**
- As an admin, I can see who checked in each candidate and when.

## 4. Functional requirements

| ID | Requirement |
|----|-------------|
| FR-CI-1 | Camera capture with `getUserMedia` (front/back toggle on mobile). Frame is drawn to a canvas, resized to max **1024 px** on the long side, encoded as JPEG (quality ~0.8). Fallback: `<input type="file" accept="image/*" capture>`. |
| FR-CI-2 | Photo is **mandatory**. If the camera is denied or missing, the guard may continue only by choosing the file fallback; a missing photo blocks save. |
| FR-CI-3 | Required: full name (2–100), phone (7–15 digits, optional leading +), email (valid), position (≤ 100), interviewer (active user with role INTERVIEWER), room (active), allotted minutes (within settings range). Optional: ID proof type (enum: Aadhaar, PAN, Passport, Driving licence, Voter ID, Company ID, Other) and number. |
| FR-CI-4 | **Duplicate rule:** reject if the same **phone** or **email** already has an interview not yet *Exited*. Message names the existing interview so the guard can open it. |
| FR-CI-5 | **Room rule:** if the room already has a live interview → `WARN` (guard must confirm, audited as `room_conflict_confirmed`) or `BLOCK` per setting. |
| FR-CI-6 | **Idempotency:** the form generates a `clientRequestId` (UUID). The server stores it uniquely; a retry with the same id returns the **same** interview, not a new one. |
| FR-CI-7 | On success: `checked_in_at = now (server)`, `allotted_minutes` and `max_extensions` copied onto the interview, `deadline_at = checked_in_at + allotted_minutes`, status `CHECKED_IN`, timer scheduled, audit entry `CHECKED_IN`, SSE event to Guard/Interviewer/Admin. |
| FR-CI-8 | The guard cannot back-date or forward-date `checked_in_at`; it is always server time. |
| FR-CI-9 | Server validates the photo itself (never trusts the browser): allowed type by **magic bytes** (JPEG/PNG/WebP), size ≤ 3 MB, decodable image, dimensions sane; then **re-encodes** to JPEG (this strips EXIF/GPS and any embedded payload) and stores it. |
| FR-CI-10 | ID number is encrypted at rest (AES-256-GCM) and only the **last 4 characters** are displayed in the UI; Admin can reveal the full number (audited as `ID_NUMBER_VIEWED`). |
| FR-CI-11 | A consent line is shown on the form ("Photo and details are kept for N days for security and attendance purposes") with N from `retention_days`. The guard ticks **"Candidate has been informed"** (stored as `interviews.notice_acknowledged`); saving is blocked until ticked. |
| FR-CI-12 | After saving, the guard sees a confirmation card (photo, room, interviewer, deadline time) and the form resets for the next candidate. |

## 5. Business rules

- Check-in time and deadline always come from the **server clock**.
- A candidate record belongs to **one** interview in MVP (a returning candidate is entered again; matching is a later feature).
- Only `GUARD` can check in. (Admin can see, not create, so responsibilities stay clear in the audit log.)

## 6. Data

`candidates`: id, full_name, phone, email, id_proof_type, id_proof_number_enc, id_proof_last4, photo_key, photo_content_type, created_at, purged_at.
`interviews`: created here, owned by Module 04 (see schema doc). Includes `client_request_id` (unique), `checked_in_by`, `position`, `interviewer_id`, `room_id`.

Photo object key: `photos/{yyyy}/{mm}/{uuid}.jpg` — **random, non-guessable, contains no personal data**.

## 7. API

| Method | Path | Role | Purpose |
|--------|------|------|---------|
| POST | `/api/guard/check-ins` | GUARD | Multipart: part `data` (JSON) + part `photo` (image). Creates candidate + interview, starts timer. Returns the interview summary. |
| GET | `/api/lookups/interviewers` | GUARD, ADMIN | Dropdown (Module 01) |
| GET | `/api/lookups/rooms` | GUARD, ADMIN | Dropdown with occupancy hint (Module 02) |
| GET | `/api/interviews/{id}/photo` | GUARD, ADMIN, INTERVIEWER (own) | Returns the image bytes via the app (or a redirect to a signed URL valid ~60 s). `Cache-Control: private, no-store`. |

Sample `data` JSON:
```json
{
  "clientRequestId": "8f1c…",
  "fullName": "Asha Verma",
  "phone": "+919800000000",
  "email": "asha@example.com",
  "idProofType": "AADHAAR",
  "idProofNumber": "1234 5678 9012",
  "position": "Java Developer",
  "interviewerId": "…uuid…",
  "roomId": "…uuid…",
  "allottedMinutes": 60,
  "confirmRoomConflict": false
}
```

## 8. Low-level design (Java)

```
checkin/
  CheckInController        // POST /api/guard/check-ins (multipart)
  CheckInService           // orchestrates; @Transactional on DB part only
  CheckInRequest (record), CheckInValidator
  CandidateRepository, Candidate (entity)
photo/
  PhotoService             // validate → re-encode → store → returns key
  PhotoValidator           // magic bytes, size, ImageIO decode
  ObjectStore (interface)  // put/get/delete/presign ; S3ObjectStore, LocalObjectStore (dev)
  PhotoController          // GET /api/interviews/{id}/photo (authorisation check)
privacy/
  FieldEncryptor           // AES-GCM encrypt/decrypt with key from config/KMS (Module 11)
```

`CheckInService.checkIn(request, photoBytes, guard)` steps:
1. Validate input; look up interviewer/room; apply duplicate + room rules.
2. If `clientRequestId` already exists → return the stored interview.
3. `PhotoService.store(photoBytes)` → `photoKey` (outside DB transaction).
4. **One DB transaction:** insert candidate → call `InterviewService.createCheckedIn(...)` (Module 04) → insert audit entry → register an *after-commit* hook.
5. **After commit:** `TimerService.scheduleDeadline(interview)` (Module 05) and publish `InterviewCheckedIn` event (Module 07).
6. If step 4 fails: delete the uploaded photo; a nightly **orphan sweeper** removes any photo object with no candidate row (covers crashes between steps).

> Why schedule after commit? So a timer can never exist for a check-in that was rolled back. And if the app crashes between commit and scheduling, the **reconcile job** (Module 05) creates the timer anyway.

## 9. Edge cases

| Case | Behaviour |
|------|-----------|
| Camera permission denied / no camera | Clear message + file fallback; photo still mandatory |
| Page not on HTTPS | Camera unavailable → banner "Open via the secure address" (ops issue) |
| Guard taps Save twice / network retry | Same `clientRequestId` → one interview |
| Network drops during save | Form keeps data and photo in memory; "Retry" button; no partial interview (DB transaction) |
| Photo upload ok, DB fails | Photo deleted immediately, or removed by sweeper |
| Interviewer deactivated between page load and save | Server rejects: "Interviewer is not active — pick another" |
| Same candidate arrives twice (e.g. second round same day, first not exited) | Duplicate rule blocks until the first is *Exited* |
| Candidate declines photo | Not allowed to check in by policy; HR decision outside system (Admin may later configure `photo_required=false` — out of scope) |
| Very long names, unicode, emoji | Accepted up to length limits; output always HTML-escaped |
| Time-of-check vs time-of-use for room conflict | Re-checked inside the transaction |
| Huge photo or non-image file | Rejected (413 / 415) before any processing beyond size check |

## 10. Security & privacy notes

- Photos live in a **private** bucket; no public URLs; access only through the authorisation check.
- Never log request bodies; never put names or phone numbers in object keys, URLs or log lines.
- Rate limit check-ins per guard (e.g. 30/min) to blunt abuse.
- The ID number is the most sensitive field — encrypted, masked, view audited.

## 11. Acceptance criteria

1. Saving with valid data creates exactly one interview with `deadline_at = checked_in_at + allotted`.
2. Double-submit with the same `clientRequestId` returns the same interview.
3. A non-image renamed `.jpg` is rejected.
4. A downloaded stored photo contains no EXIF.
5. Candidate with a live interview cannot be checked in again.
6. A guard on a phone can complete a check-in using the rear camera.
7. Interviewer's dashboard shows the new candidate without refresh.

## 12. Tests

Unit: validator, photo re-encode (EXIF stripped), duplicate logic. Integration: full check-in with Testcontainers (Postgres + MinIO), idempotency, rollback cleans photo. UI/E2E (Playwright, fake camera device flag): capture → save → card shown. Manual: real tablet camera, iOS Safari + Android Chrome.

## 13. Effort

Backend ~4 d · Frontend (camera component, form, responsive) ~5 d · Tests ~2 d → **≈ 11 person-days**.
