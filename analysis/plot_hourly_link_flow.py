#!/usr/bin/env python3
"""Render comparable hourly directed-link flow maps from SmartSim output.

The input is streamed in chunks so the 400+ MiB validation CSV does not need
to be loaded into memory at once.  Only resolved links are plotted.  Counts
remain vehicle-link crossings per hour; they are not divided by link length.
"""

from __future__ import annotations

import argparse
import csv
import json
import math
from pathlib import Path
from typing import Dict, Iterable, Mapping, Sequence, Tuple

import numpy as np
import pandas as pd
from PIL import Image, ImageDraw, ImageFont


SCRIPT_DIR = Path(__file__).resolve().parent
DEFAULT_INPUT = (
    SCRIPT_DIR.parent
    / "CoreModule"
    / "src"
    / "main"
    / "resources"
    / "Output"
    / "0-hourly_link_flow.csv"
)
DEFAULT_OUTPUT_DIR = DEFAULT_INPUT.parent / "validation_plots"
DEFAULT_BASEMAP = SCRIPT_DIR / "basemaps" / "hksar_land_1to200k.geojson"

Geometry = Tuple[float, float, float, float]
Point = Tuple[float, float]
BasemapPolygon = Sequence[Sequence[Point]]


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Plot SmartSim hourly directed-link flow as comparable maps."
    )
    parser.add_argument("--input", type=Path, default=DEFAULT_INPUT)
    parser.add_argument("--output-dir", type=Path, default=DEFAULT_OUTPUT_DIR)
    parser.add_argument(
        "--hours",
        type=int,
        nargs="+",
        default=[3, 9, 14, 19],
        help="Hour starts to plot (default: 3 9 14 19).",
    )
    parser.add_argument(
        "--vehicle-class",
        choices=["all", "private_car", "taxi", "bus"],
        default="all",
    )
    parser.add_argument(
        "--cap",
        type=float,
        default=3000.0,
        help="Shared upper color cap in crossings/hour (default: 3000).",
    )
    parser.add_argument(
        "--chunk-size", type=int, default=400_000, help="CSV rows per read chunk."
    )
    parser.add_argument(
        "--basemap",
        type=Path,
        default=DEFAULT_BASEMAP,
        help="GeoJSON polygon basemap in WGS84 coordinates.",
    )
    parser.add_argument(
        "--no-basemap",
        action="store_true",
        help="Render without the geographic polygon basemap.",
    )
    return parser.parse_args()


def load_font(size: int, bold: bool = False) -> ImageFont.ImageFont:
    candidates = [
        Path("C:/Windows/Fonts/arialbd.ttf" if bold else "C:/Windows/Fonts/arial.ttf"),
        Path("C:/Windows/Fonts/segoeuib.ttf" if bold else "C:/Windows/Fonts/segoeui.ttf"),
    ]
    for candidate in candidates:
        if candidate.exists():
            return ImageFont.truetype(str(candidate), size=size)
    return ImageFont.load_default()


def _is_unresolved(series: pd.Series) -> pd.Series:
    if pd.api.types.is_bool_dtype(series.dtype):
        return series.fillna(False)
    return series.astype(str).str.strip().str.lower().eq("true")


