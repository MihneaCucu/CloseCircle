# CloseCircle REST API contract

**Status:** Draft v0.1 — proposed for review under SCRUM-42. Android, React, simulator, and backend owners must review the open decisions before client implementation. The `dev` baseline includes infrastructure health/info, latest-member-location reads and own-location uploads, with optional freshness/accuracy metadata. PRs #1-5 were reviewed and merged on 15 November 2026. The SCRUM-15 per-group sharing settings routes (`GET`/`PUT`/`DELETE /api/v1/groups/{groupId}/me/sharing` and `GET /api/v1/users/me/sharing`, SCRUM-15/16/17/18) are implemented on their feature branch. SCRUM-41 adds account registration and login (`POST /api/v1/auth/register`, `POST /api/v1/auth/login`) and `GET /api/v1/users/me`; SCRUM-11 adds group creation and listing (`POST /api/v1/groups`, `GET /api/v1/groups`). SCRUM-12 adds invitations (`POST`/`GET /api/v1/groups/{groupId}/invitations` and `GET /api/v1/invitations`); SCRUM-13 adds answering them (`POST /api/v1/invitations/{invitationId}/accept` and `/decline`). SCRUM-14 adds the member list and leaving/removing (`GET /api/v1/groups/{groupId}/members`, `DELETE /api/v1/groups/{groupId}/members/{userId}`). SCRUM-23 (T-12) adds zone management (`GET`/`POST /api/v1/groups/{groupId}/zones`, `PATCH`/`DELETE /api/v1/groups/{groupId}/zones/{zoneId}`). SCRUM-24 (T-13) adds arrival/departure notifications (`GET /api/v1/notifications`, `PATCH /api/v1/notifications/{notificationId}`). SCRUM-26 (T-06) adds the development simulator's control routes (`/api/v1/admin/simulator/scenarios`, off unless `SIMULATOR_ENABLED=true`; see [simulator.md](simulator.md)). Other business routes remain proposals until their owners integrate them.

For the merged SCRUM-19/20/21/22/43 location backend, use the [machine-readable integration contract](contracts/README.md). It records tested read/upload behavior, including configurable metadata, offset timestamp normalization, conservative consent checks and idempotent retries. It is a review draft; these routes are implemented in this checkout, while deployed availability and client acceptance must be checked separately. Its feature details take precedence over older location proposals below for integration testing, without implying team approval.

This document defines the client-facing JSON contract. It is independent of PostgreSQL table names and columns. Persisted schema changes are versioned separately with Flyway under `backend/src/main/resources/db/migration/`.

## 1. Contract rules

| Topic | Contract |
| --- | --- |
| Local API base URL | `http://localhost:8080` |
| Demo API base URL | `https://closecircle-api.onrender.com` |
| Business API prefix | `/api/v1` |
| Media type | `application/json; charset=utf-8` for request and response bodies |
| Authentication | `Authorization: Bearer <access-token>` on every `/api/v1/**` request, except registration and login |
| IDs | UUID strings in canonical hyphenated form; clients treat them as opaque values |
| Time | RFC 3339 timestamps in UTC, serialized with `Z`, for example `2026-10-25T10:15:30Z` |
| Coordinates | WGS 84 decimal degrees; latitude `[-90, 90]`, longitude `[-180, 180]` |
| Distance | Metres; location accuracy and zone radius are never expressed in kilometres |
| Empty success | `204 No Content` has no JSON body |
| Unknown fields | Clients should ignore unknown response fields; servers reject unknown enum values with a documented `400` error |
| Nullability | A missing optional field means “not supplied”; explicit `null` is allowed only where a schema says so |
| CORS | Browser access is limited to the explicitly configured dashboard origin; CORS is not authentication |

The merged backend implements the latest-location read and upload routes described below. The remaining business routes are proposals for coordinated implementation; do not infer that a route is live from its appearance here. This contract remains a draft pending team review.

## 2. Authentication and access model

