# Development simulator (SCRUM-26, T-06)

The simulator generates fictitious data for development and testing: synthetic users, a group, a zone, and location updates for several members. It can play the normal and exceptional situations of the requirements document (connection loss, poor accuracy, zone entry and exit, border oscillation, revocation, temporary sharing expiry, delayed updates). SCRUM-27 (T-19) uses it to verify SE-01 – SE-08.

It has two parts:

- **The simulator** (`simulator/`, Python 3, standard library only) runs on your machine. It signs in as its own synthetic accounts and sends their locations through the normal API, exactly as phones would. It never connects to the database.
- **Control routes in the backend** (`/api/v1/admin/simulator/scenarios`). An owner or admin of the group starts and stops a scenario there, and the simulator plays it. The backend only records the scenario and its state; it never writes a location itself. The routes are switched off by default and must stay off in production.

## Safety rules

- The control routes exist only when `SIMULATOR_ENABLED=true`. Otherwise they answer `404` like any unknown path. Render never sets it.
- Only the group's `OWNER` or `ADMIN` can start, read, list or stop scenarios. A plain member gets `403 INSUFFICIENT_ROLE`; anyone outside the group gets `404`.
- Every member in a scenario must belong to the group **and** have a synthetic account, with an email at `example.invalid` (a domain reserved by RFC 2606 that can never receive mail; configurable with `SIMULATOR_ACCOUNT_DOMAIN`). A real person can never be part of a scenario.
- A scenario lasts 10 to 3600 seconds, and a group runs one scenario at a time.
- The simulator refuses an API that is not on this machine unless you pass `--allow-remote`, which is meant only for a demo deployment that has the simulator switched on.
- The simulator can only move accounts whose passwords it created; they are kept in `simulator/.state/`, which Git ignores.

## Run it locally

