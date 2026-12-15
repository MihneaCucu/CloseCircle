"""Command line of the simulator: python simulator/sim.py <command>. See docs/simulator.md."""
import argparse
import json
import random
import secrets
import sys
import time
import urllib.error
from datetime import datetime, timezone
from pathlib import Path

import subprocess

from . import checks, scenarios, verify as verification
from .api import Account, ApiError, Http, is_local
from .runner import Runner

DEFAULT_STATE = Path(__file__).resolve().parent.parent / ".state" / "current.json"
ACCOUNT_DOMAIN = "example.invalid"  # reserved, never deliverable (RFC 2606); the backend requires it
DEFAULT_CENTER = (44.4355, 26.1025)  # Piața Universității, Bucharest
SLACK_S = 60  # extra scenario time on the backend, for slow requests
MAX_DURATION_S = 3600  # the backend's limit for one scenario
STATUS_POLL_S = 5  # how often a playing scenario checks whether it was stopped


class SimulatorError(Exception):
    """A problem the operator can fix; printed without a traceback."""


def main(argv=None):
    for stream in (sys.stdout, sys.stderr):  # Windows consoles default to a code page without "ă" and "ț"
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    args = parser().parse_args(argv)
    try:
        return args.command(args) or 0
    except SimulatorError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    except urllib.error.URLError as error:
        print(f"error: cannot reach the API ({error.reason}). Is the backend running?", file=sys.stderr)
        return 1


def parser():
    p = argparse.ArgumentParser(prog="sim.py", description="CloseCircle development simulator (synthetic data only).")
    p.add_argument("--state", type=Path, default=DEFAULT_STATE,
                   help="where setup keeps the synthetic accounts and the group (default: simulator/.state/current.json)")
    p.add_argument("--allow-remote", action="store_true",
                   help="allow an API that is not on this machine (a demo deployment with SIMULATOR_ENABLED=true)")
    sub = p.add_subparsers(required=True, metavar="command")

    s = sub.add_parser("setup", help="create synthetic accounts, a group, a zone, and switch sharing on")
    s.add_argument("--base-url", default="http://localhost:8080")
    s.add_argument("--members", type=int, default=2, help="synthetic members besides the owner (1-9, default 2)")
    s.add_argument("--center", default=f"{DEFAULT_CENTER[0]},{DEFAULT_CENTER[1]}", help="zone center as LAT,LON")
    s.add_argument("--radius", type=int, default=200, help="zone radius in metres (default 200)")
    s.set_defaults(command=setup)

    s = sub.add_parser("start", help="start a scenario through the API and play it")
    s.add_argument("scenario", choices=scenarios.SCENARIOS)
    _play_options(s)
    s.add_argument("--members", type=int, default=None,
                   help="how many synthetic members play the scenario, each from another side of the zone "
                        "(default: all for WALK, 1 otherwise)")
    s.set_defaults(command=start)

    s = sub.add_parser("watch", help="wait for scenarios started through the API (e.g. by an admin) and play them")
    _play_options(s)
    s.add_argument("--poll", type=float, default=5, help="seconds between checks (default 5)")
    s.add_argument("--once", action="store_true", help="play at most one scenario, then exit")
    s.set_defaults(command=watch)

    s = sub.add_parser("verify", help="run SE-01 – SE-08 and check each expected behaviour through the API (T-19)")
    s.add_argument("ids", nargs="*", metavar="SE-0n", help="which scenarios (default: all eight)")
    _play_options(s)
    s.add_argument("--quick", action="store_true",
                   help="development run: 2 minutes offline for SE-01 instead of 30 and 5 s between points")
    s.set_defaults(command=verify)

    s = sub.add_parser("stop", help="stop a running scenario")
    s.add_argument("scenario_id")
    s.set_defaults(command=stop)

    s = sub.add_parser("status", help="list the group's recent scenarios")
    s.set_defaults(command=status)

    s = sub.add_parser("cleanup", help="remove the members and delete the simulation group")
    s.set_defaults(command=cleanup)
    return p


