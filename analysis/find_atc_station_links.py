#!/usr/bin/env python3
"""Rank SmartSim links near official Hong Kong ATC station lines.

This is a crosswalk-audit utility.  It streams the hourly link-flow file only
to obtain one geometry record per resolved link, transforms those geometries to
Hong Kong 1980 Grid (EPSG:2326), and ranks direction-compatible links by their
distance to each official ATC station line.
"""

from __future__ import annotations

import argparse
import csv
import math
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, Iterable

import pandas as pd
from pyproj import Transformer
from shapely.geometry import LineString


SCRIPT_DIR = Path(__file__).resolve().parent
DEFAULT_FLOW = (
    SCRIPT_DIR.parent
    / "CoreModule"
    / "src"
    / "main"
    / "resources"
    / "Output"
    / "0-hourly_link_flow.csv"
)
DEFAULT_GML = SCRIPT_DIR / "atc" / "spatial" / "ATC_STATION_LINE.gml"
DEFAULT_OUTPUT = SCRIPT_DIR / "atc" / "outputs" / "atc_station_link_candidates.csv"
DEFAULT_STATIONS = (1001, 1002, 3002, 3024, 5003, 5012, 5013, 5026)


@dataclass(frozen=True)
class StationLine:
    station: int
    direction: str
    feature_id: str
    geometry: LineString


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Rank SmartSim links near ATC lines.")
    parser.add_argument("--flow", type=Path, default=DEFAULT_FLOW)
    parser.add_argument("--gml", type=Path, default=DEFAULT_GML)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--stations", type=int, nargs="+", default=DEFAULT_STATIONS)
    parser.add_argument("--top", type=int, default=20)
    parser.add_argument("--radius-metres", type=float, default=120.0)
    parser.add_argument("--chunk-size", type=int, default=500_000)
    return parser.parse_args()


def load_station_lines(path: Path, stations: Iterable[int]) -> list[StationLine]:
    selected = set(stations)
    namespaces = {
        "gen": "http://www.opengis.net/citygml/generics/2.0",
        "gml": "http://www.opengis.net/gml",
    }
    root = ET.parse(path).getroot()
    lines: list[StationLine] = []
    for obj in root.findall(".//gen:GenericCityObject", namespaces):
        attributes: Dict[str, str] = {}
        for child in list(obj):
            name = child.get("name")
            if not name or not child.tag.endswith("Attribute"):
                continue
            value = child.findtext("gen:value", namespaces=namespaces)
            if value is not None:
                attributes[name] = value
        station = int(attributes.get("ATC_STATION_NO", "-1"))
        if station not in selected:
            continue
        pos_list = obj.findtext(".//gml:posList", namespaces=namespaces)
        if not pos_list:
            raise ValueError(f"Station {station} has no geometry")
        values = [float(value) for value in pos_list.split()]
        points = [(values[i], values[i + 1]) for i in range(0, len(values), 2)]
        lines.append(
            StationLine(
                station=station,
                direction=attributes["DIRECTION"],
                feature_id=attributes["FEATUREID"],
                geometry=LineString(points),
            )
        )
    found = {line.station for line in lines}
    missing = selected - found
    if missing:
        raise ValueError(f"Stations not found in GML: {sorted(missing)}")
    return sorted(lines, key=lambda line: (line.station, line.direction))


def unresolved_mask(series: pd.Series) -> pd.Series:
    if pd.api.types.is_bool_dtype(series.dtype):
        return series.fillna(False)
    return series.astype(str).str.strip().str.lower().eq("true")