1. Start PostgreSQL and the API as described in [deployment.md](deployment.md#local-development), with these extra settings:

   | Setting | Value for a local run | Why |
   | --- | --- | --- |
   | `SIMULATOR_ENABLED` | `true` | Switches the control routes on. |
   | `INVITATION_LIFETIME` | `2m` | Invitations normally last 72 h (CF-02). A short lifetime lets SE-07 (an expired invitation) be checked without waiting three days. |
   | `CLOSECIRCLE_LOCATION_RECENTFORSECONDS` | `300` (or `60` while developing) | Turns on the freshness status (`RECENT` / `LAST_KNOWN` / `UNKNOWN`), needed for SE-01. CF-17's value is 5 minutes. |
   | `CLOSECIRCLE_LOCATION_POORACCURACYTHRESHOLDM` | `500` | Turns on the accuracy status, needed for SE-05. CF-16's value is 500 m. |

   For example: `SIMULATOR_ENABLED=true INVITATION_LIFETIME=2m mvn spring-boot:run`.

2. Create the synthetic group (an owner, 2 members by default, the zone "Acasă" with a 200 m radius, sharing on for everyone):

   ```sh
   python simulator/sim.py setup
   python simulator/sim.py setup --members 3 --center 44.4268,26.1025 --radius 150 --base-url http://localhost:8081
   ```

   Setup needs the invitation accept route (SCRUM-13).

3. Play scenarios:

   ```sh
   python simulator/sim.py start ZONE_CROSSING
   python simulator/sim.py start WALK --members 2 --walk 300 --seed 42
   python simulator/sim.py start CONNECTION_LOSS               # 30 minutes offline, as in SE-01
   python simulator/sim.py start CONNECTION_LOSS --offline 120 --interval 5   # a quick version
   ```

   `start` registers the scenario through the API, plays it, and stops it when the plan is done. Each run writes a JSON report to `simulator/.state/runs/`: every point with its recorded time and whether the backend accepted or refused it, plus named marks (for example `baseline-done`, `revoked`, `reconnected`) for the verification to compare against.

4. Or let an admin start scenarios through the API (the React dashboard can use the same routes later) and have the simulator play them:

   ```sh
   python simulator/sim.py watch          # Ctrl+C to quit; --once plays one scenario and exits
   python simulator/sim.py status         # the group's recent scenarios
   python simulator/sim.py stop <scenarioId>
   ```

   A stopped scenario halts within about 5 seconds, also while `CONNECTION_LOSS` is sending its stored points after reconnecting. The points it did not send are dropped and counted in the run report (`unsentPoints`).

5. Watch it in the app: sign in on the emulator as the owner whose email and password are in `simulator/.state/current.json`.

6. Remove everything: `python simulator/sim.py cleanup` removes the members and makes the owner leave, which deletes the group with its zone, locations and scenarios (needs SCRUM-14). The synthetic accounts stay, since there is no account deletion yet; nobody can use them once the state file is gone.

Options for `start` and `watch`: `--seed` repeats a run exactly, `--interval` sets the seconds between a member's points (15 by default), `--offline` sets CONNECTION_LOSS's time without connection (1800 s by default), and `--walk` sets WALK's duration (120 s by default).

## Scenarios

The backend accepts points recorded only after sharing was switched on and not in the future, so every point is recorded at the moment it is sent. The only way to send an older point is the one a real phone has: keep it while offline and send it later. The zone rule needs 2 consecutive points on a new side, and the first confirmation only sets a baseline, so every scenario begins with 2 points well outside the zone (mark `baseline-done`). Notifications go to the other members of the group, including the owner.

Every selected member plays the scenario (`--members`, or the members chosen in the admin dashboard). Each comes from another side of the zone and does each step at the same moment as the others, so with 2 members `ZONE_CROSSING` gives 2 entries and 2 exits. Without `--members`, `start` moves 1 member, except `WALK`, which moves all of them.

| Scenario | What the member does | Expected result | Requirements |
| --- | --- | --- | --- |
| `WALK` | Every chosen member walks around the zone, 20–60 m per point, accuracy 5–35 m. | Everyone appears on the map with a recent, accurate position. | CF-14, CF-17 |
| `ZONE_CROSSING` | Walks into the zone and out again. | One `ZONE_ENTRY`, then one `ZONE_EXIT`. | CF-22, US-14 |
| `BORDER_OSCILLATION` | Crosses the border 10 times, 15 m inside then 15 m outside. | No notification. | SE-08, CF-22 |
| `POOR_ACCURACY` | 6 points inside the zone with 1200 m accuracy. | No notification; the position is marked `POOR`. | SE-05, CF-16 |
| `CONNECTION_LOSS` | Goes offline, keeps a point every interval while walking into the zone, then reconnects and sends them oldest first. | While offline the position becomes `LAST_KNOWN`. After reconnecting the newest kept point is the position, and the arrival is notified with its real time, marked delayed if it happened more than 15 minutes earlier. | SE-01, CF-18, CF-24 |
| `DELAYED_UPDATES` | Sends A, holds back M, sends a newer B, then sends M. | B stays the position. | SE-02, CF-15 |
| `REVOCATION` | One point inside (an arrival not yet confirmed), then revokes sharing and keeps sending. | The member disappears from the map, the later points are refused and no `ZONE_ENTRY` is sent. Sharing is switched back on at the end. | SE-03, CF-25, CNF-05 |
| `TEMPORARY_EXPIRY` | Shares for 1 minute, enters the zone, and tries to leave after it expires. | One `ZONE_ENTRY`; after expiry the member disappears from the map and the departure is refused, so no `ZONE_EXIT`. Sharing is switched back on at the end. | SE-04, CF-09, CF-23 |

SE-06 (a removed member) and SE-07 (an expired invitation) are not movement scenarios. The verification in SCRUM-27 checks them through the member and invitation routes.

## Verify SE-01 – SE-08 (SCRUM-27, T-19)

`verify` plays every exceptional scenario and checks the expected behaviour through the API:

```sh
python simulator/sim.py verify              # all eight; SE-01 stays offline for 30 minutes (about 40 minutes in total)
python simulator/sim.py verify --quick      # development run: SE-01 offline for 2 minutes, a point every 5 s
python simulator/sim.py verify SE-03 SE-07  # only some of them
```

The observer is the group's owner, who receives the notifications and looks at the map; the first synthetic member moves. While a scenario plays, `verify` reads the owner's map at named moments of the plan (just before and after a revocation, at the end of an outage, after the late point) and, at the end, the owner's notifications. SE-06 and SE-07 each use a temporary synthetic account: one joins, shares and is removed; the other is invited and tries to accept after the invitation expired.

Each scenario ends as **PASS** (every check holds), **FAIL** or **NOT VERIFIABLE**. The last means the backend is not set up to show the behaviour, and the message says which setting to change: SE-01 needs `CLOSECIRCLE_LOCATION_RECENTFORSECONDS` and an outage longer than that window, SE-05 needs `CLOSECIRCLE_LOCATION_POORACCURACYTHRESHOLDM`, and SE-07 needs an `INVITATION_LIFETIME` of at most 5 minutes. A missing setting therefore never counts as a pass. With `--quick`, start the backend with a window shorter than the 2-minute outage, for example `CLOSECIRCLE_LOCATION_RECENTFORSECONDS=60`; the official run uses CF-17's 300. The command exits with 1 unless every scenario passed.

The results are written to `simulator/.state/results/verify-<time>.md` (and `.json`), with every check, the measured times, the commit and the settings. The rules are in `closecircle_sim/checks.py`; the latest official results are in [scenario-results.md](scenario-results.md).

## Control routes

| Route | Answer |
| --- | --- |
| `POST /api/v1/admin/simulator/scenarios` with `{groupId, scenario, members, durationSeconds}` | `201 Scenario` |
| `GET /api/v1/admin/simulator/scenarios?groupId=…&status=RUNNING` (`status` optional; `limit`, `cursor`) | `200 Page<Scenario>`, newest first |
| `GET /api/v1/admin/simulator/scenarios/{scenarioId}` | `200 Scenario` |
| `POST /api/v1/admin/simulator/scenarios/{scenarioId}/stop` | `204`, also when it already stopped or completed |

`Scenario` is `{scenarioId, groupId, scenario, members, status, startedAt, endsAt, stoppedAt}`. `status` is `RUNNING`, `STOPPED`, or `COMPLETED` once `endsAt` has passed. See [api-contract.md](api-contract.md#simulator) for the errors.

## Tests

- Backend: `SimulatorIntegrationTest` (the routes, roles, validation, synthetic accounts, one scenario per group, completion, paging) and `SimulatorDisabledTest` (the routes do not exist by default).
- Simulator: `python -m unittest discover -s simulator/tests -t simulator` covers the geometry, every scenario plan, the runner (against a fake API and clock), the command line, and the SE-01 – SE-08 rules with passing and failing data. CI runs it.
