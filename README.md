<div align="center">

<h1>WalkingTracker</h1>

<p>An offline-first Android walking, running, and treadmill tracker with on-device PMTiles vector maps, sensor-fused GPS, and street-level exploration coverage.</p>

<p>
  <a href="https://github.com/SniperOfTDM/WalkingTracker/releases/latest"><strong>Download APK</strong></a>
  &nbsp;|&nbsp;
  <a href="#screen-guide">Screen Guide</a>
  &nbsp;|&nbsp;
  <a href="#features">Features</a>
  &nbsp;|&nbsp;
  <a href="#privacy">Privacy</a>
  &nbsp;|&nbsp;
  <a href="#offline-map-setup-planetiler">Offline Map Setup</a>
  &nbsp;|&nbsp;
  <a href="#architecture">Architecture</a>
  &nbsp;|&nbsp;
  <a href="#build-from-source">Build</a>
  &nbsp;|&nbsp;
  <a href="#development-timeline">Timeline</a>
</p>

<p>
  <img src="https://img.shields.io/badge/Android-10%2B%20(API%2029)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 10+" />
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/Maps-MapLibre%20%2B%20PMTiles%20v3-396CB2?style=flat-square" alt="MapLibre and PMTiles v3" />
  <img src="https://img.shields.io/badge/Network-0%20Permissions-10B981?style=flat-square" alt="Offline, no INTERNET permission" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square" alt="GPL-3.0 License" /></a>
</p>

<br />
<img src="docs/screenshots/hero-showcase.png" alt="WalkingTracker Dark Clay UI: Settings, History, Today Dashboard, Weekly Stats, and Monthly Recap" width="100%" />

</div>

WalkingTracker records outdoor walks, runs, and indoor treadmill sessions locally on Android without an account, cloud sync, or network access. It renders OpenStreetMap vector maps directly from a single local `.pmtiles` archive via MapLibre Native and decodes zoom-14 vector tiles on-device to track street-by-street neighborhood coverage.

## Features

**Tracking & sensor fusion**
- Combines Fused Location GPS, hardware step counter cadence, accelerometer variance, and a self-calibrating linear stride model (`stride = a + b * cadence`) stored in Room (`SpeedFusion`, `StrideRepository`).
- Adaptive GPS polling (`AdaptiveGpsController`) scales fix intervals by motion state, with dead-reckoning fallback on weak fixes, elevation smoothing (`ElevationTracker`), and dwell/crossing stop detection (`StopDetector`).
- Auto-start triggers (`GeofenceManager`, `TriggerStateMachine`, `BootReceiver`) with saved-place dormant zones (Home, School/Uni, Gym) that keep GPS idle indoors and exit with `+30 m` hysteresis.
- Dedicated **Walking**, **Running** (`RunningEngine`), and automatic **Treadmill** detection (`TreadmillEngine`) with separate calibrated treadmill stride and per-place treadmill exclusion.
- Live **Ghost Comparator** against your Best, Last, or Average walk on matched routes, Grade-Adjusted Pace (Minetti polynomial), km split alerts, pace target monitoring, offline TTS voice cues (`VoiceAnnouncer`), and compressed raw `.ndjson.gz` flight logs (`FlightRecorder`).

**Offline maps & street coverage**
- Single-file **PMTiles v3** vector map rendering via MapLibre Native (`MapFileManager`, `MapStyleLoader`) with bundled dark/light styles, OSM Bright sprites, and Noto Sans glyph PBFs.
- Pure-Kotlin on-device PMTiles Hilbert-curve & MVT wire decoder (`PmtilesStreetExtractor`) extracts walkable street segments directly from zoom-14 tiles, merges segments across tile borders, caches them in Room, and matches routes (`MapMatcher`) for area and named-street coverage percentages.
- Optional PC builder (`tools/build_ways.py`) generates an SQLite R-tree `ways.sqlite` street graph as an alternative street-coverage backend.
- Full-history route **Heatmap**, route simplification, and background WorkManager backfill (`CoverageBackfillWorker`, `RouteGeometryBackfillWorker`).

