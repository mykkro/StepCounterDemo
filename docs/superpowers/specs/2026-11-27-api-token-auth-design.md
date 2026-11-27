# API Token Authentication — Design

**Date:** 2026-11-27
**Status:** Approved for planning

## Goal

Replace username + password sync login with a server-generated API token, so that an
admin/coach can onboard users who do not have (or should not need) a password. The admin
generates a token on the server, sends it to the user, and the user pastes it into the app's
Settings together with the server URL (typed separately).

## Decisions

| Topic | Decision |
|-------|----------|
| Token role | Exchanged for the existing short-lived JWT via `POST /api/devices/auth`. JWT, session, and training-plan pairing flow unchanged. |
| Delivery to phone | Pasted into Settings. Server URL is a separate, typed field. No QR, deep link, or combined setup string. |
| Scope | One active token per user; usable from any number of devices. |
| Username/password | Removed entirely (app and API 1.1 auth). No fallback. |
| API version | New contract version 1.1; app requires server version ≥ 1.1. |

## Part 1 — API contract (`server/1.1/API.md`)

Create `server/1.1/API.md` as a copy of `server/1.0/API.md` with the changes below. The
1.0 documents stay as they are. `server/1.0/test-client` is **not** ported (server-side concern).

### Version endpoint

`GET /api/devices/stepcounter/version` returns `"version": "1.1"` (and its release date).

### `POST /api/devices/auth`

Request body:

```json
{
  "api_token":   "sct_...",
  "device_guid": "550e8400-e29b-41d4-a716-446655440002",
  "device_type": "stepcounter"
}
```

| Field         | Type   | Required | Description |
|---------------|--------|----------|-------------|
| `api_token`   | string | ✓        | Server-generated API token of the client user |
| `device_guid` | string | ✓        | Unchanged from 1.0 |
| `device_type` | string | ✓        | Must be `"stepcounter"` |

`username` and `password` are no longer accepted.

Response 200: unchanged from 1.0 (`token`, `session_guid`, `expires_in`, same JWT claims;
`sub` is still the client user GUID). The device is auto-registered on first auth (upsert on
`device_guid`) exactly as in 1.0.

Errors (each with a JSON body `{"error": "<CODE>", "detail": "<optional text>"}`):

| HTTP | `error` | Condition |
|------|---------|-----------|
| 400  | `MALFORMED` | Missing or invalid fields |
| 401  | `INVALID_TOKEN` | Unknown or revoked API token |
| 403  | `DEVICE_INACTIVE` | The device is registered but deactivated |
| 422  | `UNKNOWN_DEVICE_TYPE` | Unknown `device_type` |
| 429  | `RATE_LIMITED` | Too many auth attempts; may include a `Retry-After` header |

`expires_in` is the JWT lifetime in seconds; clients must use the returned value and not
assume 3600.

The server must not log the request body of `/api/devices/auth` (it contains the token).

### Token requirements (normative, for the server implementer)

- Opaque, server-generated, at least 128 bits of cryptographic randomness.
- Suggested format: `sct_` + base64url characters (recognizable when pasted or in logs).
  The prefix is a recommendation; clients must not depend on it.
- Exactly one active token per user. Generating a new token immediately revokes the previous one.
- The server stores only a SHA-256 hash of the token, never the token itself. (A fast hash is
  sufficient because the token is high-entropy.)
- The token does not expire on its own; it is valid until revoked or regenerated.
- **Accepted limitation:** revoking a token does not invalidate JWTs already issued from it;
  those remain valid until their normal expiry (≤ 1 hour).

### Measurements endpoint

`POST /api/devices/measurements/stepcounter` — unchanged from 1.0.

### Open question for the server team (not changed in 1.1)

Background sync re-authenticates whenever the JWT expires, so a server "session" is an
arbitrary slice of time (about an hour), not a meaningful unit such as a workout. This was
already true in 1.0. If training-plan pairing needs sessions to mean something, that needs
its own design.