def _play_options(s):
    s.add_argument("--seed", type=int, default=None, help="random seed, to repeat a run exactly")
    s.add_argument("--interval", type=float, default=15, help="seconds between a member's points (default 15)")
    s.add_argument("--offline", type=float, default=1800,
                   help="CONNECTION_LOSS: seconds without connection (default 1800, SE-01's 30 minutes)")
    s.add_argument("--walk", type=float, default=120, help="WALK: seconds of walking (default 120)")


# --- commands ---

def setup(args):
    if args.state.exists():
        raise SimulatorError(f"{args.state} already exists. Run cleanup first, or pass another --state.")
    if not 1 <= args.members <= 9:
        raise SimulatorError("--members must be between 1 and 9 (a group has at most 10 people).")
    _require_local(args.base_url, args.allow_remote)
    latitude, longitude = _center(args.center)
    http = Http(args.base_url)
    run = secrets.token_hex(4)

    owner = _new_account(http, f"sim-{run}-owner@{ACCOUNT_DOMAIN}", "Sim Organizator")
    members = [_new_account(http, f"sim-{run}-m{i}@{ACCOUNT_DOMAIN}", f"Sim Membru {i}")
               for i in range(1, args.members + 1)]
    group = owner.create_group(f"Simulare {run}")
    group_id = group["groupId"]
    print(f"Group 'Simulare {run}' created; inviting {len(members)} members.")
    for member in members:
        owner.invite(group_id, member.email)
        invitation = next((i for i in member.received_invitations() if i["groupId"] == group_id), None)
        if invitation is None:
            raise SimulatorError(f"{member.email} did not receive the invitation.")
        try:
            member.accept_invitation(invitation["invitationId"])
        except ApiError as error:
            if error.status in (404, 405) and error.code is None:
                raise SimulatorError("this backend cannot accept invitations yet: the simulator needs "
                                     "SCRUM-13's POST /invitations/{id}/accept (PR #24).") from None
            raise
    for account in [owner] + members:
        account.share(group_id)
    zone = owner.create_zone(group_id, "Acasă", latitude, longitude, args.radius)

    _save(args.state, {
        "baseUrl": args.base_url, "groupId": group_id, "groupName": group["name"],
        "zone": {"zoneId": zone["zoneId"], "latitude": latitude, "longitude": longitude, "radiusM": args.radius},
        "accounts": [_account_state(a, "OWNER" if a is owner else "MEMBER") for a in [owner] + members],
    })
    print(f"Ready: zone 'Acasă' ({args.radius} m), {len(members)} members sharing. State saved to {args.state}.")
    print(f"Watch it in the app: sign in as {owner.email} (password in the state file).")


def start(args):
    state, http = _load(args)
    owner, members = _accounts(state, http)
    count = args.members if args.members is not None else (len(members) if args.scenario == "WALK" else 1)
    if not 1 <= count <= len(members):
        raise SimulatorError(f"--members must be between 1 and {len(members)}.")
    movers = members[:count]
    plan = _plan(args, args.scenario, state, len(movers))
    duration = int(plan.duration_s()) + SLACK_S
    if duration > MAX_DURATION_S:
        raise SimulatorError(f"this run would take {duration} s; the backend allows {MAX_DURATION_S} s per scenario. "
                             "Use a shorter --offline, --walk or --interval.")
    scenario = owner.start_scenario(state["groupId"], args.scenario, [m.user_id for m in movers], duration)
    print(f"Scenario {scenario['scenarioId']} started; it ends by {scenario['endsAt']}.")
    _play(args, state, owner, scenario, movers, plan)