def load_selected_flows(
    path: Path,
    hours: Sequence[int],
    vehicle_class: str,
    chunk_size: int,
) -> Tuple[Dict[str, Geometry], Dict[int, Dict[str, int]], int]:
    columns = [
        "hour_of_day",
        "link_id",
        "from_x",
        "from_y",
        "to_x",
        "to_y",
        "vehicle_class",
        "count",
        "unresolved",
    ]
    selected_hours = set(hours)
    geometries: Dict[str, Geometry] = {}
    counts: Dict[int, Dict[str, int]] = {hour: {} for hour in hours}
    excluded_unresolved = 0

    for chunk in pd.read_csv(
        path,
        usecols=columns,
        chunksize=chunk_size,
        low_memory=False,
    ):
        chunk["hour_of_day"] = pd.to_numeric(
            chunk["hour_of_day"], errors="coerce"
        ).fillna(-1).astype("int16")
        chunk["count"] = pd.to_numeric(chunk["count"], errors="coerce").fillna(0)

        unresolved = _is_unresolved(chunk["unresolved"])
        excluded_unresolved += int(chunk.loc[unresolved, "count"].sum())
        selected = chunk.loc[
            (~unresolved) & chunk["hour_of_day"].isin(selected_hours)
        ].copy()
        if vehicle_class != "all":
            selected = selected.loc[selected["vehicle_class"].eq(vehicle_class)]
        if selected.empty:
            continue

        for column in ("from_x", "from_y", "to_x", "to_y"):
            selected[column] = pd.to_numeric(selected[column], errors="coerce")
        selected = selected.dropna(
            subset=["link_id", "from_x", "from_y", "to_x", "to_y"]
        )

        metadata = selected.drop_duplicates("link_id")
        for row in metadata.itertuples(index=False):
            link_id = str(row.link_id)
            geometries.setdefault(
                link_id,
                (float(row.from_x), float(row.from_y), float(row.to_x), float(row.to_y)),
            )

        grouped = selected.groupby(["hour_of_day", "link_id"], sort=False)[
            "count"
        ].sum()
        for (hour, link_id), value in grouped.items():
            hour_counts = counts[int(hour)]
            key = str(link_id)
            hour_counts[key] = hour_counts.get(key, 0) + int(value)

    return geometries, counts, excluded_unresolved


def load_polygon_basemap(path: Path) -> list[BasemapPolygon]:
    with path.open(encoding="utf-8-sig") as handle:
        document = json.load(handle)
    if document.get("type") != "FeatureCollection":
        raise ValueError(f"Expected a GeoJSON FeatureCollection: {path}")

    polygons: list[BasemapPolygon] = []
    for feature in document.get("features", []):
        geometry = feature.get("geometry") or {}
        geometry_type = geometry.get("type")
        coordinates = geometry.get("coordinates") or []
        if geometry_type == "Polygon":
            candidates = [coordinates]
        elif geometry_type == "MultiPolygon":
            candidates = coordinates
        else:
            continue
        for candidate in candidates:
            rings = []
            for ring in candidate:
                points = [
                    (float(point[0]), float(point[1]))
                    for point in ring
                    if len(point) >= 2
                    and math.isfinite(float(point[0]))
                    and math.isfinite(float(point[1]))
                ]
                if len(points) >= 3:
                    rings.append(points)
            if rings:
                polygons.append(rings)
    if not polygons:
        raise ValueError(f"No polygon geometry found in basemap: {path}")
    return polygons


def project_geometry(
    geometries: Mapping[str, Geometry],
    basemap_polygons: Sequence[BasemapPolygon],
    width: int,
    height: int,
    padding: int,
) -> Tuple[
    Dict[str, Tuple[int, int, int, int]],
    list[list[list[Tuple[int, int]]]],
    Tuple[float, float, float, float],
]:
    values = np.asarray(list(geometries.values()), dtype=float)
    lon_min = float(np.min(values[:, [0, 2]]))
    lon_max = float(np.max(values[:, [0, 2]]))
    lat_min = float(np.min(values[:, [1, 3]]))
    lat_max = float(np.max(values[:, [1, 3]]))
    for polygon in basemap_polygons:
        for ring in polygon:
            lon_min = min(lon_min, min(point[0] for point in ring))
            lon_max = max(lon_max, max(point[0] for point in ring))
            lat_min = min(lat_min, min(point[1] for point in ring))
            lat_max = max(lat_max, max(point[1] for point in ring))

    mean_lat = math.radians((lat_min + lat_max) / 2.0)
    x_min = lon_min * math.cos(mean_lat)
    x_max = lon_max * math.cos(mean_lat)
    y_min, y_max = lat_min, lat_max
    scale = min(
        (width - 2 * padding) / (x_max - x_min),
        (height - 2 * padding) / (y_max - y_min),
    )
    draw_width = (x_max - x_min) * scale
    draw_height = (y_max - y_min) * scale
    x_offset = (width - draw_width) / 2.0
    y_offset = (height - draw_height) / 2.0

    def point(lon: float, lat: float) -> Tuple[int, int]:
        x = x_offset + (lon * math.cos(mean_lat) - x_min) * scale
        y = height - (y_offset + (lat - y_min) * scale)
        return int(round(x)), int(round(y))

    projected = {}
    for link_id, (from_x, from_y, to_x, to_y) in geometries.items():
        x1, y1 = point(from_x, from_y)
        x2, y2 = point(to_x, to_y)
        projected[link_id] = (x1, y1, x2, y2)

    projected_basemap = []
    for polygon in basemap_polygons:
        projected_basemap.append(
            [[point(lon, lat) for lon, lat in ring] for ring in polygon]
        )
    return projected, projected_basemap, (lon_min, lat_min, lon_max, lat_max)