## Part 2 — App changes

### `ApiClient`

- `authenticate(host: String, apiToken: String, deviceGuid: String): AuthResult` sends
  `{api_token, device_guid, device_type}`.
- `AuthResult.InvalidCredentials` is renamed `AuthResult.InvalidToken`; returned for HTTP 400 and 401.
  (400 stays mapped to `InvalidToken` as a fallback; the app does not parse the error body.)
- New `AuthResult.DeviceRejected` for HTTP 403; `SyncEngine` maps it to `SyncFailure.DEVICE_REJECTED`
  and Test connection shows the existing "device rejected" message.
- 429 and other codes stay `AuthResult.Failure` (sync retries later).
- `checkApiVersion` treats versions below 1.1 as `Incompatible`.
- The token is sent as given; the app does not validate its format.

### `CredentialStore`

- Remove `username` and `password`.
- Add `apiToken: String`, stored encrypted with the existing `SecretCipher`
  (pref key `api_token_enc`). Setting a non-empty value clears `needsReentry`.
- Rename the JWT property `token` → `jwt` and `tokenExpiresAt` → `jwtExpiresAt`
  (pref keys `jwt_token_enc` and `jwt_expires_at` unchanged).
- `hasCredentials()` = `host.isNotBlank() && apiToken.isNotEmpty()`.
- `clearSecrets()` removes the API token, JWT, and JWT expiry.
- Permanent decryption failure behaves as today: secrets wiped, `needsReentry = true`.

### Upgrade of existing installs

`migratePlaintext()` is replaced by `migrate()`, called from the same place
(`StepCounterApplication.credentials`). It:

1. Always removes legacy plaintext `jwt_token` if present.
2. Detects whether any legacy credential exists: a **non-empty** value under `server_username`,
   `server_password_enc`, or legacy plaintext `server_password`. (An empty `server_username`
   only means Settings was saved with blank fields; it is not a configured install.)
3. Removes `server_username`, `server_password_enc`, and `server_password` (whether empty or not).
4. Only if step 2 found a legacy credential: removes the cached encrypted JWT and its expiry
   and sets `needsReentry = true`.

`migrate()` runs on every app start, so it must never touch the API token or the cached JWT
of an already-migrated install. It is idempotent: a second call finds nothing and changes
nothing. Host and `humanId` are kept. Unsynced measurements stay in the local database and upload after a
token is saved.

Effect: `SyncEngine` reports `AUTH_FAILED` (existing `needsReentry` check) rather than
silently going to `NotConfigured`, and Settings shows the re-entry hint.

### Settings (`SettingsViewModel`, `SettingsScreen`)

- Username and password fields are replaced by a single **API token** field: masked by
  default, with a show/hide toggle so a pasted value can be checked.
- `save()` stores `host.trim()` and `apiToken.trim()`, clears the cached JWT, and
  schedules/cancels periodic sync as today.
- When `needsReentry` is true, the screen shows a hint asking the user to paste an API token.
- "Test connection": version check (≥ 1.1), then `authenticate` with the trimmed token.
  `InvalidToken` shows the invalid-token message.

### `SyncEngine`

