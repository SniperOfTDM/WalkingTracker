# Third-Party Licenses & Data Attributions

WalkingTracker is licensed under the **GNU General Public License v3.0** (`LICENSE`). It builds on the following open-source libraries, map data, and tooling:

## Map Data & Offline Tile Tooling

- **OpenStreetMap contributors** — Map data used to generate offline `.pmtiles` vector archives and `ways.sqlite` street networks is © OpenStreetMap contributors, licensed under the **Open Database License (ODbL) 1.0** (https://www.openstreetmap.org/copyright).
- **OpenMapTiles / OSM Bright** — Vector tile schema and bundled map style/sprite assets (`app/src/main/assets/styles/`, `app/src/main/assets/sprites/`) based on OpenMapTiles (BSD-3-Clause / CC-BY 4.0 for style assets).
- **PMTiles (Protomaps)** — Single-file vector tile archive specification v3 read on-device by MapLibre Native and `PmtilesStreetExtractor` (BSD-3-Clause, https://github.com/protomaps/PMTiles).
- **Planetiler** — Recommended offline tool for generating `.pmtiles` vector archives from OpenStreetMap `.osm.pbf` extracts (Apache License 2.0, https://github.com/onthegomap/planetiler).
- **Google Noto Sans** — Bundled offline map glyph PBF ranges (`app/src/main/assets/fonts/`) licensed under the **SIL Open Font License 1.1**.

## Android & Kotlin Libraries

| Library | Group / Artifact | License |
| :--- | :--- | :--- |
| **MapLibre Native Android SDK** | `org.maplibre.gl:android-sdk` | BSD-2-Clause |
| **AndroidX Core, Activity, Lifecycle, Navigation** | `androidx.core`, `androidx.activity`, `androidx.lifecycle`, `androidx.navigation` | Apache License 2.0 |
| **Jetpack Compose & Material 3** | `androidx.compose.*` | Apache License 2.0 |
| **AndroidX Room** | `androidx.room:room-*` | Apache License 2.0 |
| **AndroidX DataStore Preferences** | `androidx.datastore:datastore-preferences` | Apache License 2.0 |
| **AndroidX WorkManager** | `androidx.work:work-runtime-ktx` | Apache License 2.0 |
| **AndroidX Biometric & DocumentFile** | `androidx.biometric`, `androidx.documentfile` | Apache License 2.0 |
| **Kotlin & Kotlinx Coroutines** | `org.jetbrains.kotlin`, `org.jetbrains.kotlinx:kotlinx-coroutines-*` | Apache License 2.0 |
| **Google Play Services Location** | `com.google.android.gms:play-services-location` | Android SDK License |
| **JUnit 4** (unit tests) | `junit:junit` | Eclipse Public License 1.0 |

## Optional PC Tools (`tools/`)

- **pyosmium (`osmium`)** — Optional Python binding to libosmium used by `tools/build_ways.py` to build offline `ways.sqlite` street-coverage databases (BSD-2-Clause, https://osmcode.org/pyosmium/).
