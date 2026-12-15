"""A small CloseCircle API client built on the standard library.

The simulator only talks to the public REST API, logged in as its own synthetic accounts; it never touches the
database. Each Account keeps its own token and logs in again when the token expires (tokens last an hour).
"""
import json
import urllib.error
import urllib.request
from urllib.parse import quote, urlencode, urlparse

LOCAL_HOSTS = {"localhost", "127.0.0.1", "::1"}


class ApiError(Exception):
    """An HTTP error answer. ``code`` is the contract's Problem Details code, when the server sent one."""

    def __init__(self, method, path, status, body):
        self.status = status
        self.body = body if isinstance(body, dict) else {}
        self.code = self.body.get("code")
        super().__init__(f"{method} {path} -> {status}{' ' + self.code if self.code else ''}")


def is_local(base_url):
    return urlparse(base_url).hostname in LOCAL_HOSTS


class Http:
    def __init__(self, base_url, timeout=20):
        self.base_url = base_url.rstrip("/")
        self.timeout = timeout

    def request(self, method, path, body=None, token=None, query=None, headers=None):
        url = self.base_url + "/api/v1" + path
        if query:
            url += "?" + urlencode({k: v for k, v in query.items() if v is not None})
        data = None if body is None else json.dumps(body).encode("utf-8")
        request = urllib.request.Request(url, data=data, method=method)
        request.add_header("Accept", "application/json")
        if data is not None:
            request.add_header("Content-Type", "application/json")
        if token:
            request.add_header("Authorization", "Bearer " + token)
        for name, value in (headers or {}).items():
            request.add_header(name, value)
        try:
            with urllib.request.urlopen(request, timeout=self.timeout) as response:
                return response.status, _json(response.read())
        except urllib.error.HTTPError as error:
            raise ApiError(method, path, error.code, _json(error.read())) from None


def _json(raw):
    if not raw:
        return None
    try:
        return json.loads(raw.decode("utf-8"))
    except ValueError:
        return None


class Account:
    """One synthetic account and the API calls the simulator makes as that account."""

    def __init__(self, http, email, password, user_id=None, display_name=None):
        self.http = http
        self.email = email
        self.password = password
        self.user_id = user_id
        self.display_name = display_name
        self._token = None

    # --- authentication ---

    def register(self, display_name):
        _, body = self.http.request("POST", "/auth/register",
                                    {"email": self.email, "password": self.password, "displayName": display_name})
        self._signed_in(body)
        return self

    def login(self):
        _, body = self.http.request("POST", "/auth/login", {"email": self.email, "password": self.password})
        self._signed_in(body)
        return self

    def _signed_in(self, body):
        self._token = body["accessToken"]
        self.user_id = body["user"]["userId"]
        self.display_name = body["user"]["displayName"]

    def call(self, method, path, body=None, query=None, headers=None):
        if self._token is None:
            self.login()
        try:
            return self.http.request(method, path, body, self._token, query, headers)[1]
        except ApiError as error:
            if error.status != 401:
                raise
            self.login()  # the token expired during a long scenario
            return self.http.request(method, path, body, self._token, query, headers)[1]

    # --- groups, invitations and members ---

    def create_group(self, name):
        return self.call("POST", "/groups", {"name": name})

    def invite(self, group_id, email):
        return self.call("POST", f"/groups/{group_id}/invitations", {"email": email})

    def received_invitations(self):
        return self.call("GET", "/invitations", query={"limit": 100})["items"]

    def accept_invitation(self, invitation_id):
        return self.call("POST", f"/invitations/{invitation_id}/accept")

    def groups(self):
        return self.call("GET", "/groups", query={"limit": 100})["items"]

    def members(self, group_id):
        return self.call("GET", f"/groups/{group_id}/members", query={"limit": 100})["items"]

    def remove_member(self, group_id, user_id):
        return self.call("DELETE", f"/groups/{group_id}/members/{user_id}")

    # --- sharing, zones and locations ---

    def share(self, group_id, duration_minutes=None):
        body = {"sharingEnabled": True, "shareLiveLocation": True}
        if duration_minutes is not None:
            body["durationMinutes"] = duration_minutes
        return self.call("PUT", f"/groups/{group_id}/me/sharing", body)

    def sharing(self, group_id):
        return self.call("GET", f"/groups/{group_id}/me/sharing")

    def stop_sharing(self, group_id):
        return self.call("DELETE", f"/groups/{group_id}/me/sharing")

    def create_zone(self, group_id, name, latitude, longitude, radius_m):
        return self.call("POST", f"/groups/{group_id}/zones",
                         {"name": name, "center": {"latitude": latitude, "longitude": longitude}, "radiusM": radius_m})

    def upload(self, group_id, latitude, longitude, accuracy_m, recorded_at, upload_key):
        return self.call("POST", f"/groups/{group_id}/locations",
                         {"latitude": latitude, "longitude": longitude, "accuracyM": accuracy_m,
                          "recordedAt": recorded_at},
                         headers={"Idempotency-Key": upload_key})

    def latest(self, group_id):
        return self.call("GET", f"/groups/{group_id}/locations/latest", query={"limit": 100})["items"]

    def notifications(self):
        """Every notification of this account, newest event first (follows the pages)."""
        items, cursor = [], None
        while True:
            page = self.call("GET", "/notifications", query={"limit": 100, "cursor": cursor})
            items += page["items"]
            cursor = page.get("nextCursor")
            if not cursor:
                return items

    # --- simulator control (backend routes exist only with SIMULATOR_ENABLED=true) ---

    def start_scenario(self, group_id, scenario, members, duration_seconds):
        return self.call("POST", "/admin/simulator/scenarios",
                         {"groupId": group_id, "scenario": scenario, "members": members,
                          "durationSeconds": duration_seconds})

    def scenario(self, scenario_id):
        return self.call("GET", "/admin/simulator/scenarios/" + quote(scenario_id))

    def scenarios(self, group_id, status=None):
        return self.call("GET", "/admin/simulator/scenarios",
                         query={"groupId": group_id, "status": status, "limit": 20})["items"]

    def stop_scenario(self, scenario_id):
        return self.call("POST", f"/admin/simulator/scenarios/{quote(scenario_id)}/stop")
