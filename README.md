# Adyapan LeadDialer (Android)

Native Android (Kotlin) CRM & attendance application for Adyapan (`com.adyapan.leaddialer`).

## Maintained By
**Rupesh Rupak** (`rupeshrupak222` · `rrupa2289@gmail.com`)

## Current Release
- **Version:** `1.2.5` (`versionCode = 25`)
- **Firebase Project:** `leaddialer-4ac7e`

## Key Features
- Lead management & click-to-call dialer (Leads & Call History)
- Selfie + GPS geofenced attendance with real-time Calendar sync (`attendance/{uid}/dates/{yyyy-MM-dd}`)
- Live attendance rules driven by **Firebase Remote Config** & server-side **Cloud Functions**:
  - `<= 11:15:00` → **Present**
  - `11:15:01 – 13:00:00` → **Late** (when `late_marking_enabled = true`)
  - `>= 13:00:01` → **Half Day**
- Push notifications & announcements (FCM)

## Remote Config Parameters
| Key | Default | Description |
|---|---|---|
| `attendance_start_time` | `"11:15"` | Attendance start time (`HH:mm`) |
| `attendance_cutoff_time` | `"11:15"` | Last on-time Present cutoff (falls back to `attendance_start_time`) |
| `attendance_grace_period` | `0` | Grace minutes after cutoff |
| `half_day_time` | `"13:00"` | Half Day threshold (`HH:mm`) |
| `late_marking_enabled` | `true` | Enable/disable Late status marking |

## Cloud Functions (`functions/`)
Runtime: **Node.js 22 (Gen 2)**
- `applyAttendanceRulesOnCheckIn` — enforces Remote Config rules on `attendance/{userId}/dates/{dateId}`
- `applyAttendanceRulesOnPunchIn` — enforces Remote Config rules on `attendance/{docId}`

```powershell
cd "E:\LEAD DIALER"
firebase deploy --only functions:applyAttendanceRulesOnCheckIn,functions:applyAttendanceRulesOnPunchIn --project leaddialer-4ac7e
```

## Build Release AAB
Requires local `keystore.properties` (gitignored) and `app/google-services.json`.

```powershell
.\gradlew.bat bundleRelease --console=plain
```
Output: `app/build/outputs/bundle/release/app-release.aab`
