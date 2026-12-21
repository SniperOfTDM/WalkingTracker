#!/usr/bin/env python3
"""
WalkingTracker offline street network builder (tools/build_ways.py).

Reads a local OpenStreetMap .osm.pbf extract (e.g. data/sources/region-latest.osm.pbf)
using pyosmium, extracts walkable highway ways inside a circle around --center LAT,LON
with radius --radius-km, splits ways into segments at intersections (nodes shared by 2+
walkable ways), builds an adjacency table (`neighbour`) and an SQLite R-tree (`seg_rtree`),
and writes `ways.sqlite`.

Runs 100% offline. Your coordinates never leave your PC.
"""

import argparse
import datetime
import json
import math
import os
import sqlite3
import sys
from collections import defaultdict

try:
    import osmium
except ImportError:
    print(
        "ERROR: pyosmium is not installed.\n"
        "On Windows, install it with:\n"
        "    pip install osmium\n"
        "See tools/README.md for full instructions.",
        file=sys.stderr,
    )
    sys.exit(1)


EARTH_RADIUS_M = 6_371_008.8

INCLUDED_HIGHWAYS = {
    "residential",
    "living_street",
    "pedestrian",
    "footway",
    "path",
    "steps",
    "service",
    "unclassified",
    "tertiary",
    "secondary",
    "cycleway",
}

EXCLUDED_HIGHWAYS = {
    "motorway",
    "motorway_link",
    "trunk",
    "trunk_link",
    "construction",
    "proposed",
}


def haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    p1 = math.radians(lat1)
    p2 = math.radians(lat2)
    dp = p2 - p1
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2.0) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2.0) ** 2
    return 2.0 * EARTH_RADIUS_M * math.asin(min(1.0, math.sqrt(max(0.0, a))))