def load_unique_link_geometry(path: Path, chunk_size: int) -> dict[str, dict[str, object]]:
    columns = [
        "link_id",
        "from_node_id",
        "to_node_id",
        "origid",
        "from_x",
        "from_y",
        "to_x",
        "to_y",
        "unresolved",
    ]
    links: dict[str, dict[str, object]] = {}
    for chunk in pd.read_csv(
        path,
        usecols=columns,
        chunksize=chunk_size,
        low_memory=False,
    ):
        chunk = chunk.loc[~unresolved_mask(chunk["unresolved"])].copy()
        chunk = chunk.dropna(subset=["link_id", "from_x", "from_y", "to_x", "to_y"])
        if chunk.empty:
            continue
        for column in ("from_x", "from_y", "to_x", "to_y"):
            chunk[column] = pd.to_numeric(chunk[column], errors="coerce")
        chunk = chunk.dropna(subset=["from_x", "from_y", "to_x", "to_y"])
        chunk = chunk.drop_duplicates("link_id")
        for row in chunk.itertuples(index=False):
            link_id = str(row.link_id)
            links.setdefault(
                link_id,
                {
                    "from_node_id": str(row.from_node_id),
                    "to_node_id": str(row.to_node_id),
                    "origid": str(row.origid),
                    "from_lon": float(row.from_x),
                    "from_lat": float(row.from_y),
                    "to_lon": float(row.to_x),
                    "to_lat": float(row.to_y),
                },
            )
    return links


def direction_score(direction: str, dx: float, dy: float) -> float:
    length = math.hypot(dx, dy)
    if length == 0:
        return -1.0
    unit_x, unit_y = dx / length, dy / length
    expected = {
        "EB": (1.0, 0.0),
        "WB": (-1.0, 0.0),
        "NB": (0.0, 1.0),
        "SB": (0.0, -1.0),
    }.get(direction)
    if expected is None:
        return 0.0
    return unit_x * expected[0] + unit_y * expected[1]


def rank_candidates(
    station_lines: Iterable[StationLine],
    links: dict[str, dict[str, object]],
    radius_metres: float,
    top: int,
) -> list[dict[str, object]]:
    transformer = Transformer.from_crs(4326, 2326, always_xy=True)
    projected: dict[str, LineString] = {}
    for link_id, metadata in links.items():
        start = transformer.transform(metadata["from_lon"], metadata["from_lat"])
        end = transformer.transform(metadata["to_lon"], metadata["to_lat"])
        projected[link_id] = LineString([start, end])

    rows: list[dict[str, object]] = []
    for station_line in station_lines:
        candidates: list[dict[str, object]] = []
        for link_id, geometry in projected.items():
            distance = float(geometry.distance(station_line.geometry))
            if distance > radius_metres:
                continue
            coordinates = list(geometry.coords)
            dx = coordinates[-1][0] - coordinates[0][0]
            dy = coordinates[-1][1] - coordinates[0][1]
            score = direction_score(station_line.direction, dx, dy)
            if score < 0.25:
                continue
            metadata = links[link_id]
            candidates.append(
                {
                    "station": station_line.station,
                    "direction": station_line.direction,
                    "feature_id": station_line.feature_id,
                    "rank": 0,
                    "link_id": link_id,
                    "distance_m": round(distance, 3),
                    "intersects_station_line": distance < 0.05,
                    "direction_cosine": round(score, 5),
                    "link_length_m": round(float(geometry.length), 3),
                    **metadata,
                }
            )
        candidates.sort(
            key=lambda row: (
                float(row["distance_m"]),
                -float(row["direction_cosine"]),
                str(row["link_id"]),
            )
        )
        for rank, row in enumerate(candidates[:top], start=1):
            row["rank"] = rank
            rows.append(row)
    return rows


def main() -> None:
    args = parse_args()
    station_lines = load_station_lines(args.gml, args.stations)
    links = load_unique_link_geometry(args.flow, args.chunk_size)
    rows = rank_candidates(
        station_lines,
        links,
        radius_metres=args.radius_metres,
        top=args.top,
    )
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("w", newline="", encoding="utf-8-sig") as handle:
        if not rows:
            raise ValueError("No candidates found")
        writer = csv.DictWriter(handle, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    print(f"Loaded {len(links):,} unique resolved links")
    print(f"Wrote {len(rows):,} candidates to {args.output}")


if __name__ == "__main__":
    main()
