# SE-01 – SE-08 results (SCRUM-27, T-19)

Every exceptional scenario from the requirements document (section 1.6) was run with the simulator and checked through the API by `python simulator/sim.py verify` ([simulator.md](simulator.md#verify-se-01--se-08-scrum-27-t-19)). The observer is the group's owner, who receives the notifications and looks at the map; a synthetic member moves.

| SE | Scenario | Expected | Result |
| --- | --- | --- | --- |
| SE-01 | The device loses its connection for 30 minutes | Shown as last known with its age; on reconnecting the stored updates are processed in order | **PASS** |
| SE-02 | A delayed update arrives after a newer one | Ignored for display | **PASS** |
| SE-03 | Sharing is revoked while an arrival notification is pending | The notification is cancelled | **PASS** |
| SE-04 | Temporary sharing expires while the person is in a zone | No more notifications; the location disappears from the map | **PASS** |
| SE-05 | Poor accuracy (1200 m) near the zone border | No entry or exit | **PASS** |
| SE-06 | A member is removed from the group | Immediately loses access to the group's locations, and the others to theirs | **PASS** |
| SE-07 | An invitation is used after it expired | Refused with a clear message | **PASS** |
| SE-08 | The position oscillates at the zone border | No repeated notifications | **PASS** |

**Run:** 15 December 2026, 13:01–13:41 UTC, branch `feature/SCRUM-27-scenario-verification` (backend as in PR #30). Local API on PostgreSQL 17 with the requirements' values: `CLOSECIRCLE_LOCATION_RECENTFORSECONDS=300` (CF-17: recent for 5 minutes), `CLOSECIRCLE_LOCATION_POORACCURACYTHRESHOLDM=500` (CF-16), `INVITATION_LIFETIME=1m` (so SE-07 does not wait 72 hours), `SIMULATOR_ENABLED=true`. Simulator: a point every 15 s, SE-01 offline for 30 minutes, seed 2026. A quick run (`verify --quick`, 2 minutes offline) earlier the same day also passed all eight.

The success criteria of the Product Goal (section 2.1) that these runs cover:

| Criterion | Target | Observed |
| --- | --- | --- |
| The location shows the right freshness | 100% of the scenarios | SE-01: `LAST_KNOWN` during the outage, `RECENT` after reconnecting |
| Revocation or expiry stops display and notifications | 100%, in ≤ 5 s | SE-03: gone in 0.02 s; SE-04: gone at the first check after expiry; no notification after either |
| False or duplicate notifications at the zone border | 0 | SE-08: 0 for 10 crossings; SE-05: 0 for 6 imprecise points inside |
| Delayed updates that overwrite a newer position | 0 | SE-02: 0 |

## Details

### SE-01: connection lost for 30 minutes
- The member sent 2 points and went offline for 1820 s, keeping a point every 15 s on the device while walking into the zone "Acasă".
- During the outage the owner saw the last point from before it as `LAST_KNOWN`.
- On reconnecting, all 120 kept points were accepted, oldest first. The newest became the position, shown as `RECENT`.
- One `ZONE_ENTRY` carries the real time of the first point inside the zone, 20 minutes before the upload. It was created 1204 s after the event and is marked `delayed`, as CF-24 requires for more than 15 minutes.

### SE-02: delayed update after a newer one
- The member sent A, held M back, sent the newer B, then sent M.
- M was stored, but the owner still sees B.

### SE-03: revoked while an arrival is pending
- One point inside the zone started an arrival that a second point would have confirmed. The member then revoked sharing.
- The owner no longer saw the member 0.02 s after the revocation (CNF-05: ≤ 5 s).
- Both later points were refused (`403 LOCATION_SHARING_DISABLED`), and no `ZONE_ENTRY` was sent.
- The backend has no notification queue: an arrival only becomes a notification once confirmed, so cancelling means it is never created.

### SE-04: temporary sharing expires inside a zone
- The member shared for 1 minute and entered the zone, giving exactly one `ZONE_ENTRY` while sharing was on.
- Once the minute was over the owner no longer saw the member.
- The points sent while leaving were refused, so no `ZONE_EXIT` was sent.

### SE-05: poor accuracy near the border
- 6 points inside the zone with 1200 m accuracy were stored (CF-16) but moved nobody in or out: no notification.
- The owner sees the position marked `POOR`.

### SE-06: member removed
- A temporary member joined, shared and was visible to the owner. The owner then removed them.
- 0.01 s later the owner no longer saw them.
- The removed member got `404` when reading the group's locations and when uploading, and the group left their group list.

### SE-07: invitation used after expiry
- While valid, the invitation was in the invitee's list.
- After it expired, it was gone from the list. Accepting it returned `409 INVITATION_EXPIRED` with "This invitation has expired. Ask for a new one.", and the invitee did not become a member.
- The Android app shows "Invitația a expirat. Cere una nouă."

### SE-08: oscillation at the border
- 10 points alternated 15 m inside and 15 m outside the border. All were stored and none produced a notification.

## Defects and gaps found

The SE scenarios pass, but the runs showed one defect next to SE-03/SE-04 and one gap against CF-22. They are reported as separate tickets.

### D1. A zone change made while sharing was off is notified after sharing resumes

**Steps** (reproduced on the same backend after the official run):
1. A member shares and arrives home: the others get `ZONE_ENTRY` "Acasă".
2. The member revokes sharing, or temporary sharing expires, and leaves home.
3. The member shares again; their next 2 points are outside.

**Expected:** no notification for the departure. It happened while the member was not sharing (CF-23: notify only if the person shares at the moment of the event). At most, the new state becomes the baseline.

**Actual:** the others get `ZONE_EXIT` "Acasă", dated at the first point after sharing resumed. That reveals a movement made during the pause, at the wrong time.

**Cause:** `zone_presence` keeps the member's confirmed state while sharing is off. Only editing a zone clears it (`ZoneService`). Clearing the member's rows when sharing is revoked or turned back on would make the next points set a new baseline, as after a zone edit.

### D2. CF-22's "or 2 minutes" confirmation is not implemented

CF-22 confirms an entry or exit after **2 consecutive updates or 2 minutes** on the new side. The backend implements only the 2 updates (`ZonePresence`: "two points rather than two minutes: with no background job, time alone never triggers anything"). With CNF-07's stationary rate of a point every 15 minutes, an arrival is confirmed only when the second point arrives, up to 15 minutes later instead of 2. The event time is still correct. This needs a product decision (Darius, PO): accept the deviation and update the requirement, or add a time-based confirmation.