def bearing_deg(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    p1 = math.radians(lat1)
    p2 = math.radians(lat2)
    dl = math.radians(lon2 - lon1)
    y = math.sin(dl) * math.cos(p2)
    x = math.cos(p1) * math.sin(p2) - math.sin(p1) * math.cos(p2) * math.cos(dl)
    brng = math.degrees(math.atan2(y, x))
    return (brng + 360.0) % 360.0


def polyline_length_m(coords: list[tuple[float, float]]) -> float:
    total = 0.0
    for i in range(len(coords) - 1):
        total += haversine_m(coords[i][0], coords[i][1], coords[i + 1][0], coords[i + 1][1])
    return total


def is_walkable_way(tags, include_sidewalks: bool) -> bool:
    hw = tags.get("highway")
    if not hw or hw in EXCLUDED_HIGHWAYS or hw not in INCLUDED_HIGHWAYS:
        return False

    foot = tags.get("foot", "").lower()
    if foot == "no":
        return False

    access = tags.get("access", "").lower()
    if access in ("private", "no") and foot not in ("yes", "designated", "permissive"):
        return False

    if not include_sidewalks and hw == "footway":
        fw = tags.get("footway", "").lower()
        if fw in ("sidewalk", "crossing"):
            return False

    return True


class WayPassHandler(osmium.SimpleHandler):
    """
    Pass 1: Scans ways (without node locations for speed) to find walkable ways and
    collect all referenced node IDs.
    """

    def __init__(self, include_sidewalks: bool):
        super().__init__()
        self.include_sidewalks = include_sidewalks
        self.ways = []  # list of (way_id, name, highway, [node_ids])
        self.needed_nodes = set()

    def way(self, w):
        if len(w.nodes) < 2:
            return
        if not is_walkable_way(w.tags, self.include_sidewalks):
            return
        node_ids = [n.ref for n in w.nodes]
        name = w.tags.get("name", "") or ""
        hw = w.tags.get("highway", "")
        self.ways.append((int(w.id), name, hw, node_ids))
        self.needed_nodes.update(node_ids)


class NodePassHandler(osmium.SimpleHandler):
    """
    Pass 2: Reads coordinates of needed nodes that fall within a bounding box slightly
    larger than the target radius.
    """

    def __init__(self, needed_nodes: set[int], min_lat: float, max_lat: float, min_lon: float, max_lon: float):
        super().__init__()
        self.needed_nodes = needed_nodes
        self.min_lat = min_lat
        self.max_lat = max_lat
        self.min_lon = min_lon
        self.max_lon = max_lon
        self.coords = {}  # node_id -> (lat, lon)

    def node(self, n):
        nid = int(n.id)
        if nid not in self.needed_nodes:
            return
        if not n.location.valid():
            return
        lat = n.location.lat
        lon = n.location.lon
        if self.min_lat <= lat <= self.max_lat and self.min_lon <= lon <= self.max_lon:
            self.coords[nid] = (lat, lon)


def build_ways_database(
    pbf_path: str,
    center_lat: float,
    center_lon: float,
    radius_km: float,
    out_path: str,
    include_sidewalks: bool,
):
    if not os.path.exists(pbf_path):
        print(f"ERROR: Input PBF file not found: {pbf_path}", file=sys.stderr)
        sys.exit(1)

    radius_m = radius_km * 1000.0
    # Bounding box margin (+1.5 km) so ways crossing the circle edge keep their end nodes
    margin_m = radius_m + 1500.0
    dlat = margin_m / 111_320.0
    dlon = margin_m / (111_320.0 * max(0.05, math.cos(math.radians(center_lat))))
    min_lat, max_lat = center_lat - dlat, center_lat + dlat
    min_lon, max_lon = center_lon - dlon, center_lon + dlon

    print(f"[1/4] Scanning walkable ways in {pbf_path} ...")
    way_handler = WayPassHandler(include_sidewalks=include_sidewalks)
    way_handler.apply_file(pbf_path, locations=False)
    print(f"      Candidate walkable ways in PBF: {len(way_handler.ways):,}")

    print(f"[2/4] Loading node coordinates near ({center_lat:.5f}, {center_lon:.5f}) r={radius_km} km ...")
    node_handler = NodePassHandler(way_handler.needed_nodes, min_lat, max_lat, min_lon, max_lon)
    node_handler.apply_file(pbf_path, locations=True)
    coords = node_handler.coords
    del way_handler.needed_nodes
    print(f"      Nodes in bounding box: {len(coords):,}")

    # Filter ways to those that have all nodes inside bbox and at least one node inside radius_m
    local_ways = []
    node_way_count = defaultdict(int)
    for way_id, name, hw, nids in way_handler.ways:
        # Split into contiguous runs of nodes that exist in our bbox
        run = []
        for nid in nids:
            if nid in coords:
                run.append(nid)
            else:
                if len(run) >= 2:
                    if any(haversine_m(center_lat, center_lon, coords[n][0], coords[n][1]) <= radius_m for n in run):
                        local_ways.append((way_id, name, hw, run))
                        for n in set(run):
                            node_way_count[n] += 1
                run = []
        if len(run) >= 2:
            if any(haversine_m(center_lat, center_lon, coords[n][0], coords[n][1]) <= radius_m for n in run):
                local_ways.append((way_id, name, hw, run))
                for n in set(run):
                    node_way_count[n] += 1

    print(f"[3/4] Splitting {len(local_ways):,} local ways at intersections ...")
    intersection_nodes = {nid for nid, cnt in node_way_count.items() if cnt >= 2}

    segments = []  # dicts of segment rows
    node_to_segments = defaultdict(list)
    seg_id = 0

    for way_id, name, hw, nids in local_ways:
        start_idx = 0
        for idx in range(1, len(nids)):
            is_end = idx == len(nids) - 1
            is_inter = nids[idx] in intersection_nodes
            if is_inter or is_end:
                sub_nids = nids[start_idx : idx + 1]
                start_idx = idx
                sub_coords = [coords[n] for n in sub_nids]
                # Keep segment if its midpoint or either endpoint is inside radius_m
                mid = sub_coords[len(sub_coords) // 2]
                if haversine_m(center_lat, center_lon, mid[0], mid[1]) > radius_m:
                    continue
                length_m = polyline_length_m(sub_coords)
                if length_m < 1.0:
                    continue
                seg_id += 1
                brng = bearing_deg(sub_coords[0][0], sub_coords[0][1], sub_coords[-1][0], sub_coords[-1][1])
                s_node = sub_nids[0]
                e_node = sub_nids[-1]
                lats = [c[0] for c in sub_coords]
                lons = [c[1] for c in sub_coords]
                geom_json = json.dumps([[round(c[0], 6), round(c[1], 6)] for c in sub_coords], separators=(",", ":"))
                segments.append(
                    {
                        "id": seg_id,
                        "way_id": way_id,
                        "name": name,
                        "highway": hw,
                        "length_m": round(length_m, 2),
                        "bearing_deg": round(brng, 1),
                        "geom": geom_json,
                        "start_node": s_node,
                        "end_node": e_node,
                        "min_lat": min(lats),
                        "max_lat": max(lats),
                        "min_lon": min(lons),
                        "max_lon": max(lons),
                    }
                )
                node_to_segments[s_node].append(seg_id)
                if e_node != s_node:
                    node_to_segments[e_node].append(seg_id)

    # Build neighbour pairs (segments sharing start_node or end_node)
    neighbour_pairs = set()
    for _, sids in node_to_segments.items():
        if len(sids) < 2:
            continue
        for i in range(len(sids)):
            for j in range(i + 1, len(sids)):
                a, b = sids[i], sids[j]
                if a != b:
                    neighbour_pairs.add((a, b))
                    neighbour_pairs.add((b, a))

    total_km = sum(s["length_m"] for s in segments) / 1000.0

    print(f"[4/4] Writing SQLite database to {out_path} ...")
    if os.path.exists(out_path):
        os.remove(out_path)
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)

    conn = sqlite3.connect(out_path)
    cur = conn.cursor()
    cur.executescript(
        """
        PRAGMA journal_mode = OFF;
        PRAGMA synchronous = OFF;

        CREATE TABLE segment (
            id INTEGER PRIMARY KEY,
            way_id INTEGER NOT NULL,
            name TEXT NOT NULL,
            highway TEXT NOT NULL,
            length_m REAL NOT NULL,
            bearing_deg REAL NOT NULL,
            geom TEXT NOT NULL,
            start_node INTEGER NOT NULL,
            end_node INTEGER NOT NULL
        );

        CREATE TABLE neighbour (
            segment_id INTEGER NOT NULL,
            neighbour_id INTEGER NOT NULL,
            PRIMARY KEY (segment_id, neighbour_id)
        );
        CREATE INDEX idx_neighbour_seg ON neighbour(segment_id);

        CREATE TABLE meta (
            created TEXT NOT NULL,
            center TEXT NOT NULL,
            radius REAL NOT NULL,
            source_timestamp TEXT NOT NULL,
            total_km REAL NOT NULL
        );

        CREATE VIRTUAL TABLE seg_rtree USING rtree(
            id,
            minLat, maxLat,
            minLon, maxLon
        );
        """
    )

    cur.executemany(
        """
        INSERT INTO segment (id, way_id, name, highway, length_m, bearing_deg, geom, start_node, end_node)
        VALUES (:id, :way_id, :name, :highway, :length_m, :bearing_deg, :geom, :start_node, :end_node)
        """,
        segments,
    )

    cur.executemany(
        """
        INSERT INTO seg_rtree (id, minLat, maxLat, minLon, maxLon)
        VALUES (:id, :min_lat, :max_lat, :min_lon, :max_lon)
        """,
        segments,
    )

    cur.executemany(
        "INSERT INTO neighbour (segment_id, neighbour_id) VALUES (?, ?)",
        sorted(neighbour_pairs),
    )

    now_iso = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    mtime = os.path.getmtime(pbf_path)
    src_iso = datetime.datetime.fromtimestamp(mtime, datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    center_str = f"{center_lat:.6f},{center_lon:.6f}"
    cur.execute(
        "INSERT INTO meta (created, center, radius, source_timestamp, total_km) VALUES (?, ?, ?, ?, ?)",
        (now_iso, center_str, float(radius_km), src_iso, round(total_km, 3)),
    )

    conn.commit()
    cur.execute("VACUUM")
    conn.close()

    print("=== Done! ===")
    print(f"  Output file      : {os.path.abspath(out_path)}")
    print(f"  Center / Radius  : ({center_str}) / {radius_km:.1f} km")
    print(f"  Walkable ways    : {len(local_ways):,}")
    print(f"  Intersections    : {len(intersection_nodes):,}")
    print(f"  Segments         : {len(segments):,}")
    print(f"  Neighbour edges  : {len(neighbour_pairs):,}")
    print(f"  Total walkable   : {total_km:.2f} km")


def parse_center(val: str) -> tuple[float, float]:
    parts = val.split(",")
    if len(parts) != 2:
        raise argparse.ArgumentTypeError("--center must be LAT,LON (e.g. 39.9255,32.8662)")
    try:
        return float(parts[0].strip()), float(parts[1].strip())
    except ValueError as exc:
        raise argparse.ArgumentTypeError("Invalid numbers in --center LAT,LON") from exc


def parse_bbox(val: str) -> tuple[float, float, float, float]:
    parts = [p.strip() for p in val.split(",")]
    if len(parts) != 4:
        raise argparse.ArgumentTypeError("--bbox must be MIN_LAT,MIN_LON,MAX_LAT,MAX_LON")
    try:
        return float(parts[0]), float(parts[1]), float(parts[2]), float(parts[3])
    except ValueError as exc:
        raise argparse.ArgumentTypeError("Invalid numbers in --bbox MIN_LAT,MIN_LON,MAX_LAT,MAX_LON") from exc


def main():
    parser = argparse.ArgumentParser(description="Build offline ways.sqlite for WalkingTracker street coverage.")
    parser.add_argument(
        "--pbf",
        default=os.path.join("data", "sources", "region-latest.osm.pbf"),
        help="Path to input .osm.pbf file (default: data/sources/region-latest.osm.pbf)",
    )
    parser.add_argument(
        "--center",
        required=False,
        type=parse_center,
        help="Center coordinates as LAT,LON (e.g. 39.9255,32.8662)",
    )
    parser.add_argument(
        "--bbox",
        required=False,
        type=parse_bbox,
        help="Bounding box as MIN_LAT,MIN_LON,MAX_LAT,MAX_LON (alternative to --center/--radius-km for small extracts)",
    )
    parser.add_argument(
        "--radius-km",
        type=float,
        default=8.0,
        help="Radius around center in kilometres (default: 8)",
    )
    parser.add_argument(
        "--out",
        default="ways.sqlite",
        help="Output SQLite file path (default: ways.sqlite)",
    )
    parser.add_argument(
        "--include-sidewalks",
        action="store_true",
        help="Include footway=sidewalk and footway=crossing (excluded by default because they duplicate roads)",
    )
    args = parser.parse_args()
    if args.bbox:
        min_lat, min_lon, max_lat, max_lon = args.bbox
        lat = (min_lat + max_lat) * 0.5
        lon = (min_lon + max_lon) * 0.5
        radius_km = max(1.0, haversine_m(min_lat, min_lon, max_lat, max_lon) / 2000.0)
    elif args.center:
        lat, lon = args.center
        radius_km = args.radius_km
    else:
        parser.error("Provide either --center LAT,LON or --bbox MIN_LAT,MIN_LON,MAX_LAT,MAX_LON")
    build_ways_database(
        pbf_path=args.pbf,
        center_lat=lat,
        center_lon=lon,
        radius_km=radius_km,
        out_path=args.out,
        include_sidewalks=args.include_sidewalks,
    )


if __name__ == "__main__":
    main()