COLOR_STOPS = (
    (68, 1, 84),
    (59, 82, 139),
    (33, 145, 140),
    (94, 201, 98),
    (253, 231, 37),
)


def color_at(value: float) -> Tuple[int, int, int]:
    value = min(1.0, max(0.0, value))
    scaled = value * (len(COLOR_STOPS) - 1)
    index = min(int(scaled), len(COLOR_STOPS) - 2)
    fraction = scaled - index
    left, right = COLOR_STOPS[index], COLOR_STOPS[index + 1]
    return tuple(
        int(round(left[channel] + (right[channel] - left[channel]) * fraction))
        for channel in range(3)
    )


def normalise(count: float, cap: float) -> float:
    if count <= 0:
        return 0.0
    return min(1.0, math.log1p(count) / math.log1p(cap))


def draw_map_panel(
    projected: Mapping[str, Tuple[int, int, int, int]],
    projected_basemap: Sequence[Sequence[Sequence[Tuple[int, int]]]],
    counts: Mapping[str, int],
    cap: float,
    width: int,
    height: int,
) -> Image.Image:
    water_fill = "#eef3f5"
    land_fill = "#dfe5dd"
    coast_line = "#aebbb5"
    image = Image.new("RGB", (width, height), water_fill)
    draw = ImageDraw.Draw(image)

    for polygon in projected_basemap:
        if not polygon:
            continue
        draw.polygon(polygon[0], fill=land_fill)
        for hole in polygon[1:]:
            draw.polygon(hole, fill=water_fill)
    for polygon in projected_basemap:
        for ring in polygon:
            draw.line(ring, fill=coast_line, width=1, joint="curve")

    for line in projected.values():
        draw.line(line, fill="#c6ceca", width=1)

    for link_id, count in sorted(counts.items(), key=lambda item: item[1]):
        line = projected.get(link_id)
        if line is None or count <= 0:
            continue
        intensity = normalise(count, cap)
        width_px = max(1, min(5, int(round(0.5 + 4.5 * intensity))))
        draw.line(line, fill=color_at(intensity), width=width_px)
    return image


def draw_legend(
    draw: ImageDraw.ImageDraw,
    x: int,
    y: int,
    width: int,
    cap: float,
    font: ImageFont.ImageFont,
    bar_height: int = 18,
) -> None:
    for index in range(width):
        draw.line(
            (x + index, y, x + index, y + bar_height),
            fill=color_at(index / (width - 1)),
        )
    draw.rectangle((x, y, x + width, y + bar_height), outline="#626765", width=1)
    for fraction in (0.0, 0.25, 0.5, 0.75, 1.0):
        tick_x = x + int(round(width * fraction))
        count = math.expm1(math.log1p(cap) * fraction)
        label = f"{int(round(count)):,}"
        draw.line(
            (tick_x, y + bar_height, tick_x, y + bar_height + 6),
            fill="#333735",
            width=1,
        )
        box = draw.textbbox((0, 0), label, font=font)
        text_width = box[2] - box[0]
        draw.text(
            (tick_x - text_width / 2, y + bar_height + 10),
            label,
            fill="#333735",
            font=font,
        )


