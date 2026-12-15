"""Runs SE-01 – SE-08 with the simulator and checks them through the API (SCRUM-27, T-19).

The observer is the group's owner: the person who receives the zone notifications and looks at the map. The member
who moves is the first synthetic member of the setup. Each movement scenario is started through the simulator
routes and played by the runner; at named moments of the plan (marks) the observer's view is read, and at the end
its notifications. SE-06 and SE-07 use a temporary synthetic account each. The rules themselves are in checks.py.
"""
import time
import uuid
from datetime import datetime, timezone

from . import checks
from .api import ApiError
from .runner import iso

SE_IDS = ("SE-01", "SE-02", "SE-03", "SE-04", "SE-05", "SE-06", "SE-07", "SE-08")
SCENARIO_OF = {"SE-01": "CONNECTION_LOSS", "SE-02": "DELAYED_UPDATES", "SE-03": "REVOCATION",
               "SE-04": "TEMPORARY_EXPIRY", "SE-05": "POOR_ACCURACY", "SE-08": "BORDER_OSCILLATION"}
# SE-01 takes longest, so it runs last; SE-07 waits for an invitation to expire.
RUN_ORDER = ("SE-02", "SE-03", "SE-04", "SE-05", "SE-08", "SE-06", "SE-07", "SE-01")
POLL_S = 0.25
POLL_LIMIT_S = 10.0