def watch(args):
    state, http = _load(args)
    owner, members = _accounts(state, http)
    by_id = {m.user_id: m for m in members + [owner]}
    played = set()
    print(f"Watching group '{state['groupName']}' for scenarios (Ctrl+C to quit).")
    try:
        while True:
            for scenario in owner.scenarios(state["groupId"], "RUNNING"):
                if scenario["scenarioId"] in played:
                    continue
                played.add(scenario["scenarioId"])
                unknown = [uid for uid in scenario["members"] if uid not in by_id]
                if unknown:
                    print(f"Skipping {scenario['scenarioId']}: no credentials for {', '.join(unknown)} "
                          "(only accounts created by this setup can be moved).")
                    continue
                movers = [by_id[uid] for uid in scenario["members"]]
                plan = _plan(args, scenario["scenario"], state, len(movers))
                print(f"Scenario {scenario['scenarioId']} ({scenario['scenario']}) started through the API.")
                _play(args, state, owner, scenario, movers, plan)
                if args.once:
                    return
            time.sleep(args.poll)
    except KeyboardInterrupt:
        print("Stopped watching.")


def verify(args):
    ids = [i.upper() for i in args.ids] or list(verification.SE_IDS)
    unknown = [i for i in ids if i not in verification.SE_IDS]
    if unknown:
        raise SimulatorError(f"unknown scenario {', '.join(unknown)}; choose from {', '.join(verification.SE_IDS)}")
    if args.quick:
        args.offline = min(args.offline, 120)
        args.interval = min(args.interval, 5)
    state, http = _load(args)
    owner, members = _accounts(state, http)
    if not members:
        raise SimulatorError("the setup has no members; run setup with --members 1 or more.")
    mover = members[0]
    run = secrets.token_hex(3)

    def play(scenario, on_mark):
        plan = _plan(args, scenario, state, 1)
        started = owner.start_scenario(state["groupId"], scenario, [mover.user_id],
                                       min(MAX_DURATION_S, int(plan.duration_s()) + SLACK_S))
        return _play(args, state, owner, started, [mover], plan, on_mark)

    def new_account(label):
        return _new_account(http, f"sim-{run}-{label}-{secrets.token_hex(3)}@{ACCOUNT_DOMAIN}", f"Sim {label}")

    started_at = datetime.now(timezone.utc)
    results = verification.Verification(owner, mover, state["groupId"], state["zone"], play, new_account).run(ids)
    meta = {"date": f"{started_at:%Y-%m-%d %H:%M} UTC", "commit": _commit(), "API": state["baseUrl"],
            "interval": f"{args.interval:g} s", "SE-01 offline": f"{args.offline:g} s", "seed": args.seed}
    text = verification.render_markdown(results, meta)
    stamp = f"{started_at:%Y%m%dT%H%M%SZ}"
    md = args.state.parent / "results" / f"verify-{stamp}.md"
    md.parent.mkdir(parents=True, exist_ok=True)
    md.write_text(text + "\n", encoding="utf-8")
    _save(md.with_suffix(".json"), {"meta": meta, "results": [
        {"se": r.se, "status": r.status, "checks": r.checks, "measurements": r.measurements,
         "unverifiable": r.unverifiable} for r in results]})
    print("\n" + text.split("\n\n")[0])
    print(f"\nDetails: {md}")
    return 0 if all(r.status == checks.PASS for r in results) else 1


def stop(args):
    state, http = _load(args)
    owner, _ = _accounts(state, http)
    owner.stop_scenario(args.scenario_id)
    print(f"Scenario {args.scenario_id} stopped.")


def status(args):
    state, http = _load(args)
    owner, _ = _accounts(state, http)
    items = owner.scenarios(state["groupId"])
    if not items:
        print("No scenarios yet.")
    for s in items:
        print(f"{s['scenarioId']}  {s['scenario']:<18} {s['status']:<9} started {s['startedAt']}")


def cleanup(args):
    state, http = _load(args)
    owner, members = _accounts(state, http)
    group_id = state["groupId"]
    try:
        for member in members:
            owner.remove_member(group_id, member.user_id)
        owner.remove_member(group_id, owner.user_id)  # the owner leaves last, which deletes the group
    except ApiError as error:
        if error.status in (404, 405) and error.code is None:
            raise SimulatorError("this backend cannot remove members yet: cleanup needs SCRUM-14's "
                                 "DELETE /groups/{id}/members/{userId} (PR #25).") from None
        if error.code != "GROUP_NOT_FOUND":
            raise
    args.state.unlink()
    print(f"Group '{state['groupName']}' deleted with its zones, locations and scenarios. The synthetic accounts "
          "remain (there is no account deletion yet); they cannot sign in without the deleted state file's passwords.")