def save_summary(
    output_path: Path,
    counts: Mapping[int, Mapping[str, int]],
    vehicle_class: str,
    cap: float,
    excluded_unresolved: int,
) -> None:
    with output_path.open("w", newline="", encoding="utf-8") as handle:
        writer = csv.writer(handle)
        writer.writerow(
            [
                "hour_start",
                "hour_end",
                "vehicle_class",
                "resolved_links_with_flow",
                "resolved_vehicle_link_crossings",
                "display_cap_crossings_per_hour",
                "all_hours_unresolved_crossings_excluded",
            ]
        )
        for hour, hour_counts in counts.items():
            writer.writerow(
                [
                    hour,
                    hour + 1,
                    vehicle_class,
                    len(hour_counts),
                    sum(hour_counts.values()),
                    cap,
                    excluded_unresolved,
                ]
            )


def render_group(
    projected: Mapping[str, Tuple[int, int, int, int]],
    projected_basemap: Sequence[Sequence[Sequence[Tuple[int, int]]]],
    counts: Mapping[int, Mapping[str, int]],
    hours: Sequence[int],
    vehicle_class: str,
    cap: float,
    output_path: Path,
) -> None:
    panel_width, panel_height = 860, 570
    columns = 3 if len(hours) > 4 else min(2, len(hours))
    rows = math.ceil(len(hours) / columns)
    margin, gap = 50, 24
    header_height, caption_height, legend_height = 16, 58, 150
    canvas_width = margin * 2 + columns * panel_width + (columns - 1) * gap
    map_content_height = (
        header_height
        + rows * (caption_height + panel_height)
        + (rows - 1) * gap
    )
    canvas_height = map_content_height + legend_height
    canvas = Image.new("RGB", (canvas_width, canvas_height), "#ffffff")
    draw = ImageDraw.Draw(canvas)
    figure_font_size = 26
    panel_font = load_font(figure_font_size, bold=True)
    metric_font = load_font(figure_font_size, bold=True)
    legend_title_font = load_font(figure_font_size, bold=True)
    legend_font = load_font(figure_font_size)

    for index, hour in enumerate(hours):
        row, column = divmod(index, columns)
        x = margin + column * (panel_width + gap)
        y = header_height + row * (caption_height + panel_height + gap)
        total = sum(counts[hour].values())
        draw.text(
            (x, y),
            f"{hour:02d}:00–{hour + 1:02d}:00",
            fill="#171a19",
            font=panel_font,
        )
        total_label = f"{total / 1_000_000:.2f}M vehicle-link crossings"
        total_box = draw.textbbox((0, 0), total_label, font=metric_font)
        draw.text(
            (x + panel_width - (total_box[2] - total_box[0]), y + 4),
            total_label,
            fill="#303532",
            font=metric_font,
        )
        panel = draw_map_panel(
            projected,
            projected_basemap,
            counts[hour],
            cap,
            panel_width,
            panel_height,
        )
        canvas.paste(panel, (x, y + caption_height))

    legend_y = map_content_height + 62
    legend_width = 520
    legend_x = (canvas_width - legend_width) // 2
    draw.text(
        (canvas_width / 2, map_content_height + 27),
        f"Directed-link crossings per hour (log scale; values ≥ {cap:,.0f} share the top color)",
        fill="#333735",
        font=legend_title_font,
        anchor="mm",
    )
    draw_legend(
        draw,
        legend_x,
        legend_y,
        legend_width,
        cap,
        legend_font,
        bar_height=24,
    )
    canvas.save(output_path, format="PNG", optimize=True, dpi=(300, 300))


