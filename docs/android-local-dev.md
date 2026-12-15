# Android app: local development (T-23)

The app in `mobile/` is a single Gradle module (Kotlin, Jetpack Compose, Material 3). Debug builds talk to a backend running on your machine; release builds point at the Render API.

## Run it against a local backend

1. Start PostgreSQL and the API as described in [deployment.md](deployment.md#local-development).
2. Build and install the debug app. The emulator reaches the host machine at `10.0.2.2`:

```sh
cd mobile
./gradlew :app:installDebug                                   # API on http://10.0.2.2:8080/
./gradlew :app:installDebug -PapiBaseUrl=http://10.0.2.2:8081/  # API on another port
```

Debug builds allow plain HTTP only to `10.0.2.2` and `localhost` (`app/src/debug/res/xml/network_security_config.xml`). Release builds use HTTPS only.

3. Create an account on the sign-in screen, then create a group on the Hartă screen.

## What is real and what is not yet

| Screen / action | Source |
| --- | --- |
| Register, sign in, token kept on the phone | `POST /auth/register`, `POST /auth/login` |
| Group list, create a group | `GET /groups`, `POST /groups` |
| Start sharing, pick a duration, stop sharing | `PUT` / `DELETE /groups/{id}/me/sharing`, `GET /users/me/sharing` |
| Members, freshness, accuracy, map positions | `GET /groups/{id}/locations/latest` |
| Map | MapLibre with the light "positron" style from OpenFreeMap (OpenStreetMap data); the camera fits the members who have a position |
| "Oprește partajarea în toate grupurile" | one `DELETE` per group that is on (there is no bulk endpoint) |
| Invite by email (owner and admin only), invitations you sent, invitations waiting for you | `POST` / `GET /groups/{id}/invitations`, `GET /invitations` |
| Invitations: Acceptă / Refuză | the buttons only show a message: there is no accept or decline endpoint yet (SCRUM-13) |
| Zones: list, create (name, center, radius), edit, turn on/off, delete | `GET` / `POST /groups/{id}/zones`, `PATCH` / `DELETE /groups/{id}/zones/{zoneId}`; only the owner and admins see the edit controls |
| Alerte: zone arrivals and departures | `GET /notifications`, refreshed with everything else (every 30 s while the app runs); opening the tab marks them read with `PATCH /notifications/{id}` |
| Late alerts: "ÎNTÂRZIAT 30 MIN", "Primită 08:10 · eveniment real 07:40" | `data.delayed` and `data.eventAt` from the server; the list is ordered by when events happened |
| Android notification for a new arrival/departure | Shown while the app process is running; tapping it opens Alerte. Asks for the notification permission on Android 13+. A closed app gets nothing until push (FCM) is added |
| The "Mă anunță când" choices on a zone | kept on the phone only; every other member of the group is notified for now |

The map style and tiles come from OpenFreeMap's public server (free, no key). That suits development; before real traffic, self-host the tiles or pick a paid provider (see the `shortcut:` note in `LiveMap.kt`). The app sends a `User-Agent` of its own and shows the "© OpenFreeMap · © OpenStreetMap" credit. The emulator needs internet access to load the map.

Members who do not share with you are not returned by the API, so they do not appear in the member list. The app does not upload the phone's location yet.

## Seeding a second member for a manual check

You can invite someone from the app (the "+ Invită" link above the member list), but accepting is not possible yet (SCRUM-13). Until then, add members to a group directly in the local database. This is for local testing only.

```sh
docker exec infra-postgres-1 psql -U closecircle -d closecircle -c \
  "insert into group_members(group_id, user_id, member_role) values ('<group-id>', '<user-id>', 'MEMBER')"
```

Then, as that user, `PUT /groups/{id}/me/sharing` with `{"sharingEnabled":true,"shareLiveLocation":true}` and `POST /groups/{id}/locations`. A recording earlier than the last sharing change is refused (`403 LOCATION_CONSENT_CHANGED`), so upload after turning sharing on.

## Trying arrival and departure notifications

The app does not upload the phone's location yet, so send points for the member who moves with the API. You need two accounts in the same group (see the previous section), sharing turned on for the one who moves, and a zone. Sign in on the emulator as the **other** member.

An entry or exit needs **2 points** on the new side, and the very first 2 points only set where the member is. So: 2 points outside, then 2 points inside gives one "a ajuns la". Each point must be recorded after sharing was turned on and not in the future:

```powershell
$token = "<the moving member's accessToken>"
$group = "<group id>"
function Send-Point($lat, $lon) {
  $body = @{ latitude = $lat; longitude = $lon; accuracyM = 15; recordedAt = (Get-Date).ToUniversalTime().ToString("o") } | ConvertTo-Json
  Invoke-RestMethod -Method Post -Uri "http://localhost:8080/api/v1/groups/$group/locations" `
    -Headers @{ Authorization = "Bearer $token" } -ContentType "application/json" -Body $body
  Start-Sleep -Seconds 1
}
Send-Point 44.44 26.1025; Send-Point 44.44 26.1025      # outside: baseline
Send-Point 44.4268 26.1025; Send-Point 44.4268 26.1025  # inside the zone: "a ajuns la"
```

Within 30 seconds the other member's phone shows the Android notification and the row in Alerte.

To see a **late** alert, give the points a `recordedAt` from more than 15 minutes ago, as if the phone had been offline. A point may not be older than the moment sharing was last turned on, so turn sharing on first and wait, or (local database only) move that moment back:

```sh
docker exec infra-postgres-1 psql -U closecircle -d closecircle -c \
  "update shares set updated_at = now() - interval '2 hours' where user_id = '<moving member id>'"
```

Then use `(Get-Date).ToUniversalTime().AddMinutes(-40).ToString("o")`, `-39`, `-38`, `-37` as the four `recordedAt` values. The alert shows "ÎNTÂRZIAT" with the real time, and it is listed below newer events.

## Tests and the coverage gate

```sh
cd mobile
./gradlew :app:testDebugUnitTest :app:coverageVerification :app:coverageReport
```

`coverageVerification` fails below 80% line coverage on `data`, `domain` and the view model. The Compose screens are not part of that number: they are checked by running the app. The HTML report is in `app/build/reports/jacoco/coverageReport/html`. CI runs the same tasks in `.github/workflows/android.yml`.

## Smaller emulator window

The window of the `Pixel_10_Pro` AVD is as tall as the screen. Its saved size is `window.scale` in `~/.android/avd/Pixel_10_Pro.avd/emulator-user.ini`: `0.35` gives about 450 x 1000 px, `-1` fits the screen. For one run only: `emulator -avd Pixel_10_Pro -scale 0.35`. The Android Studio emulator window can also be resized by dragging a corner.

## Push and invitation codes

Push needs a Firebase project: add the Android app `com.closecircle.app` and save its `google-services.json` as `mobile/app/google-services.json` (git-ignored). Without the file the app builds and runs and push is off. On Android 13+ the notification permission is asked at sign-in. Invitation emails open `closecircle://invite?code=...`; the code can also be typed in the "Am un cod de invitație" field on the Alerte tab. To test the link on the emulator: `adb shell am start -a android.intent.action.VIEW -d "closecircle://invite?code=K7M2Q-9XH4T"`.

