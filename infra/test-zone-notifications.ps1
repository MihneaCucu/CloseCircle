# Manual test for zone arrival/departure notifications (SCRUM-24, SCRUM-25) on the emulator.
# The Android app does not upload the phone's location yet, so this script plays the member who moves.
# Local development only: it talks to http://localhost:8080 and the infra/compose.yaml database.
#
#   .\infra\test-zone-notifications.ps1 setup     # accounts, group, zone "Acasă", sharing (run once)
#   .\infra\test-zone-notifications.ps1 enter     # Ana arrives home now
#   .\infra\test-zone-notifications.ps1 exit      # Ana leaves home now
#   .\infra\test-zone-notifications.ps1 delayed   # Ana's arrival from 40 minutes ago is uploaded only now
#
# The zone needs 2 points on the new side; the 2 points before it set where Ana was, so each step sends 4 points.
#
# Sign in on the emulator as the observer: mama@test.local / parola-de-test-123
param([Parameter(Mandatory)][ValidateSet("setup", "enter", "exit", "delayed")][string]$Step)

$ErrorActionPreference = "Stop"
$api = "http://localhost:8080/api/v1"
$password = "parola-de-test-123"
$state = Join-Path $PSScriptRoot ".test-zone-notifications.json"   # ignored by Git: the test group's ID
$inside = @{ latitude = 44.4268; longitude = 26.1025 }             # center of the zone "Acasă"
$outside = @{ latitude = 44.44; longitude = 26.1025 }              # about 1.5 km north

function Invoke-Api($method, $path, $body, $token) {
    $headers = @{}
    if ($token) { $headers.Authorization = "Bearer $token" }
    $json = if ($null -ne $body) { $body | ConvertTo-Json -Depth 5 } else { $null }
    Invoke-RestMethod -Method $method -Uri "$api$path" -Headers $headers -ContentType "application/json; charset=utf-8" `
        -Body ([System.Text.Encoding]::UTF8.GetBytes([string]$json))
}

# Registers the account, or signs in if it already exists.
function Get-Account($email, $name) {
    try {
        $r = Invoke-Api POST "/auth/register" @{ email = $email; password = $password; displayName = $name }
    } catch {
        $r = Invoke-Api POST "/auth/login" @{ email = $email; password = $password }
    }
    @{ id = $r.user.userId; token = $r.accessToken }
}

function Send-Point($group, $token, $point, [datetime]$at) {
    Invoke-Api POST "/groups/$group/locations" @{
        latitude = $point.latitude; longitude = $point.longitude; accuracyM = 15
        recordedAt = $at.ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ss.fffZ")
    } $token | Out-Null
    Write-Host "  point recorded $($at.ToString('HH:mm:ss')) $(if ($point -eq $inside) { 'inside' } else { 'outside' })"
}

# Two points where Ana was, then two on the new side: the second of those confirms the move.
function Send-Move($from, $to, [datetime]$start) {
    if (-not (Test-Path $state)) { throw "Run '.\infra\test-zone-notifications.ps1 setup' first." }
    $group = (Get-Content $state | ConvertFrom-Json).group
    $token = (Get-Account "ana@test.local" "Ana").token   # signed in on each run: tokens last an hour
    Send-Point $group $token $from $start
    Send-Point $group $token $from $start.AddSeconds(20)
    Send-Point $group $token $to $start.AddSeconds(40)
    Send-Point $group $token $to $start.AddSeconds(60)
}

switch ($Step) {
    "setup" {
        $mama = Get-Account "mama@test.local" "Mama"
        $ana = Get-Account "ana@test.local" "Ana"
        $group = (Invoke-Api POST "/groups" @{ name = "Familia (test)" } $mama.token).groupId
        # Accepting invitations has no endpoint yet (SCRUM-13), so Ana joins through the database.
        docker exec infra-postgres-1 psql -U closecircle -d closecircle -qc `
            "insert into group_members(group_id, user_id, member_role) values ('$group', '$($ana.id)', 'MEMBER')"
        Invoke-Api PUT "/groups/$group/me/sharing" @{ sharingEnabled = $true; shareLiveLocation = $true } $ana.token | Out-Null
        # Points may not be older than the moment sharing was turned on; move it back so "delayed" can send old points.
        docker exec infra-postgres-1 psql -U closecircle -d closecircle -qc `
            "update shares set updated_at = now() - interval '3 hours' where group_id = '$group' and user_id = '$($ana.id)'"
        Invoke-Api POST "/groups/$group/zones" @{ name = "Acasă"; center = $inside; radiusM = 150 } $mama.token | Out-Null
        @{ group = $group } | ConvertTo-Json | Set-Content $state
        Write-Host "Ready. On the emulator sign in as mama@test.local / $password and pick the group 'Familia (test)'."
    }
    "enter" {
        Write-Host "Ana arrives home (now):"
        Send-Move $outside $inside (Get-Date).AddSeconds(-70)
    }
    "exit" {
        Write-Host "Ana leaves home (now):"
        Send-Move $inside $outside (Get-Date).AddSeconds(-70)
    }
    "delayed" {
        Write-Host "Ana arrived home 40 minutes ago; her phone uploads only now:"
        # The server ignores points older than the newest one it already used for a zone (a late point must not
        # rewrite history). After earlier runs, forget Ana's zone state, as if her phone had been offline all along.
        docker exec infra-postgres-1 psql -U closecircle -d closecircle -qc `
            "delete from zone_presence where user_id = (select user_id from users where email = 'ana@test.local')"
        Send-Move $outside $inside (Get-Date).AddMinutes(-41)
    }
}
if ($Step -ne "setup") { Write-Host "Within 30 seconds Mama's phone shows the notification." }