def render_individuals(
    geometries: Mapping[str, Geometry],
    basemap_polygons: Sequence[BasemapPolygon],
    counts: Mapping[int, Mapping[str, int]],
    hours: Iterable[int],
    vehicle_class: str,
    cap: float,
    output_dir: Path,
) -> None:
    title_font = load_font(28, bold=True)
    metric_font = load_font(18)
    legend_font = load_font(14)
    map_width, map_height = 1190, 830
    projected, projected_basemap, _ = project_geometry(
        geometries, basemap_polygons, map_width, map_height, padding=22
    )
    for hour in hours:
        width = 1280
        canvas = Image.new("RGB", (width, 1030), "#ffffff")
        draw = ImageDraw.Draw(canvas)
        draw.text(
            (45, 27),
            f"Hong Kong directed-link flow | {hour:02d}:00–{hour + 1:02d}:00",
            fill="#171a19",
            font=title_font,
        )
        total = sum(counts[hour].values())
        draw.text(
            (45, 70),
            f"{vehicle_class} | {total:,} resolved vehicle-link crossings",
            fill="#565c59",
            font=metric_font,
        )
        panel = draw_map_panel(
            projected,
            projected_basemap,
            counts[hour],
            cap,
            map_width,
            map_height,
        )
        canvas.paste(panel, (45, 108))
        draw_legend(draw, 845, 955, 340, cap, legend_font)
        canvas.save(
            output_dir / f"link-flow-{vehicle_class}-{hour:02d}.png",
            format="PNG",
            optimize=True,
            dpi=(300, 300),
        )


def main() -> None:
    args = parse_args()
    if not args.input.is_file():
        raise FileNotFoundError(f"Link-flow CSV not found: {args.input}")
    if any(hour < 0 or hour > 23 for hour in args.hours):
        raise ValueError("Hours must be in the range 0..23.")
    if len(args.hours) > 6:
        raise ValueError("The comparison figure supports at most six hours.")
    if args.cap <= 0:
        raise ValueError("--cap must be positive.")

    hours = list(dict.fromkeys(args.hours))
    args.output_dir.mkdir(parents=True, exist_ok=True)
    geometries, counts, excluded_unresolved = load_selected_flows(
        args.input, hours, args.vehicle_class, args.chunk_size
    )
    if not geometries or not any(counts.values()):
        raise RuntimeError("No resolved link-flow records matched the selection.")

    if args.no_basemap:
        basemap_polygons: list[BasemapPolygon] = []
    else:
        if not args.basemap.is_file():
            raise FileNotFoundError(f"Basemap GeoJSON not found: {args.basemap}")
        basemap_polygons = load_polygon_basemap(args.basemap)

    projected, projected_basemap, bbox = project_geometry(
        geometries, basemap_polygons, 860, 570, padding=20
    )
    stem = f"link-flow-timeslices-{args.vehicle_class}"
    render_group(
        projected,
        projected_basemap,
        counts,
        hours,
        args.vehicle_class,
        args.cap,
        args.output_dir / f"{stem}.png",
    )
    render_individuals(
        geometries,
        basemap_polygons,
        counts,
        hours,
        args.vehicle_class,
        args.cap,
        args.output_dir,
    )
    save_summary(
        args.output_dir / f"{stem}-summary.csv",
        counts,
        args.vehicle_class,
        args.cap,
        excluded_unresolved,
    )

    print(f"Wrote {args.output_dir / f'{stem}.png'}")
    if basemap_polygons:
        print(f"Basemap: {args.basemap} ({len(basemap_polygons):,} polygons)")
    print(
        "Extent: "
        f"{bbox[0]:.6f},{bbox[1]:.6f} to {bbox[2]:.6f},{bbox[3]:.6f}"
    )
    print(f"Excluded unresolved crossings across all hours: {excluded_unresolved:,}")


if __name__ == "__main__":
    main()
