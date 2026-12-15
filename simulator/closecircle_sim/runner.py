"""Plays a scenario plan against the API in real time and writes down what happened.

The runner keeps going when the backend refuses a point: a refusal is a result (the T-19 verification reads it from
the report), not a crash. It stops early when ``should_continue`` says so, which is how a scenario stopped through
the API (or the dashboard later) stops the simulator.
"""
import time
import uuid
from collections import defaultdict
from datetime import datetime, timezone

from .api import ApiError
from .scenarios import Flush, Mark, Record, Revoke, Share, Upload, Wait


class SystemClock:
    def now(self):
        return datetime.now(timezone.utc)

    def sleep(self, seconds):
        time.sleep(seconds)


def iso(moment):
    """The API's timestamp format: UTC with milliseconds, e.g. 2026-12-14T21:40:00.123Z."""
    return moment.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.") + f"{moment.microsecond // 1000:03d}Z"


class Runner:
    def __init__(self, group_id, accounts, should_continue=lambda: True, clock=None, log=print, poll_s=5,
                 on_mark=None):
        """``accounts[i]`` is the account of member i in the plan. ``on_mark(name)`` runs at every Mark step, while
        the scenario is paused there: the verification (T-19) uses it to look at the API at exact moments."""
        self.group_id = group_id
        self.accounts = accounts
        self.should_continue = should_continue
        self.clock = clock or SystemClock()
        self.log = log
        self.poll_s = poll_s
        self.on_mark = on_mark

    def run(self, plan):
        report = {"scenario": plan.scenario, "expected": plan.expected, "groupId": self.group_id,
                  "members": [{"userId": a.user_id, "displayName": a.display_name} for a in self.accounts],
                  "startedAt": iso(self.clock.now()), "finishedAt": None, "stoppedEarly": False,
                  "marks": [], "events": []}
        kept = defaultdict(list)  # points a member's device holds while offline
        self.log(f"{plan.scenario}: {plan.expected}")
        for step in plan.steps:
            if not self.should_continue():
                report["stoppedEarly"] = True
                self.log("Scenario stopped through the API; stopping the simulation.")
                break
            if isinstance(step, Wait):
                if not self._wait(step.seconds):
                    report["stoppedEarly"] = True
                    self.log("Scenario stopped through the API; stopping the simulation.")
                    break
            elif isinstance(step, Upload):
                self._upload(report, step.member, step.point, self.clock.now(), step.note, step.expect_rejected)
            elif isinstance(step, Record):
                kept[step.member].append((step.point, self.clock.now(), step.note))
                self._event(report, "record", step.member, note=step.note)
            elif isinstance(step, Flush):
                points, kept[step.member] = kept[step.member], []
                self.log(f"  {self._name(step.member)}: {step.note} ({len(points)} points)")
                for point, recorded, note in points:
                    self._upload(report, step.member, point, recorded, note, False, quiet=True)
            elif isinstance(step, Share):
                self._sharing(report, step.member, "share", lambda a: a.share(self.group_id, step.minutes),
                              f"sharing on for {step.minutes} min" if step.minutes else "sharing on")
            elif isinstance(step, Revoke):
                self._sharing(report, step.member, "revoke", lambda a: a.stop_sharing(self.group_id),
                              "sharing revoked")
            elif isinstance(step, Mark):
                report["marks"].append({"name": step.name, "at": iso(self.clock.now())})
                if self.on_mark is not None:
                    self.on_mark(step.name)
            else:
                raise TypeError(f"unknown step {step!r}")
        report["finishedAt"] = iso(self.clock.now())
        return report

    def _wait(self, seconds):
        """Sleeps, checking at least every ``poll_s`` seconds whether the scenario should go on."""
        remaining = seconds
        while remaining > 0:
            chunk = min(self.poll_s, remaining)
            self.clock.sleep(chunk)
            remaining -= chunk
            if remaining > 0 and not self.should_continue():
                return False
        return True

    def _upload(self, report, member, point, recorded, note, expect_rejected, quiet=False):
        account = self.accounts[member]
        recorded_at = iso(recorded)
        try:
            account.upload(self.group_id, point.latitude, point.longitude, point.accuracy_m, recorded_at,
                           str(uuid.uuid4()))
            outcome, ok = "accepted", not expect_rejected
        except ApiError as error:
            outcome, ok = f"refused {error.status} {error.code or ''}".strip(), expect_rejected
        self._event(report, "upload", member, recordedAt=recorded_at, latitude=point.latitude,
                    longitude=point.longitude, accuracyM=point.accuracy_m, outcome=outcome,
                    expected="refused" if expect_rejected else "accepted", note=note)
        if not quiet or not ok:
            flag = "" if ok else "  <-- unexpected"
            self.log(f"  {self._name(member)}: {note or 'point'} {outcome}{flag}")

    def _sharing(self, report, member, kind, action, text):
        try:
            action(self.accounts[member])
            outcome = "ok"
        except ApiError as error:
            outcome = f"failed {error.status} {error.code or ''}".strip()
        self._event(report, kind, member, outcome=outcome)
        self.log(f"  {self._name(member)}: {text} ({outcome})")

    def _event(self, report, kind, member, **details):
        report["events"].append({"at": iso(self.clock.now()), "kind": kind,
                                 "userId": self.accounts[member].user_id, **details})

    def _name(self, member):
        return self.accounts[member].display_name or f"member {member}"