- Authenticates with `credentials.apiToken`; uses `credentials.jwt` for the cached JWT.
- `InvalidToken` → clear JWT, report `AUTH_FAILED` (same flow as today's invalid credentials).

### Switching to another user's token

A phone may be handed to another person and given that person's token while it still holds
unsynced windows of the previous user. Measurements carry the `humanId` of the current login,
so without a guard those windows would be uploaded as the new user's steps.

- `CredentialStore` gets `tokenChangedAt: Long` (pref `api_token_changed_at`, default 0) and a
  constructor clock (`clock: () -> Long = System::currentTimeMillis`). The `apiToken` setter
  sets `tokenChangedAt = clock()` whenever a non-empty value different from the stored one is
  written. `clearSecrets()` and `migrate()` do not touch it.
- On a successful auth, `SyncEngine` compares the stored `humanId` with the JWT `sub`. If the
  stored one is non-empty and different, the user changed: before uploading anything it marks
  every unsynced, not-yet-rejected window that started before `tokenChangedAt` with
  `sync_error = "OTHER_USER"` (plus any window sharing a `sync_guid` with such a window, so an
  upload unit is never split). Then it stores the new `humanId` and recomputes the upload units,
  so only windows recorded after the token change are sent.
- If the user change is detected on a re-auth in the middle of a run, the run stops after the
  batches already sent and returns `Success` with the counts so far; the next run picks up
  the remaining windows.
- First-ever configuration (stored `humanId` empty) and a new token for the same user
  (same `sub`) mark nothing.
- `OTHER_USER` windows are never uploaded, stay in local history and CSV export, and are not
  counted as "rejected by server". `StepDao` gets
  `markOtherUser(cutoffMs: Long): Int` and `observeOtherUserCount(): Flow<Int>`;
  `observeRejectedCount()` excludes `OTHER_USER`. Settings shows
  "Records of the previous user, not uploaded: N (included in CSV export)" when N > 0.

### Strings (cs default + en)

- Remove `settings_username`, `settings_password`.
- Add `settings_api_token` ("API token" / "API token"), show/hide content descriptions,
  and a re-entry hint ("Vložte API token od správce" / "Paste the API token from your administrator").
- `sync_auth_failed` → "Neplatný nebo zrušený API token" / "Invalid or revoked API token".

### README

Update the security bullet (API token and JWT encrypted with a Keystore key) and the sync
setup instructions (server URL + pasted API token; server must be API 1.1+).

## Error handling summary

| Situation | App behaviour |
|-----------|---------------|
| Server is API 1.0 | Test connection: "incompatible server version"; sync fails with existing `SyncFailure.INCOMPATIBLE_SERVER` |
| Token unknown/revoked (401) | JWT cleared, `AUTH_FAILED`, invalid-token message |
| Token revoked while JWT still valid | Uploads continue until JWT expiry, then `AUTH_FAILED` |
| Keystore key lost | Secrets wiped, `needsReentry`, user pastes token again |
| Upgraded from password install | Old secrets wiped, `needsReentry`, user pastes token |
| Pasted with whitespace/newline | Trimmed on save and on test |
| Device deactivated on server (auth 403) | `DEVICE_REJECTED`, existing "device rejected" message |
| Auth rate-limited (429) | Retry later (existing `Retry` path) |
| Another user's token pasted with unsynced windows | Older windows marked `OTHER_USER`, not uploaded, counted in Settings; newer ones upload as the new user |

## Testing (TDD)

- **ApiClientTest:** auth request body contains `api_token`, `device_guid`, `device_type` and no
  `username`/`password`; 401 and 400 → `InvalidToken`; 200 parses JWT `sub`; version `1.0` →
  `Incompatible`, `1.1` and `2.0` → `Compatible`.
- **CredentialStoreTest:** API token is stored encrypted (not plaintext in prefs);
  `hasCredentials` requires host and token; `migrate()` from a username/password install removes
  the legacy keys and sets `needsReentry`; `migrate()` on a clean install leaves `needsReentry` false;
  `migrate()` is idempotent; setting a token clears `needsReentry`.
- **SyncEngineTest:** existing tests switched from password to token; `InvalidToken` → `AUTH_FAILED`
  with JWT cleared; auth 403 → `DEVICE_REJECTED`; switching to another user's token keeps older
  windows back and uploads only newer ones; same user and first configuration upload everything.
- **StepDaoTest:** `markOtherUser` marks windows before the cutoff and whole `sync_guid` groups,
  leaves synced/rejected/newer windows alone; rejected count excludes `OTHER_USER`.

## Out of scope

- QR code, deep link, or combined host+token setup string.
- Per-device tokens or device binding.
- Server implementation and a 1.1 test client.
- Immediate JWT invalidation on token revocation.