class Verification:
    """``play(scenario, on_mark)`` starts a scenario through the API, plays it with the mover and returns the run
    report. ``new_account(label)`` registers a temporary synthetic account. ``group``/``zone`` come from setup."""

    def __init__(self, owner, mover, group_id, zone, play, new_account, log=print, clock=time, now=None):
        self.owner = owner
        self.mover = mover
        self.group_id = group_id
        self.zone = zone
        self.play = play
        self.new_account = new_account
        self.log = log
        self.clock = clock  # monotonic() and sleep(), for polling and waiting
        self.now = now or (lambda: datetime.now(timezone.utc))  # wall-clock time, for recordedAt and expiry

    def run(self, ids=SE_IDS):
        results = {}
        for se in [s for s in RUN_ORDER if s in ids]:
            self.log(f"\n=== {se}: {checks.TITLES[se][0]} ===")
            results[se] = getattr(self, "_" + se.replace("-", "").lower())()
            self.log(f"{se}: {results[se].status}")
        return [results[se] for se in SE_IDS if se in results]

    # --- observer helpers ---

    def seen(self, user_id):
        """The observer's latest-location entry for ``user_id``, or None when it is not on the map."""
        return next((i for i in self.owner.latest(self.group_id) if i["userId"] == user_id), None)

    def time_until_gone(self, user_id):
        """Seconds until the observer no longer sees ``user_id``, or None after POLL_LIMIT_S."""
        start = self.clock.monotonic()
        while self.clock.monotonic() - start <= POLL_LIMIT_S:
            if self.seen(user_id) is None:
                return self.clock.monotonic() - start
            self.clock.sleep(POLL_S)
        return None

    def _scenario(self, se, marks):
        """Plays the SE's scenario; ``marks`` maps a mark name to what to observe there."""
        observed = {}

        def on_mark(name):
            if name in marks:
                observed[name] = marks[name]()

        report = self.play(SCENARIO_OF[se], on_mark)
        return report, observed, self.owner.notifications()

    # --- the movement scenarios ---

    def _se01(self):
        report, seen, notes = self._scenario("SE-01", {"reconnect": lambda: self.seen(self.mover.user_id),
                                                       "reconnected": lambda: self.seen(self.mover.user_id)})
        return checks.se01(report, self.mover.user_id, seen.get("reconnect"), seen.get("reconnected"), notes)

    def _se02(self):
        report, seen, _ = self._scenario("SE-02", {"delayed-sent": lambda: self.seen(self.mover.user_id)})
        return checks.se02(report, seen.get("delayed-sent"))

    def _se03(self):
        report, seen, notes = self._scenario("SE-03", {
            "revoke": lambda: self.seen(self.mover.user_id) is not None,
            "revoked": lambda: self.time_until_gone(self.mover.user_id)})
        return checks.se03(report, self.mover.user_id, seen.get("revoke"), seen.get("revoked"), notes)

    def _se04(self):
        report, seen, notes = self._scenario("SE-04", {
            "entered": lambda: self.seen(self.mover.user_id) is not None,
            "expired": lambda: self.time_until_gone(self.mover.user_id)})
        return checks.se04(report, self.mover.user_id, seen.get("entered"), seen.get("expired"), notes)

    def _se05(self):
        report, seen, notes = self._scenario("SE-05", {"poor-accuracy-done": lambda: self.seen(self.mover.user_id)})
        return checks.se05(report, self.mover.user_id, seen.get("poor-accuracy-done"), notes)

    def _se08(self):
        report, _, notes = self._scenario("SE-08", {})
        return checks.se08(report, self.mover.user_id, notes)

    # --- SE-06 and SE-07: membership, with temporary synthetic accounts ---

    def _join(self, account):
        self.owner.invite(self.group_id, account.email)
        invitation = next(i for i in account.received_invitations() if i["groupId"] == self.group_id)
        account.accept_invitation(invitation["invitationId"])

    def _se06(self):
        temp = self.new_account("se06")
        self._join(temp)
        temp.share(self.group_id)
        temp.upload(self.group_id, self.zone["latitude"], self.zone["longitude"], 10.0, iso(self.now()),
                    str(uuid.uuid4()))
        observed = {"visibleBefore": self.seen(temp.user_id) is not None}
        self.log("  temporary member joined and shared; the owner removes them")
        self.owner.remove_member(self.group_id, temp.user_id)
        observed["goneAfterS"] = self.time_until_gone(temp.user_id)
        observed["latestStatus"] = status_of(lambda: temp.latest(self.group_id))
        observed["uploadStatus"] = status_of(lambda: temp.upload(
            self.group_id, self.zone["latitude"], self.zone["longitude"], 10.0, iso(self.now()), str(uuid.uuid4())))
        observed["groupStillListed"] = any(g["groupId"] == self.group_id for g in temp.groups())
        return checks.se06(observed)

    def _se07(self):
        temp = self.new_account("se07")
        invitation = self.owner.invite(self.group_id, temp.email)
        lifetime = (checks.ts(invitation["expiresAt"]) - checks.ts(invitation["createdAt"])).total_seconds()
        observed = {"lifetimeS": lifetime,
                    "listedBefore": any(i["invitationId"] == invitation["invitationId"]
                                        for i in temp.received_invitations())}
        if lifetime > 300:
            return checks.se07(observed)
        wait = (checks.ts(invitation["expiresAt"]) - self.now()).total_seconds() + 2
        self.log(f"  waiting {wait:.0f} s for the invitation to expire")
        self.clock.sleep(max(0.0, wait))
        observed["listedAfter"] = any(i["invitationId"] == invitation["invitationId"]
                                      for i in temp.received_invitations())
        try:
            temp.accept_invitation(invitation["invitationId"])
            observed.update(acceptStatus=200, acceptCode=None, acceptDetail=None)
        except ApiError as error:
            observed.update(acceptStatus=error.status, acceptCode=error.code, acceptDetail=error.body.get("detail"))
        observed["memberAfter"] = any(m["userId"] == temp.user_id for m in self.owner.members(self.group_id))
        return checks.se07(observed)


def status_of(call):
    """The HTTP status of ``call``: 200 when it succeeds."""
    try:
        call()
        return 200
    except ApiError as error:
        return error.status


def render_markdown(results, meta):
    """The results as Markdown: a summary table, then every check and measurement per scenario."""
    lines = ["| SE | Scenario | Result |", "| --- | --- | --- |"]
    for r in results:
        lines.append(f"| {r.se} | {r.title} | **{r.status}** |")
    lines += ["", "Run: " + ", ".join(f"{k} {v}" for k, v in meta.items()), ""]
    for r in results:
        lines += [f"### {r.se}: {r.title}", "", f"Expected: {r.expected} Result: **{r.status}**.", ""]
        if r.unverifiable:
            lines.append(f"- Not verifiable: {r.unverifiable}.")
        for ok, text in r.checks:
            lines.append(f"- {'✅' if ok else '❌'} {text}")
        for name, value in r.measurements.items():
            lines.append(f"- Measured: {name} {value}")
        lines.append("")
    return "\n".join(lines)