Registration and login issue HS256 access tokens signed with `JWT_SECRET` (SCRUM-41). Every protected request is checked for a valid signature, issuer `closecircle`, an `exp` that has not passed, and a canonical UUID `sub`; a token missing `exp` or `sub` is rejected. Tokens are valid for 1 hour by default (`JWT_ACCESS_TOKEN_TTL`, e.g. `30m`, `1h`). After expiry, protected routes return `401` and the client must log in again. Every `401` from authentication carries `WWW-Authenticate: Bearer` and a Problem Details body: `code` is `INVALID_TOKEN` when a token was sent but rejected (bad signature, expired, wrong issuer, missing `exp`, non-UUID `sub`), and `AUTHENTICATION_REQUIRED` when no token was sent. The body does not say which check failed. Authorization claim mapping (group roles) remains open (see [Open decisions](#10-open-decisions-for-scrum-42-review)).

Proposed access token claims:

| Claim | Type | Meaning |
| --- | --- | --- |
| `iss` | string | Always `closecircle` |
| `sub` | UUID string | Authenticated `userId` |
| `iat`, `exp` | integer | Issued-at and expiry Unix seconds |
| `jti` | UUID string | Unique token identifier; include only if revocation/audit needs are approved |

Group roles use the persisted values `OWNER`, `ADMIN`, and `MEMBER`. The API must authorize each request against current group membership; a client-provided `userId`, `role`, or group ID is never proof of access.

| Action | OWNER | ADMIN | MEMBER |
| --- | --- | --- | --- |
| Read group and member list | Yes | Yes | Yes |
| Rename group | Yes | Yes | No |
| Delete group / transfer ownership / change roles | Yes | No | No |
| Invite or revoke invitations | Yes | Yes | No |
| Remove another member | Yes | Yes, except OWNER | No |
| Change own location-sharing preferences | Yes | Yes | Yes |
| Upload own location | Yes | Yes | Yes |
| Read member locations | Yes | Yes | Yes, subject to each member's sharing settings |
| Create, update, or delete zones | Yes | Yes | No |
| Operate the development simulator | Yes | Yes | No (`403`); routes exist only with `SIMULATOR_ENABLED=true` (SCRUM-26) |

The proposed generic page envelope is:

```json
{ "items": [], "nextCursor": null }
```

`items` contains the resource type named in the route catalogue. Empty collections return an empty `items` array, not `404`.

**Proposed self-service rule:** every member may change only their own sharing preferences and upload only their own location. A group administrator cannot silently enable another member's location sharing. These privacy rules need explicit team approval.

## 3. Route catalogue

`User` means the Android app. `Admin` means the React dashboard. `Simulator` means the local GPS simulator. All routes below are proposed under `/api/v1` and require HTTPS outside local development.

The currently implemented infrastructure routes live outside `/api/v1`:

| Method and path | Auth | Success response | Purpose |
| --- | --- | --- | --- |
| `GET /actuator/health` | Public | `200 {"status":"UP","groups":["liveness","readiness"]}` | Render health check; details are not exposed. |
| `GET /actuator/info` | Public | `200 {"app":{"commit":"<git-sha>"}}` | CI verifies which commit the API serves. |

All other current backend routes require a valid Bearer JWT. The business routes below are a proposal and are not live yet. Registration and login are proposed as public routes; invitation acceptance requires the invitee's authenticated identity.

| Method and path | Auth | Client | Request | Success response |
| --- | --- | --- | --- | --- |
| `POST /auth/register` | Public | User | `RegisterRequest` | `201 RegisterResponse` |
| `POST /auth/login` | Public | User | `LoginRequest` | `200 RegisterResponse` |
| `GET /users/me` | User JWT | User | None | `200 User` |
| `PATCH /users/me` | User JWT | User | `UpdateProfileRequest` | `200 User` |
| `GET /groups` | User JWT | User, Admin | `limit`, `cursor` | `200 Page<GroupSummary>` |
| `POST /groups` | User JWT | User | `CreateGroupRequest` | `201 GroupDetails` |
| `GET /groups/{groupId}` | Group member | User, Admin | UUID `groupId` | `200 GroupDetails` |
| `PATCH /groups/{groupId}` | Owner or Admin | User, Admin | UUID `groupId`; `UpdateGroupRequest` | `200 GroupDetails` |
| `DELETE /groups/{groupId}` | Owner | User, Admin | UUID `groupId` | `204` |
| `GET /groups/{groupId}/members` | Group member | User, Admin | UUID `groupId`; `limit`, `cursor` | `200 Page<Member>` |
| `PATCH /groups/{groupId}/members/{userId}` | Owner | User, Admin | UUIDs; `UpdateMemberRoleRequest` | `200 Member` |
| `POST /groups/{groupId}/owner` | Current owner | User, Admin | UUID `groupId`; `TransferOwnerRequest` | `200 OwnerTransferResponse` |
| `DELETE /groups/{groupId}/members/{userId}` | Owner or Admin; any member for themselves (leaving) | User, Admin | UUIDs | `204` |
| `POST /groups/{groupId}/invitations` | Owner or Admin | User, Admin | UUID `groupId`; `CreateInvitationRequest` | `201 Invitation` |
| `GET /groups/{groupId}/invitations` | Owner or Admin | User, Admin | UUID `groupId`; optional `status`, `limit`, `cursor` | `200 Page<Invitation>` |
| `DELETE /groups/{groupId}/invitations/{invitationId}` | Owner or Admin | User, Admin | UUIDs | `204` |
| `GET /invitations` | User JWT | User | `limit`, `cursor` | `200 Page<ReceivedInvitation>` |
| `POST /invitations/{invitationId}/accept` | Invitee | User | UUID `invitationId` | `200 Membership` |
| `POST /invitations/{invitationId}/decline` | Invitee | User | UUID `invitationId` | `204` |
| `POST /invitations/redeem` | Invitee (code from the email) | User | `RedeemInvitationRequest` | `200 Membership` |
| `GET /invite?code=` (not under `/api/v1`) | Public | — | `code` | `302` to `closecircle://invite?code=…` |
| `POST /devices` | User JWT | User | `DeviceTokenRequest` | `204` |
| `POST /devices/unregister` | User JWT | User | `DeviceTokenRequest` | `204` |
| `PUT /groups/{groupId}/me/sharing` | Group member | User | UUID `groupId`; `UpdateSharingRequest` | `200 SharingPreferences` |
| `DELETE /groups/{groupId}/me/sharing` | Group member | User | UUID `groupId` | `200 SharingPreferences` |
| `GET /users/me/sharing` | User JWT | User | None | `200 SharedGroups` |
| `POST /groups/{groupId}/locations` | Group member | User | UUID `groupId`; `CreateLocationRequest` | `201 Location` |
| `GET /groups/{groupId}/locations/latest` | Group member | User, Admin | UUID `groupId`; `limit`, `cursor` | `200 Page<LatestLocation>` |
| `GET /groups/{groupId}/members/{userId}/locations` | Group member | User, Admin | UUIDs; required `from`, `to`; `limit`, `cursor` | `200 Page<Location>` |
| `GET /groups/{groupId}/zones` | Group member | User, Admin | UUID `groupId`; `limit`, `cursor` | `200 Page<Zone>` |
| `POST /groups/{groupId}/zones` | Owner or Admin | User, Admin | UUID `groupId`; `CreateZoneRequest` | `201 Zone` |
| `PATCH /groups/{groupId}/zones/{zoneId}` | Owner or Admin | User, Admin | UUIDs; `UpdateZoneRequest` | `200 Zone` |
| `DELETE /groups/{groupId}/zones/{zoneId}` | Owner or Admin | User, Admin | UUIDs | `204` |
| `GET /notifications` | User JWT | User | `unreadOnly`, `limit`, `cursor` | `200 Page<Notification>` |
| `PATCH /notifications/{notificationId}` | User JWT | User | UUID; `MarkNotificationReadRequest` | `200 Notification` |
| `POST /admin/simulator/scenarios` | Owner or Admin | Simulator, Admin | `StartScenarioRequest` | `201 Scenario` |
| `GET /admin/simulator/scenarios` | Owner or Admin | Simulator, Admin | required UUID `groupId`; optional `status`, `limit`, `cursor` | `200 Page<Scenario>` |
| `GET /admin/simulator/scenarios/{scenarioId}` | Owner or Admin | Simulator, Admin | UUID `scenarioId` | `200 Scenario` |
| `POST /admin/simulator/scenarios/{scenarioId}/stop` | Owner or Admin | Simulator, Admin | UUID `scenarioId` | `204` |

The simulator routes (implemented in SCRUM-26) are not an authorization bypass. They exist only when `SIMULATOR_ENABLED=true`, which production never sets; the backend only records scenarios and never writes a location. The local simulator moves only its own synthetic accounts, signed in as each of them, through the normal upload route.

## 4. JSON schemas and validation

The examples in this section are normative shapes for the draft contract. All names, addresses, UUIDs, tokens, and coordinates are fabricated; `example.invalid` is reserved for documentation. Fields not shown in a response may be added compatibly; required request fields may not silently change after client implementation begins.

### Common objects

```json
{
  "user": {
    "userId": "3f91d50d-98ab-4f20-b450-5f3311b28b81",
    "email": "alex@example.invalid",
    "displayName": "Alex",
    "createdAt": "2026-10-25T10:15:30Z"
  },
  "group": {
    "groupId": "2c76b551-b127-49b7-bfe7-9606f1e35da2",
    "name": "Weekend crew",
    "createdBy": "3f91d50d-98ab-4f20-b450-5f3311b28b81",
    "createdAt": "2026-10-25T10:16:00Z"
  },
  "member": {
    "userId": "3f91d50d-98ab-4f20-b450-5f3311b28b81",
    "displayName": "Alex",
    "role": "OWNER",
    "joinedAt": "2026-10-25T10:16:00Z"
  }
}
```

`GroupSummary` is `{groupId, name, createdBy, createdAt, myRole, memberCount}`. `GroupDetails` contains the same fields. In a member-list response, each `Member` is `{userId, displayName, role, joinedAt}`. `myRole` describes only the caller's membership and must not be trusted by the server for authorization.

- `email`: trim surrounding whitespace, validate as an email address, maximum 320 characters; comparisons are case-insensitive. Registration uniqueness conflicts return `409`.
- `password`: never echoed or logged; minimum 12 characters and maximum 72 bytes in UTF-8 (BCrypt ignores anything longer, so longer passwords are rejected rather than silently truncated). Stored only as a BCrypt hash. Breach screening is not implemented.
- Login with an unknown email or a wrong password returns the same `401 INVALID_CREDENTIALS` body, so the response does not reveal whether an account exists. Registration with an existing email (compared case-insensitively) returns `409 EMAIL_ALREADY_REGISTERED`.
- `displayName`, group `name`, zone `name`: non-empty after trimming; proposed maximum 100 characters.
- `role`: exactly `OWNER`, `ADMIN`, or `MEMBER`; clients cannot assign `OWNER` through member-management routes.
- Path parameters ending in `Id` must parse as UUIDs; invalid UUIDs return `400`.
- `limit` is an integer; `cursor` is an opaque string; `unreadOnly` is a boolean; invitation `status` is one of `PENDING`, `ACCEPTED`, `DECLINED`, `REVOKED`, or `EXPIRED`.
- `latitude` and `longitude` must be finite JSON numbers within the ranges in section 1. `radiusM` must be an integer in the database-supported range 10–100000.

### Authentication

`POST /auth/register` request:

```json
{
  "email": "alex@example.invalid",
  "password": "correct-horse-example",
  "displayName": "Alex"
}
```

`POST /auth/login` request:

```json
{ "email": "alex@example.invalid", "password": "correct-horse-example" }
```

Successful registration (`201`) and login (`200`) return the same shape; a response example uses a fictitious token:

```json
{
  "accessToken": "eyJ...example-only...",
  "tokenType": "Bearer",
  "expiresAt": "2026-10-25T11:15:30Z",
  "user": {
    "userId": "3f91d50d-98ab-4f20-b450-5f3311b28b81",
    "email": "alex@example.invalid",
    "displayName": "Alex",
    "createdAt": "2026-10-25T10:15:30Z"
  }
}
```

`GET /users/me` returns the `user` object. `PATCH /users/me` accepts `{"displayName":"Alex Morgan"}` and returns the updated `user`. Empty updates and unknown fields return `400`. Clients discard the access token on logout; a stateless token cannot be revoked before expiry without a separately approved revocation mechanism.

### Groups and members

`GET /groups` and `GET /groups/{groupId}/members` return a `Page<T>` object (see [Pagination](#5-pagination-and-filtering)). Group creation request and response:

```json
{ "name": "Weekend crew" }
```

```json
{
  "groupId": "2c76b551-b127-49b7-bfe7-9606f1e35da2",
  "name": "Weekend crew",
  "createdBy": "3f91d50d-98ab-4f20-b450-5f3311b28b81",
  "createdAt": "2026-10-25T10:16:00Z",
  "myRole": "OWNER",
  "memberCount": 1
}
```

Creating a group makes the caller its `OWNER` in the same transaction (the Jira story's "administrator"; `OWNER` has every `ADMIN` permission), so the response always has `myRole: "OWNER"` and `memberCount: 1`. `name` is trimmed and must be 1-100 characters. `GET /groups` lists only groups the caller belongs to, newest first by `(createdAt, groupId)`; an invalid `cursor` returns `400 INVALID_CURSOR` and a non-numeric `limit` returns `400 INVALID_PARAMETER`.

`GET /groups/{groupId}` returns the same group shape. `PATCH /groups/{groupId}` accepts `{"name":"Hiking crew"}` and returns the updated group. Successful group or member removal returns `204` with no body. Member lists contain only `userId`, `displayName`, `role`, and `joinedAt`; they never expose email unless a future contract explicitly approves it.

`PATCH /groups/{groupId}/members/{userId}` accepts `{"role":"ADMIN"}` or `{"role":"MEMBER"}` and returns the updated member object. `POST /groups/{groupId}/owner` accepts `{"newOwnerId":"27b2f319-3586-4ec8-a890-9b33021dc26a"}` and returns:

```json
{
  "groupId": "2c76b551-b127-49b7-bfe7-9606f1e35da2",
  "previousOwner": { "userId": "3f91d50d-98ab-4f20-b450-5f3311b28b81", "role": "ADMIN" },
  "newOwner": { "userId": "27b2f319-3586-4ec8-a890-9b33021dc26a", "role": "OWNER" }
}
```

Ownership transfer is atomic; the previous owner becomes `ADMIN` by default (proposed behavior).

**Implemented in SCRUM-14 (member list, leaving and removing):**

- `GET /groups/{groupId}/members` returns `Page<Member>` (`{userId, displayName, role, joinedAt}`, never the email), oldest member first by `(joinedAt, userId)`, with the standard `limit`/`cursor` pagination. Any current member may read it; anyone else gets `404 GROUP_NOT_FOUND`.
- `DELETE /groups/{groupId}/members/{userId}` returns `204`. With the caller's own `userId` it means leaving the group. `OWNER` may remove anyone; `ADMIN` may remove admins and members but not the owner; `MEMBER` may only leave (`403 INSUFFICIENT_ROLE` otherwise). A target who is not in the group returns `404 MEMBER_NOT_FOUND`; a caller who is not in it, `404 GROUP_NOT_FOUND`.
- The owner may leave only as the group's last member, and the group is then deleted with its zones and invitations (database cascade). While other members remain, the owner gets `409 OWNER_CANNOT_LEAVE`. Ownership transfer is not implemented.
- Removing a membership deletes the member's sharing settings, location history and zone presence in that group (database cascade), so they stop seeing the group's locations and their own location disappears at once; their later reads and uploads in that group return `404 GROUP_NOT_FOUND`. Notifications they already received are kept; new ones only go to current members. A removed person can be invited again.
- The target's membership row is locked during removal, so two removals of the same member produce one `204` and one `404`. When the owner leaves, the group's invitations and then the group row are locked (the same order as accepting an invitation), so nobody can join while the owner is checked to be alone.

### Invitations

Create request and response:

```json
{ "email": "sam@example.invalid" }
```

```json
{
  "invitationId": "ac4a01c0-0c6e-4a49-bfa7-e3db6768da57",
  "groupId": "2c76b551-b127-49b7-bfe7-9606f1e35da2",
  "email": "sam@example.invalid",
  "status": "PENDING",
  "createdAt": "2026-10-25T10:20:00Z",
  "expiresAt": "2026-11-01T10:20:00Z"
}
```

The invitation code is never included in an API response or in logs; PostgreSQL stores only its hash. It is delivered by email (see "Invitation email" below). `GET /groups/{groupId}/invitations` returns a page of invitation objects without tokens. `POST /invitations/{invitationId}/accept` has no request body and returns the new membership:

```json
{
  "groupId": "2c76b551-b127-49b7-bfe7-9606f1e35da2",
  "userId": "27b2f319-3586-4ec8-a890-9b33021dc26a",
  "role": "MEMBER",
  "joinedAt": "2026-10-25T10:24:00Z"
}
```

The earlier proposal, `POST /invitations/accept` with a one-time `{"token": ...}` body, was replaced in SCRUM-13 by answering by ID. The email channel below adds `POST /invitations/redeem` next to it.

**Invitation email (additive; the in-app invitation is unchanged):**

- When SMTP is configured (`MAIL_HOST`, `MAIL_FROM`), `POST /groups/{groupId}/invitations` also emails the invitee a link and a 10-character code such as `K7M2Q-9XH4T` (characters without 0/O/1/I/L). Sending is asynchronous and best effort: a mail problem never changes the `201`. Without SMTP nothing is sent.
- `GET /invite?code=K7M2Q-9XH4T` is public and only answers `302` to `closecircle://invite?code=K7M2Q-9XH4T`, which opens the Android app (anything but letters, digits and `-` is dropped from the code).
- `POST /invitations/redeem` with `{"code": "K7M2Q-9XH4T"}` (case, spaces and dashes ignored) works exactly like accepting by ID: `200 Membership`, with the same `409` answers. The invitation must have been sent to the caller's account email; another account's code and an unknown code both return `404 INVITATION_NOT_FOUND`. A code alone therefore joins nobody.

**Implemented in SCRUM-12 (in-app delivery):**

- `POST /groups/{groupId}/invitations` is allowed for `OWNER` and `ADMIN` (`403 INSUFFICIENT_ROLE` for `MEMBER`; `404 GROUP_NOT_FOUND` for non-members and unknown groups alike). The email is trimmed and validated; it does not need an account yet, and the response is the same either way. Invitations last 72 hours (CF-02) and start as `PENDING`; the lifetime is configurable with `INVITATION_LIFETIME` (Spring duration, e.g. `2m` for a local simulation of SE-07). The server stores only the SHA-256 hash of the invitation code. It sends the code and the actual expiry by email when mail delivery is configured. API responses omit the code.
- Conflicts return `409`: `ALREADY_MEMBER` when a member of the group already uses that email, `INVITATION_ALREADY_PENDING` when that email already has a pending invitation to the group (case-insensitive, also enforced by a database index).
- `GET /groups/{groupId}/invitations` (`OWNER`/`ADMIN`) returns `Page<Invitation>` newest first. A `PENDING` invitation past `expiresAt` is reported as `EXPIRED`.
- `GET /invitations` is how the invitee receives invitations: it returns pending, unexpired invitations addressed to the caller's account email (case-insensitive) for groups they are not already in, newest first. `ReceivedInvitation` is `{invitationId, groupId, groupName, invitedBy: {userId, displayName}, status, createdAt, expiresAt}`; the inviter's email is not exposed.
- Accepting or declining (SCRUM-13) is not part of SCRUM-12.

**Implemented in SCRUM-13 (answering an invitation):**

- `POST /invitations/{invitationId}/accept` returns `200 Membership`: the caller joins the group as `MEMBER` and the invitation becomes `ACCEPTED` (with `accepted_at`), in one transaction. No sharing settings are created, so the new member's location stays hidden until they turn sharing on in that group.
- `POST /invitations/{invitationId}/decline` returns `204`: the invitation becomes `DECLINED` and the caller is not added. A declined invitation is closed, so the group may invite the same email again.
- Only the invitee can answer: the invitation must be addressed to the caller's account email (case-insensitive). Someone else's invitation and an unknown ID both return `404 INVITATION_NOT_FOUND`, so the response does not reveal which invitations exist.
- Answering an invitation that is past `expiresAt` returns `409 INVITATION_EXPIRED`; one already accepted, declined or revoked returns `409 INVITATION_NOT_PENDING`. Accepting into a group the caller already belongs to returns `409 ALREADY_MEMBER` and changes nothing.
- The invitation row is locked while it is answered, so two answers sent at the same time (a double tap, or accept and decline together) produce exactly one result; the other gets `409 INVITATION_NOT_PENDING`.

### Sharing and locations

`PUT /groups/{groupId}/me/sharing` replaces the caller's settings and returns the saved object:

```json
{ "sharingEnabled": true, "shareLiveLocation": true }
```

```json
{
  "groupId": "2c76b551-b127-49b7-bfe7-9606f1e35da2",
  "userId": "3f91d50d-98ab-4f20-b450-5f3311b28b81",
  "sharingEnabled": true,
  "shareLiveLocation": true,
  "updatedAt": "2026-10-25T10:30:00Z"
}
```

**Implemented (SCRUM-15 / T-04):** `GET` and `PUT /groups/{groupId}/me/sharing`. See [group-sharing.md](group-sharing.md) for the behaviour and tests. Summary:

- The caller always comes from the JWT subject; the body cannot name another user or group (unknown fields return `400 INVALID_SHARING_REQUEST`). Both flags are required JSON booleans.
- A caller who is not a member, or a group that does not exist, gets `404 GROUP_NOT_FOUND`. A malformed `groupId` returns `400 INVALID_PARAMETER`; an invalid token subject returns `401 INVALID_TOKEN`.
- A member who has never saved settings is not sharing: `GET` returns both flags `false` and `updatedAt: null`.
- Settings are stored separately for each group membership. Other members see the caller's location in a group only while both flags are `true` in that group, and uploads are accepted only under the same condition.
- `updatedAt` changes only when a flag changes, so repeating the same `PUT` is idempotent. It is the consent boundary used by uploads (`403 LOCATION_CONSENT_CHANGED` for older recordings).
- Responses use `Cache-Control: no-store`.
- **SCRUM-16 / T-10:** `DELETE /groups/{groupId}/me/sharing` revokes sharing in one call (both flags `false`, idempotent). The first location read after it returns no longer includes the caller, and later uploads, retries and recordings from before the revocation are refused. See [group-sharing.md](group-sharing.md#immediate-revocation-scrum-16).
- **SCRUM-17 / T-11:** `PUT` accepts an optional `durationMinutes` (integer 1-10080, only with `sharingEnabled: true`), and responses include `expiresAt` (`null` = no time limit). From `expiresAt` onwards the caller is treated as not sharing everywhere: hidden from location reads, uploads refused, `GET` reports `sharingEnabled: false`. `DELETE` or `PUT` without a duration clears it. See [group-sharing.md](group-sharing.md#temporary-sharing-scrum-17).
- **SCRUM-18 / T-17:** `GET /users/me/sharing` returns `{"items": [...]}` with every group that can currently see the caller's location (both flags on, not expired), sorted by name. Each item has `groupId`, `groupName`, `expiresAt`, `remainingSeconds` (server-computed, rounded up; `null` without a time limit) and `updatedAt`. See [group-sharing.md](group-sharing.md#groups-i-share-with-scrum-18).

For v1, `sharingEnabled=false` suppresses all location visibility for the caller; `shareLiveLocation=false` suppresses live location while retaining only history that the user has explicitly agreed may be retained. Whether the API accepts or rejects location uploads while sharing is disabled, and how long history is retained, are blocking privacy decisions and remain unapproved.

`POST /groups/{groupId}/locations` request and response:

```json
{
  "latitude": 12.3456,
  "longitude": -45.6789,
  "accuracyM": 12.5,
  "recordedAt": "2026-10-25T10:30:00Z"
}
```

```json
{
  "locationId": "ba5bbefd-01d6-4313-9199-fbc12540b38f",
  "groupId": "2c76b551-b127-49b7-bfe7-9606f1e35da2",
  "userId": "3f91d50d-98ab-4f20-b450-5f3311b28b81",
  "latitude": 12.3456,
  "longitude": -45.6789,
  "accuracyM": 12.5,
  "recordedAt": "2026-10-25T10:30:00Z",
  "receivedAt": "2026-10-25T10:30:01Z"
}
```

`accuracyM` may be omitted or `null`; if present it must be finite and non-negative. `recordedAt` is required and may not be more than five minutes in the future (proposed clock-skew allowance). The server derives the user from JWT and checks membership and sharing permissions before persisting. `GET /groups/{groupId}/locations/latest` returns a page of `{userId, displayName, location}` entries, excluding the caller and any member whose sharing settings or permissions prohibit visibility. Each `location` is a `Location` object or `null` when an otherwise visible member has not uploaded a point; do not include a member whose sharing is disabled. `GET /groups/{groupId}/members/{userId}/locations` returns a page of location objects filtered by required `from` and `to` timestamps; maximum requested history range is a policy decision that must be agreed before implementation.

**Merged SCRUM-19 backend:** the latest-location route requires current group membership and returns `404` for a nonexistent or inaccessible group. It includes other members only when both `sharing_enabled` and `share_live_location` are true; a missing settings row is not visible. The latest point is selected by descending `(recorded_at, location_id)`, and a visible member without a point has `location: null`. Pages use opaque cursors ordered by membership `(joined_at, user_id)` descending. The endpoint returns `Cache-Control: no-store`. This read endpoint is paired with the merged SCRUM-43 upload handler. Android view/refresh, integration with auth/group/sharing changes, and team-approved privacy/retention decisions remain outstanding.

`LatestLocation` example:

```json
{
  "userId": "3f91d50d-98ab-4f20-b450-5f3311b28b81",
  "displayName": "Alex",
  "location": {
    "locationId": "ba5bbefd-01d6-4313-9199-fbc12540b38f",
    "latitude": 12.3456,
    "longitude": -45.6789,
    "accuracyM": 12.5,
    "recordedAt": "2026-10-25T10:30:00Z",
    "receivedAt": "2026-10-25T10:30:01Z"
  }
}
```

Precise coordinates, location payloads, authorization headers, and invitation tokens must not be written to application, access, SQL, or CI logs. HTTPS is required for every non-local location request.

### Zones

`POST /groups/{groupId}/zones` request and response:

```json
{
  "name": "Home",
  "center": { "latitude": 12.3456, "longitude": -45.6789 },
  "radiusM": 250,
  "enabled": true
}
```

```json
{
  "zoneId": "f100192f-81a1-4411-9c1c-e516e886d825",
  "groupId": "2c76b551-b127-49b7-bfe7-9606f1e35da2",
  "name": "Home",
  "center": { "latitude": 12.3456, "longitude": -45.6789 },
  "radiusM": 250,
  "enabled": true,
  "createdBy": "3f91d50d-98ab-4f20-b450-5f3311b28b81",
  "createdAt": "2026-10-25T10:35:00Z"
}
```

`GET /groups/{groupId}/zones` returns a page of zone objects. `PATCH /groups/{groupId}/zones/{zoneId}` accepts any non-empty subset of `name`, `center`, `radiusM`, and `enabled`, and returns the updated zone. `radiusM` must be an integer between 10 and 100000 inclusive, matching the initial database constraint. Example patch request: `{"center":{"latitude":12.3456,"longitude":-45.6789},"radiusM":500}`; success returns the complete updated `Zone` object shown above. `DELETE` returns `204`. Zone arrival/departure detection, hysteresis, offline behavior, and delivery are not implied by these CRUD routes; they belong to functional and live-update tasks.

**Implemented in SCRUM-23 (T-12):**

- Any current member can list the group's zones, newest first, with the standard `limit`/`cursor` pagination. Only `OWNER` and `ADMIN` can create, edit, or delete them (`403 INSUFFICIENT_ROLE` for a `MEMBER`). A non-member or unknown group gets `404 GROUP_NOT_FOUND`.
- A zone ID that does not belong to the group in the path returns `404 ZONE_NOT_FOUND`, so a zone cannot be changed through another group's path.
- `POST` requires `name`, `center` and `radiusM`; `enabled` is optional and defaults to `true`. `PATCH` accepts any non-empty subset; a sent `center` must contain both coordinates.
- Bodies are checked strictly: unknown fields, `null` values, strings in number fields, and non-integer radii are rejected rather than coerced. Errors are `400 VALIDATION_ERROR` with one `errors[]` entry per field (`name`, `center`, `center.latitude`, `center.longitude`, `radiusM`, `enabled`, or the unknown field's name). Field codes are `REQUIRED`, `INVALID` (wrong JSON type), `INVALID_LENGTH` (name over 100 characters), `OUT_OF_RANGE`, and `UNKNOWN_FIELD`. Messages never repeat the submitted values.
- `name` is trimmed before it is stored. `DELETE` returns `204` with no body. Deleting a group removes its zones.

### Notifications

`GET /notifications?unreadOnly=true&limit=50` returns a `Page<Notification>` object. `PATCH /notifications/{notificationId}` accepts only `{"read":true}` and returns the updated notification; setting `read` false is not supported in v1. Example object:

```json
{
  "notificationId": "5eb9014d-a8b4-410b-82cb-5ec2047d8b74",
  "groupId": "2c76b551-b127-49b7-bfe7-9606f1e35da2",
  "type": "ZONE_ENTRY",
  "createdAt": "2026-10-25T10:40:00Z",
  "readAt": null,
  "data": {
    "memberId": "3f91d50d-98ab-4f20-b450-5f3311b28b81",
    "displayName": "Alex",
    "zoneId": "f100192f-81a1-4411-9c1c-e516e886d825",
    "zoneName": "Home"
  }
}
```

`data` is a discriminated, versioned payload keyed by `type`; it contains no coordinates. Live transport is outside this REST contract; push is described next. The notification type registry and retention policy need team approval.

**Implemented in SCRUM-24 (T-13), phase 1 of [notification-analysis.md](notification-analysis.md):**

- Every accepted location upload is checked against the group's **enabled** zones (great-circle distance ≤ `radiusM` means inside). Points with `accuracyM` over 500 m are stored but ignored here.
- An entry or exit is confirmed after **2 consecutive points** on the new side. A member going back and forth at the border produces nothing. The first confirmation for a member and zone only sets a baseline and notifies nobody, so creating or moving a zone never announces an "arrival". Changing a zone's center, radius or `enabled` flag starts that baseline again. Points not newer than the last one processed are ignored for zone state.
- A confirmed change stores one notification for **every other member** of the group (not the member who moved), with `type` `ZONE_ENTRY` or `ZONE_EXIT` and `data` `{memberId, displayName, zoneId, zoneName, eventAt}`. `eventAt` is the `recordedAt` of the first point on the new side. A retried upload never stores a second copy.
- `GET /notifications` lists only the caller's notifications, newest event first (see T-16 below), with `unreadOnly` (default `false`), `limit` and `cursor`. `readAt` is always present (`null` while unread).
- `PATCH /notifications/{notificationId}` accepts exactly `{"read":true}` (anything else: `400 VALIDATION_ERROR`). Marking again keeps the first `readAt`. Someone else's or a missing notification: `404 NOTIFICATION_NOT_FOUND`.
- Not yet: choosing which people and zones notify you (CF-21).

**Push (FCM, phase 2):**

- `POST /devices` with `{"fcmToken": "..."}` (20 to 4096 characters) registers the caller's device: `204`, idempotent. A token already registered to another account moves to the caller. `POST /devices/unregister` with the same body removes the caller's own registration (on logout): `204`, idempotent. The token is never returned or logged.
- After commit the server sends a high-priority FCM data message containing only `notificationId`. The app fetches the signed-in account’s notifications and shows the matching unread alert only if the session is still current. Push and polling use the same notification tag. An unregistered FCM token is deleted.
- Push is off (nothing sent, no error) unless the server has `FIREBASE_SERVICE_ACCOUNT_JSON`. It is best effort: clients keep polling `GET /notifications` as the fallback.

**Implemented in SCRUM-25 (T-16), delayed notifications:**

- `data.delayed` is `true` when the notification was created **more than 15 minutes** after `data.eventAt` (CF-24); exactly 15 minutes is on time. It is decided once, when the notification is stored. Clients show the real event time (`eventAt`) next to when it arrived (`createdAt`). Notifications stored before T-16 have no `delayed` field; clients apply the same rule to them.
- `GET /notifications` is ordered by **when the event happened** (`eventAt`), newest first, not by `createdAt`: a late upload appears where it belongs, not on top. Events with the same time keep the order in which they were stored, and when one point leaves a zone and enters another, the exit is stored first. The cursor encodes this order; it is still opaque.
- Late points cannot reorder a member's zone history: a point not newer than the last one processed for that member and zone does not change the zone state (see T-13 above).


### Simulator

**Implemented in SCRUM-26 (T-06)**; how to run it is in [simulator.md](simulator.md). `POST /admin/simulator/scenarios` request and response:

```json
{
  "groupId": "2c76b551-b127-49b7-bfe7-9606f1e35da2",
  "scenario": "DELAYED_UPDATES",
  "members": ["3f91d50d-98ab-4f20-b450-5f3311b28b81"],
  "durationSeconds": 120
}
```

```json
{
  "scenarioId": "04e6e20f-d5a3-46df-8e46-124418ab3b1d",
  "groupId": "2c76b551-b127-49b7-bfe7-9606f1e35da2",
  "scenario": "DELAYED_UPDATES",
  "members": ["3f91d50d-98ab-4f20-b450-5f3311b28b81"],
  "status": "RUNNING",
  "startedAt": "2026-10-25T10:45:00Z",
  "endsAt": "2026-10-25T10:47:00Z",
  "stoppedAt": null
}
```

- The routes exist only when `SIMULATOR_ENABLED=true`; otherwise every one of them answers `404`. All need the `OWNER` or `ADMIN` role in the scenario's group (`403 INSUFFICIENT_ROLE` for a `MEMBER`). An outsider gets `404 GROUP_NOT_FOUND` on start and list, and `404 SCENARIO_NOT_FOUND` on a scenario, as for one that does not exist.
- `scenario` is one of `WALK`, `ZONE_CROSSING`, `BORDER_OSCILLATION`, `POOR_ACCURACY`, `CONNECTION_LOSS`, `DELAYED_UPDATES`, `REVOCATION`, `TEMPORARY_EXPIRY`. `members` holds 1–10 distinct user IDs; `durationSeconds` is a whole number from 10 to 3600. Every field is required and unknown fields are refused (`400 VALIDATION_ERROR`, one entry per field).
- Every member must be in the group (`NOT_A_MEMBER`) and use a synthetic account, with an email at the configured domain, `example.invalid` by default (`NOT_SYNTHETIC`). Both are field errors of `400 VALIDATION_ERROR` on `members[i]`.
- A group runs one scenario at a time: starting another while one is running returns `409 SCENARIO_ALREADY_RUNNING`.
- `status` is `RUNNING`, `STOPPED`, or `COMPLETED` once `endsAt` has passed. `stoppedAt` is always present, `null` unless the scenario was stopped. `POST .../{scenarioId}/stop` returns `204` and is idempotent; a completed scenario stays `COMPLETED`.
- `GET /admin/simulator/scenarios?groupId=…` lists the group's scenarios newest first with the standard `limit`/`cursor` paging; `status` filters by one status (`400 INVALID_PARAMETER` for an unknown one). The simulator polls it with `status=RUNNING`.

### Freshness metadata (SCRUM-20 merged backend)

The merged SCRUM-20 implementation builds on SCRUM-19's endpoint and adds optional `freshness` to each permitted `LatestLocation` member. Set `closecircle.location.recent-for-seconds` to enable it; there is no product default, and without configuration the field is omitted. Its object is `{status, evaluatedAt, recentForSeconds}`: `status` is `RECENT`, `LAST_KNOWN`, or `UNKNOWN`; `evaluatedAt` is one server UTC timestamp shared by the response; `recentForSeconds` is the configured non-negative integer window. The existing `location.recordedAt` remains the displayed update time.

An age at or below the window is recent. Older points are last-known, and missing/future points are unknown. Classification uses recording time, not receipt time, and never changes visibility. The backend code is reviewed and merged into dev; deployment, client acceptance and agreement on product settings remain separate. See [location-freshness.md](location-freshness.md) for configuration, tests and remaining decisions.

### Accuracy metadata (SCRUM-22 merged backend)

Building on SCRUM-20, the merged SCRUM-22 implementation adds optional `accuracy` to each permitted `LatestLocation` member. Set `closecircle.location.poor-accuracy-threshold-m` to a finite positive number of metres to enable it. With no configured threshold the field is omitted. The object is `{status, poorAccuracyThresholdM}`: `status` is `ACCEPTABLE` for finite non-negative uncertainty at or below the threshold, `POOR` above it, or `UNKNOWN` for missing/invalid uncertainty. A member with `location: null` gets `UNKNOWN`. Non-finite or negative stored uncertainty is exposed as `accuracyM: null`.

Accuracy and freshness are independent and never grant visibility. The backend code is reviewed and merged into dev; deployment, client acceptance and agreement on product settings remain separate. The product threshold and Android marker remain for review and client implementation; see [location-accuracy.md](location-accuracy.md).

### Last-known recovery (SCRUM-21 backend read path)

The read endpoint preserves the saved point and its original timestamps when no new recording arrives, including across API/database restart. A delayed older recording does not replace a more recent recorded point; a new accepted recording is visible on the next read, subject to current membership/sharing checks. SCRUM-21 verifies these behaviours against PostgreSQL. SCRUM-43 additionally implements and verifies upload ingestion and safe retries; mobile offline caching/reconnection and a device connectivity signal remain separate. See [location-recovery.md](location-recovery.md) for coverage and the remaining end-to-end work.

### Location upload (SCRUM-43 merged backend)

The merged SCRUM-43 backend implements `POST /groups/{groupId}/locations` on top of the merged location-read implementation. It accepts exactly the documented latitude, longitude, nullable/optional `accuracyM` and required offset timestamp `recordedAt`; unknown fields and non-finite/out-of-range measurements return `400 INVALID_LOCATION`. Timestamps are normalized to microsecond UTC precision. Identity and receipt time are server-derived.

Current membership is required (`404 GROUP_NOT_FOUND` otherwise). Missing sharing preferences or either disabled sharing flag returns `403 LOCATION_SHARING_DISABLED`. A recording before the current preference update returns `403 LOCATION_CONSENT_CHANGED`. This conservative consent-boundary rule is implemented for team review; it does not approve retention or upload while sharing is off. Future clock tolerance is configured with `closecircle.location.upload-max-future-seconds` (integer 0-300, default 0); the earlier five-minute proposal is not an implicit default.

An optional UUID `Idempotency-Key` header makes retries safe within the authenticated user/group. A new write returns `201 Location`; an identical retry returns `200` with the saved representation; different payload for the same key returns `409 IDEMPOTENCY_CONFLICT`. Authorization is rechecked on retries. Without a key, repeated POSTs create separate recordings. New upload responses use `Cache-Control: no-store`; older recorded points never replace newer ones in the latest-location read.

This backend is reviewed, merged and tested; deployment and whole-story acceptance remain separate. See [location-upload.md](location-upload.md) for error, configuration, migration and test details, and [checkpoint-2-readiness.md](checkpoint-2-readiness.md) for the story-count boundary.

The latest-location read endpoint rejects non-canonical JWT UUID subjects with `401 INVALID_TOKEN` and a Bearer challenge. Invalid path/query types return `400 INVALID_PARAMETER`; malformed, unrepresentable or sub-microsecond cursors return `400 INVALID_CURSOR`. These local errors use Problem Details and `Cache-Control: no-store` without echoing input values.

## 5. Pagination and filtering

Collection responses use:

```json
{
  "items": [],
  "nextCursor": null
}
```

`limit` is optional, defaults to 50, and is clamped to 1–100. `cursor` is an opaque server-issued string; clients pass it back unchanged and do not construct or interpret it. A missing `nextCursor` means the collection is complete. `unreadOnly` accepts only `true` or `false`. Invitation `status` accepts one of the enum values above. Location history requires `from` and `to` in RFC 3339 UTC, with `from < to`; `limit`/`cursor` paginate within that interval. Stable ordering is ascending `(recordedAt, locationId)` for history and descending `(createdAt, id)` for other collections, except latest member locations as specified above. Exact time-window and retention limits remain open decisions.

## 6. Errors and HTTP status codes

Errors use the RFC 9457 Problem Details shape with a stable CloseCircle `code` extension. Example:

```json
{
  "type": "https://closecircle.example/problems/validation-error",
  "title": "Request validation failed",
  "status": 400,
  "detail": "One or more fields are invalid.",
  "instance": "/api/v1/groups",
  "code": "VALIDATION_ERROR",
  "traceId": "a120e885ebc644c7",
  "errors": [
    { "field": "name", "code": "REQUIRED", "message": "Name must not be blank." }
  ]
}
```

`detail`, `instance`, `traceId`, and `errors` may be omitted when not applicable. Never put credentials, JWTs, invitation tokens, SQL, or precise coordinates in error details.

| Status | Use |
| --- | --- |
| `200` | Successful read or update with a response body |
| `201` | Resource created; response includes the created representation and `Location` header where applicable |
| `204` | Successful deletion or action with no response body |
| `400` | Malformed JSON, validation error, unsupported query value |
| `401` | Missing, invalid, or expired access token; include `WWW-Authenticate: Bearer` |
| `403` | Authenticated caller lacks the required role, membership, or sharing permission |
| `404` | Resource absent or not visible to the caller; avoid confirming another group's existence |
| `409` | Unique conflict, duplicate membership/invitation, or invalid state transition (such as answering an expired or already answered invitation) |
| `413` | Request exceeds agreed body/batch limits |
| `415` | Unsupported media type |
| `429` | Rate limit exceeded; include `Retry-After` when known |
| `500` | Unexpected server failure; return only a generic message and trace ID |
| `503` | Service/database temporarily unavailable; clients may retry with bounded backoff |

Clients should retry idempotent reads on transient `503`/network errors with bounded exponential backoff. They must not blindly retry non-idempotent POSTs unless an idempotency key is supported and approved. Error codes, retry behavior, request-size limits, and rate limits must be shared across Android and React clients.

## 7. Main client–server flows

### Register, create a group, and invite a member

1. Android calls `POST /auth/register` or `POST /auth/login`, then stores the access token using platform-secure storage.
2. The app calls `POST /groups`; the server creates the group and an `OWNER` membership transactionally.
3. An owner/admin calls `POST /groups/{groupId}/invitations`; the invitation token is delivered through the approved channel.
4. The invitee authenticates, sees the invitation in `GET /invitations`, then calls `POST /invitations/{invitationId}/accept` (or `/decline`). The server verifies the email match, status and expiry before creating the membership.

### Share and view locations

1. A member sets their own preference with `PUT /groups/{groupId}/me/sharing`.
2. Android uploads a point with `POST /groups/{groupId}/locations`; the server derives identity from JWT, checks membership/consent, validates coordinates and time, then writes the location.
3. A group member calls `GET /groups/{groupId}/locations/latest` or a bounded history query. The server filters every result by membership and sharing policy before returning it.
4. Android may keep unsent locations in SQLite while offline. It sends them later only if their age, consent, ordering, and duplicate semantics satisfy the final sync policy. Client-side SQLite is not the shared source of truth.

### Configure a zone and read notifications

1. An owner/admin creates or updates a circular zone through `/groups/{groupId}/zones`.
2. Functional processing determines entry/exit events and persists a notification. This contract exposes stored notifications but does not define continuous worker availability or push delivery.
3. Android reads `GET /notifications` and marks an item with `PATCH /notifications/{id}`.

### Run a demo scenario

1. The local simulator creates synthetic accounts, a group and a zone through the normal routes (`python simulator/sim.py setup`).
2. An owner or admin starts a short scenario through `POST /admin/simulator/scenarios` (the simulator's `start` command, or later the dashboard).
3. The simulator finds it with `GET /admin/simulator/scenarios?status=RUNNING`, uploads the synthetic members' points through `POST /groups/{groupId}/locations`, and checks `GET .../{scenarioId}` while it plays; `POST .../{scenarioId}/stop` ends it.
4. Only synthetic data is generated, and these endpoints are unavailable unless `SIMULATOR_ENABLED=true`.

## 8. Persistence boundary

The API exposes named JSON fields, never SQL rows or database column names. Relevant initial PostgreSQL entities are `users`, `groups`, `group_members`, `invitations`, `shares`, `locations`, `zones`, and `notifications`, defined in `V1__initial_schema.sql`. Flyway migrations evolve persistence independently; changing a table or index does not change the client contract unless an API field or behavior changes.

Sensitive-data rules apply end to end: do not log request bodies, Authorization headers, passwords, JWTs, invitation tokens, or precise coordinates. Avoid returning another member's email or internal security metadata. Location visibility and retention decisions must be resolved before implementing reads or exposing any coordinates to clients.

## 9. Compatibility and change process

- Coordinate every contract change with Android, React, simulator, and backend owners before implementation.
- Add optional response fields compatibly. Do not rename/remove fields, change units, tighten validation, or change authorization semantics in-place after clients depend on them; introduce a versioned change or a migration plan.
- Keep database changes in new Flyway migrations. Do not expose entities directly or couple JSON names to SQL columns.
- For each approved route, update this contract and its request/response examples in the same change as implementation. Add integration tests for authorization boundaries, validation, and persistence as part of the implementation task.
- Record decisions in the review table below. The first approved version should replace the DRAFT status at the top and list approvers/date.

## 10. Open decisions for SCRUM-42 review

| Decision | Current proposal | Owner(s) to confirm | Blocks |
| --- | --- | --- | --- |
| Registration and login | Email + password; JWT access token; no refresh/logout endpoint in v1 | Backend, Android | Auth implementation |
| Password policy and token lifetime | **Implemented in SCRUM-41:** password 12 characters to 72 UTF-8 bytes; 1-hour access token, configurable; no revocation without state | Backend, security | — |
| Email verification and invite delivery | One-time hashed invitation token; delivery channel/provider not selected | Product, backend | Invitations |
| Owner transfer and group deletion | Owner-only deletion; owner must transfer before leaving; deletion retention behavior TBD | Product, backend | Group administration |
| Role capabilities | Matrix in section 2; owner-only role changes and atomic transfer proposed | Product, Android, backend | Authorization and admin UI |
| Invitation delivery | In-app via `GET /invitations` (SCRUM-12/13), plus an email with a link and a short code redeemed by `POST /invitations/redeem`. The API never returns the code. Which SMTP provider to use is an operations choice | Product, backend, Android | — |
| Sharing privacy and retention | Self-service controls; uploads while sharing is off and historical retention are unresolved | Product, privacy, Android | Location read/write |
| Location limits and offline sync | Five-minute future clock skew; history time window, max upload frequency, batch/idempotency semantics TBD | Android, backend | Location upload/history |
| Location updates and visibility (SCRUM-19) | The latest-location REST response is proposed; choose how clients refresh it and how quickly visibility changes take effect. Only currently authorized, sharing members may appear. | Android, backend, product | Member location view and updates |
| Recent versus last known (SCRUM-20) | `recordedAt` is included in location responses; choose the freshness threshold, clock-skew handling, and display when no location exists. | Android, backend, product | Freshness indicator and last-update time |
| Connection loss and recovery (SCRUM-21) | Showing a permitted last-known location and resuming updates are required; agree where it is cached, how stale status is shown, and whether queued uploads are retried or discarded after consent changes. | Android, backend, product | Offline view and reconnection |
| Low-accuracy indicator (SCRUM-22) | `accuracyM` is nullable and measured in metres; choose and document a configurable threshold, handling for unknown accuracy, and its visual presentation. Larger reported uncertainty means lower accuracy. | Android, product, backend | Low-accuracy marker |
| Zone events | Circular zones only; detection state, hysteresis, deduplication, offline delivery handled by functional tasks | Backend, Android | Zone event processing |
| Notification types and retention | `ZONE_ENTRY` example only; registry, retention and push delivery are separate decisions | Product, backend, Android | Notifications |
| Simulator behavior | **Implemented in SCRUM-26:** local Python simulator plus backend start/stop routes, off unless `SIMULATOR_ENABLED=true`; 8 scenario names; synthetic `example.invalid` members only; one scenario per group, 10–3600 s. Dashboard controls are left to T-25 | T-25 owner (dashboard) | — |
| Pagination and rate limits | Opaque cursor, default 50/max 100; per-route throttles and payload caps TBD | Backend, clients | Collection endpoints |

The endpoint catalogue and examples are a concrete review draft, not team approval. The task can be drafted now; its Definition of Done still requires the Android, React, and backend owners to review and agree on the unresolved behavior.