**Stats, UI & system integration**
- Dark-first Clay UI in Jetpack Compose with Light/Dark/Auto theme modes, optional glow effects, and an in-walk **Floating Overlay** (top cutout Island pill or edge-snapping Bubble).
- Today dashboard, Live Walk sheet, Map Hub, Street Coverage, Heatmap, History, Walk Detail & Summary, Stats & Weekly/Monthly Report Recaps, Saved Places with automatic place-pair naming (`PlacePairNamer`), and Diagnostics.
- Home-screen widget (`WalkingTrackerWidgetProvider`), Quick Settings tile (`WalkQuickSettingsTileService`), app launcher shortcuts, GPX 1.1 export (`GpxExporter`), and weekly automatic SAF JSON backups (`BackupManager`).

## Privacy

WalkingTracker is built to be **100% offline**:

- `AndroidManifest.xml` explicitly removes `android.permission.INTERNET` at manifest merge time (`tools:node="remove"`), even if a transitive library declares it.
- No accounts, analytics, crash telemetry, or cloud backups (`android:allowBackup="false"`, `android:usesCleartextTraffic="false"`).
- All walks, coordinates, saved places, and street-coverage caches stay in app-private Room storage (`walkingtracker.db`).
- Optional **Biometric Lock** (immediate, 30 s, or 5 min timeout) and **Hide in Recents** (`FLAG_SECURE`) in Settings.

## Offline Map Setup (Planetiler)

