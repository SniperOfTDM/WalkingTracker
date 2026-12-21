# WalkingTracker Offline Street Network Builder (`tools/build_ways.py`)

`build_ways.py` extracts walkable streets and paths around your home/city from a local OpenStreetMap `.osm.pbf` file (such as a Geofabrik regional extract `region-latest.osm.pbf`), splits ways into intersection-to-intersection segments, indexes them with an SQLite R-tree (`seg_rtree`) and adjacency graph (`neighbour`), and outputs `ways.sqlite` for import into the **WalkingTracker** Android app.

It runs **100% offline** on your PC — your coordinates never leave your machine.

---

## 1. Windows Setup

1. Ensure **Python 3.10+** is installed (`python --version`).
2. Install `pyosmium`:
   ```powershell
   pip install osmium
   ```
3. Place your OpenStreetMap extract at `data\sources\region-latest.osm.pbf` (or pass any custom path with `--pbf`).

---

## 2. Example Commands

### Build an 8 km radius around a center coordinate
```powershell
python tools\build_ways.py --center 39.9255,32.8662 --radius-km 8 --out ways.sqlite
```

### Specify a custom `.osm.pbf` path
```powershell
python tools\build_ways.py --pbf C:\Maps\region-latest.osm.pbf --center 41.0082,28.9784 --radius-km 8 --out ways.sqlite
```

### Include `footway=sidewalk` and `footway=crossing`
By default, separately mapped sidewalks and crosswalks (`footway=sidewalk`, `footway=crossing`) are excluded so they don't duplicate the road they run alongside. To include them:
```powershell
python tools\build_ways.py --center 39.9255,32.8662 --radius-km 8 --include-sidewalks --out ways.sqlite
```

---

## 3. Importing `ways.sqlite` into the App

1. Copy `ways.sqlite` to your phone (USB file transfer).
2. In **WalkingTracker**, open **Settings -> Offline Ways Database (Street Coverage)** and tap **Import ways.sqlite**.
3. Pick `ways.sqlite`. The app validates the schema (`segment`, `neighbour`, `meta`, `seg_rtree`), atomically copies it into app-private storage, displays the center/radius, age in days, and total walkable kilometres, and automatically backfills street coverage over your existing walks.