# --- helpers ---

def _play(args, state, owner, scenario, movers, plan, on_mark=None):
    scenario_id = scenario["scenarioId"]
    last = {"checked": None, "running": True}

    def still_running():
        # The runner asks before every step and during waits; ask the API at most every STATUS_POLL_S seconds.
        now = time.monotonic()
        if last["checked"] is None or now - last["checked"] >= STATUS_POLL_S:
            last["checked"] = now
            last["running"] = owner.scenario(scenario_id)["status"] == "RUNNING"
        return last["running"]

    for mover in movers:  # an earlier run may have ended with sharing off or expired
        settings = mover.sharing(state["groupId"])
        if not settings.get("sharingEnabled") or not settings.get("shareLiveLocation") or settings.get("expiresAt"):
            mover.share(state["groupId"])
    runner = Runner(state["groupId"], movers, should_continue=still_running, on_mark=on_mark)
    try:
        report = runner.run(plan)
    finally:
        try:
            owner.stop_scenario(scenario_id)  # frees the group for the next scenario; harmless if already over
        except ApiError:
            pass
    report.update({"scenarioId": scenario_id, "seed": args.seed, "intervalS": args.interval})
    path = args.state.parent / "runs" / f"{datetime.now(timezone.utc):%Y%m%dT%H%M%SZ}-{plan.scenario}.json"
    _save(path, report)
    print(f"{'Stopped early' if report['stoppedEarly'] else 'Done'}. Run report: {path}")
    return report


def _plan(args, scenario, state, movers):
    zone = state["zone"]
    rng = random.Random(args.seed)
    return scenarios.build(scenario, scenarios.Zone(zone["latitude"], zone["longitude"], zone["radiusM"]), movers,
                           rng, interval_s=args.interval, offline_s=args.offline, walk_s=args.walk)


def _commit():
    """The checked-out commit, for the results, marked when the working tree has changes; empty without Git."""
    def git(*command):
        return subprocess.run(["git", *command], capture_output=True, text=True,
                              cwd=Path(__file__).resolve().parent, timeout=5).stdout.strip()
    try:
        commit = git("rev-parse", "--short", "HEAD")
        return commit + (" with uncommitted changes" if commit and git("status", "--porcelain") else "")
    except (OSError, subprocess.SubprocessError):
        return ""


def _new_account(http, email, display_name):
    return Account(http, email, secrets.token_urlsafe(18)).register(display_name)


def _account_state(account, role):
    return {"role": role, "email": account.email, "password": account.password, "userId": account.user_id,
            "displayName": account.display_name}


def _accounts(state, http):
    accounts = [Account(http, a["email"], a["password"], a["userId"], a["displayName"]) for a in state["accounts"]]
    owner = next(a for a, s in zip(accounts, state["accounts"]) if s["role"] == "OWNER")
    return owner, [a for a in accounts if a is not owner]


def _load(args):
    if not args.state.exists():
        raise SimulatorError(f"{args.state} not found. Run setup first.")
    state = json.loads(args.state.read_text(encoding="utf-8"))
    _require_local(state["baseUrl"], args.allow_remote)
    return state, Http(state["baseUrl"])


def _save(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def _require_local(base_url, allow_remote):
    if not is_local(base_url) and not allow_remote:
        raise SimulatorError(f"{base_url} is not on this machine. The simulator runs against a local backend; "
                             "pass --allow-remote only for a demo deployment that has SIMULATOR_ENABLED=true.")


def _center(text):
    try:
        latitude, longitude = (float(part) for part in text.split(","))
    except ValueError:
        raise SimulatorError("--center must look like 44.4355,26.1025") from None
    if not (-90 <= latitude <= 90 and -180 <= longitude <= 180):
        raise SimulatorError("--center is out of range")
    return latitude, longitude