The offline `.pmtiles` vector map is intentionally **not committed** to this repository because regional archives are hundreds of megabytes. Generate a PMTiles v3 archive locally for your country or region using [Planetiler](https://github.com/onthegomap/planetiler) and an OpenStreetMap `.osm.pbf` extract from [Geofabrik](https://download.geofabrik.de/):

1. Install **Java 21+** and download the latest `planetiler.jar` from [Planetiler Releases](https://github.com/onthegomap/planetiler/releases).
2. Download a regional `.osm.pbf` extract from Geofabrik (example: `region-latest.osm.pbf`) into `data/sources/`.
3. Build a PMTiles v3 vector archive locally:

```bash
java -Xmx8g -jar planetiler.jar \
  --osm-path=data/sources/region-latest.osm.pbf \
  --output=map/region.pmtiles \
  --download \
  --force
```

*(For smaller areas, you can also let Planetiler download a region directly with `--area=<geofabrik-region>` instead of `--osm-path`, e.g., `--area=monaco --output=map/monaco.pmtiles --download`.)*

4. Copy the generated `.pmtiles` file to your phone over USB.
5. In WalkingTracker, open **Settings → Offline PMTiles Map**, select your `.pmtiles` file, and wait for the header check to complete. Street coverage extraction runs automatically on-device from that same file.

> **Optional PC street graph:** If you prefer building a dedicated `ways.sqlite` R-tree database instead of on-device MVT extraction, see [`tools/README.md`](tools/README.md) for `tools/build_ways.py` commands.

## Architecture

| Layer | Key files | Responsibility |
| :--- | :--- | :--- |
| **Database** | [`AppDatabase.kt`](app/src/main/java/com/you/walkingtracker/data/db/AppDatabase.kt), [`Entities.kt`](app/src/main/java/com/you/walkingtracker/data/db/Entities.kt), [`Daos.kt`](app/src/main/java/com/you/walkingtracker/data/db/Daos.kt) | Room v9 database (15 tables, migrations 1→9) for walks, track points, steps, stride model, places, stops, route geometry, street coverage, and tile cache |
| **Tracking Engine** | [`TrackingService.kt`](app/src/main/java/com/you/walkingtracker/tracking/TrackingService.kt), [`WalkSession.kt`](app/src/main/java/com/you/walkingtracker/tracking/WalkSession.kt), [`SpeedFusion.kt`](app/src/main/java/com/you/walkingtracker/tracking/SpeedFusion.kt), [`AdaptiveGpsController.kt`](app/src/main/java/com/you/walkingtracker/tracking/AdaptiveGpsController.kt) | Foreground `location\|health` service, sensor-fused speed/distance, GPS drift & dead reckoning, elevation, stop detection, running & treadmill modes |
| **Auto-Start & Places** | [`GeofenceManager.kt`](app/src/main/java/com/you/walkingtracker/tracking/GeofenceManager.kt), [`TriggerStateMachine.kt`](app/src/main/java/com/you/walkingtracker/tracking/TriggerStateMachine.kt), [`V5InsightsLogic.kt`](app/src/main/java/com/you/walkingtracker/tracking/V5InsightsLogic.kt) | Saved-place dormant zones, activity/geofence trigger state machine, automatic place-pair walk naming, Grade-Adjusted Pace |
| **Offline Map & Ways** | [`MapFileManager.kt`](app/src/main/java/com/you/walkingtracker/map/MapFileManager.kt), [`PmtilesStreetExtractor.kt`](app/src/main/java/com/you/walkingtracker/ways/PmtilesStreetExtractor.kt), [`MapMatcher.kt`](app/src/main/java/com/you/walkingtracker/ways/MapMatcher.kt), [`GhostComparator.kt`](app/src/main/java/com/you/walkingtracker/ways/GhostComparator.kt) | Atomic PMTiles v3 import/validation, pure-Kotlin zoom-14 MVT street extraction, HMM/graph map matching, route fingerprinting, and live Ghost comparison |
| **UI & Widgets** | [`AppNavigation.kt`](app/src/main/java/com/you/walkingtracker/ui/AppNavigation.kt), [`FloatingWalkOverlay.kt`](app/src/main/java/com/you/walkingtracker/tracking/FloatingWalkOverlay.kt), [`WalkingTrackerWidgetProvider.kt`](app/src/main/java/com/you/walkingtracker/widget/WalkingTrackerWidgetProvider.kt) | Jetpack Compose Clay screens, MapLibre views, floating Island/Bubble overlay, home widget, and Quick Settings tile |
| **Background & Export** | [`Workers.kt`](app/src/main/java/com/you/walkingtracker/worker/Workers.kt), [`BackupManager.kt`](app/src/main/java/com/you/walkingtracker/util/BackupManager.kt), [`GpxExporter.kt`](app/src/main/java/com/you/walkingtracker/util/GpxExporter.kt) | WorkManager backfill/summary/health-check/backup workers, SAF JSON export/import, and GPX 1.1 export |

## Screen Guide

Every screenshot below is captured directly from the app with no personal addresses or map coordinates exposed:

<table>
  <tr>
    <td width="190" align="center" valign="middle">
      <img src="docs/screenshots/today.png" alt="Today Dashboard" width="170" />
    </td>
    <td valign="middle">
      <p><strong>Today Dashboard</strong></p>
      <ul>
        <li>Live daily step progress ring, distance, and active time with one-tap <code>Start walk</code> and <code>Treadmill</code> buttons.</li>
        <li>Rolling streak card with configurable minimum walk distance/step goal and 1 grace day per week.</li>
        <li>Today's Breakdown grid for active calories, average speed, floors climbed, and daily walk count.</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="190" align="center" valign="middle">
      <img src="docs/screenshots/history.png" alt="Walk History" width="170" />
    </td>
    <td valign="middle">
      <p><strong>History &amp; Filters</strong></p>
      <ul>
        <li>Filter recorded walks by time range, activity mode (<code>Walk</code>, <code>Run</code>, <code>Treadmill</code>), custom tags (<code>#commute</code>, <code>#exercise</code>, <code>#errand</code>), and saved places.</li>
        <li>Each card previews a simplified route sparkline alongside timestamp, distance, speed, and step count, plus optional tiny-walk filtering.</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="190" align="center" valign="middle">
      <img src="docs/screenshots/stats.png" alt="Stats" width="170" />
    </td>
    <td valign="middle">
      <p><strong>Stats &amp; Personal Bests</strong></p>
      <ul>
        <li>Switch across <code>Week</code>, <code>Month</code>, <code>Year</code>, and <code>All</code> time ranges and filter by Walk, Run, or Treadmill.</li>
        <li>Interactive bar chart toggling between Distance and Steps, plus all-time Personal Bests for longest walk and fastest speed.</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="190" align="center" valign="middle">
      <img src="docs/screenshots/report.png" alt="Weekly Report and Monthly Recap" width="170" />
    </td>
    <td valign="middle">
      <p><strong>Weekly Report &amp; Monthly Recap</strong></p>
      <ul>
        <li>7-day distance, step, active streak, best pace, and tag breakdown with week-over-week comparison.</li>
        <li>Offline Monthly Recap card with moving time, active calories, best streak, and one-tap <code>Save Monthly Recap Image</code>.</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="190" align="center" valign="middle">
      <img src="docs/screenshots/settings.png" alt="Settings" width="170" />
    </td>
    <td valign="middle">
      <p><strong>Settings &amp; Privacy</strong></p>
      <ul>
        <li>Dark-first theme mode (<code>Dark</code> / <code>Light</code> / <code>Auto</code>), accent glow toggle, and optional Material You system colors.</li>
        <li><code>Biometric / Device PIN lock</code> and <code>Hide app preview in Recents</code> (<code>FLAG_SECURE</code>), plus step goal, weight, units, pace target, voice cues, and floating overlay controls.</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="190" align="center" valign="middle">
      <img src="docs/screenshots/storage.png" alt="Data and Storage" width="170" />
    </td>
    <td valign="middle">
      <p><strong>Offline Data &amp; Storage</strong></p>
      <ul>
        <li>Full breakdown of app-private storage: imported <code>map.pmtiles</code> (age and zoom range), optional <code>ways.sqlite</code>, Room database (Schema v9), and auto-pruned <code>.ndjson.gz</code> Flight Recorder logs.</li>
      </ul>
    </td>
  </tr>
  <tr>
    <td width="190" align="center" valign="middle">
      <img src="docs/screenshots/more.png" alt="More Hub" width="170" />
    </td>
    <td valign="middle">
      <p><strong>More Hub</strong></p>
      <ul>
        <li>Quick access to Weekly Report &amp; Monthly Recap, Saved Places &amp; Auto-Triggers, Settings, Diagnostics &amp; Trigger Log, Data &amp; Storage, and the Xiaomi / HyperOS background setup guide.</li>
      </ul>
    </td>
  </tr>
</table>

## Build from Source

Requires **JDK 17** and **Android SDK (compileSdk 36, minSdk 29 / Android 10+)**.

```bash
git clone https://github.com/SniperOfTDM/WalkingTracker.git
cd WalkingTracker

# Build debug APK
./gradlew assembleDebug

# Build R8-minified, resource-shrunk release APKs (arm64-v8a, armeabi-v7a, universal)
./gradlew assembleRelease

# Run all 18 JVM unit test suites (no Android device required)
./gradlew testDebugUnitTest
```

On Windows PowerShell, use `.\gradlew.bat assembleDebug` and `.\gradlew.bat testDebugUnitTest`.

<details>
<summary>Project structure</summary>

```text
app/src/
├── main/
│   ├── AndroidManifest.xml          # Strips INTERNET permission; location|health FGS
│   ├── assets/
│   │   ├── fonts/                   # Offline Noto Sans glyph PBFs (Regular, Bold, Italic)
│   │   ├── sprites/                 # OSM Bright 1x/2x vector sprites
│   │   └── styles/                  # Bundled dark.json and light.json MapLibre styles
│   └── java/com/you/walkingtracker/
│       ├── data/                    # Room database, DAOs, entities, DataStore settings, repositories
│       ├── map/                     # PMTiles v3 importer and MapLibre style loader
│       ├── tracking/                # Foreground service, GPS/sensor fusion, running, treadmill, overlay, voice
│       ├── ui/                      # Compose screens (Today, Live, Map, Coverage, Heatmap, History, Stats, Places, Settings)
│       ├── util/                    # BackupManager, GpxExporter, Formatters, Permissions
│       ├── ways/                    # Pure-Kotlin PMTiles street extractor, MapMatcher, GhostComparator, WaysFileManager
│       ├── widget/                  # AppWidget provider and Quick Settings tile
│       └── worker/                  # WorkManager backfill, reports, nudges, health check, weekly backups
└── test/java/com/you/walkingtracker/
    └── ...                          # 18 JUnit 4 unit test suites covering fusion, stops, matching, ghost, treadmill, UI state
tools/
├── build_ways.py                    # Optional offline OSM .osm.pbf -> ways.sqlite R-tree builder
└── README.md
```

</details>

## Development Timeline

Developed privately from 2026-11-28 (v1 to v5) before getting into hackathons. Published to GitHub on 2026-12-21, with the codebase organized into topical commits from the working tree.

## Attributions & License

Map data generated with Planetiler or `tools/build_ways.py` is **© OpenStreetMap contributors** ([ODbL 1.0](https://www.openstreetmap.org/copyright)). Powered by **MapLibre Native**, **PMTiles**, **Planetiler**, **Jetpack Compose**, and **AndroidX Room**. Full third-party license notices are listed in [`THIRD_PARTY_LICENSES.md`](THIRD_PARTY_LICENSES.md).

Licensed under the **GNU General Public License v3.0**. See [`LICENSE`](LICENSE).
