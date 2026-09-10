#!/usr/bin/env python3
"""Validate SmartSim hourly link flows at seven Hong Kong ATC main-road sites.

The crosswalk uses official ATC station-line geometry and one fixed SmartSim
screenline per traffic direction.  Serial road segments are never summed.
Where a carriageway is represented by mutually exclusive parallel links at the
same screenline (S5026 southbound), those links are summed exactly once.

Two figures are produced:

1. 24-hour normalized flow shapes for each road and their weighted aggregate.
2. Mon.-Fri. 07:00-23:00 absolute flows for matched vehicle classes:
   private car + taxi + franchised bus (ATC) versus private_car + taxi + bus
   (SmartSim).
"""

from __future__ import annotations

import argparse
import csv
import math
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, Mapping

import matplotlib.pyplot as plt
import numpy as np
import pandas as pd
import xlrd


SCRIPT_DIR = Path(__file__).resolve().parent
DEFAULT_SIM_INPUT = (
    SCRIPT_DIR.parent
    / "CoreModule"
    / "src"
    / "main"
    / "resources"
    / "Output"
    / "0-hourly_link_flow.csv"
)
DEFAULT_ATC_DIR = SCRIPT_DIR / "atc" / "extracted" / "2024" / "2024" / "Current"
DEFAULT_OUTPUT_DIR = SCRIPT_DIR / "atc" / "outputs"
MODELED_CLASSES = ("private_car", "taxi", "bus")
ATC_STATION_LINE_SOURCE = (
    "https://static.data.gov.hk/td/traffic-flow-census/ATC_STATION_LINE.gml"
)


@dataclass(frozen=True)
class DirectionLinks:
    direction: str
    link_ids: tuple[str, ...]
    distance_m: tuple[float, ...]
    note: str


@dataclass(frozen=True)
class RoadSpec:
    station: str
    name: str
    region: str
    section: str
    directions: tuple[DirectionLinks, ...]

    @property
    def key(self) -> str:
        return self.station.lower()

    @property
    def link_ids(self) -> tuple[str, ...]:
        return tuple(
            link_id
            for direction in self.directions
            for link_id in direction.link_ids
        )


ROADS: tuple[RoadSpec, ...] = (
    RoadSpec(
        station="S1002",
        name="Victoria Park Road",
        region="Hong Kong Island",
        section="Gloucester Road to Island Eastern Corridor",
        directions=(
            DirectionLinks(
                "EB",
                ("467657600003f",),
                (0.0,),
                "Named Victoria Park Road; excludes elevated Island Eastern Corridor and CWB.",
            ),
            DirectionLinks(
                "WB",
                ("4866090030003f",),
                (0.183,),
                "Named Victoria Park Road; closest direction-compatible mainline.",
            ),
        ),
    ),
    RoadSpec(
        station="S3002",
        name="Lung Cheung Road",
        region="Kowloon",
        section="Nam Cheong Street to Lion Rock Tunnel Road",
        directions=(
            DirectionLinks(
                "EB",
                ("9369199260007f",),
                (0.0,),
                "Named Lung Cheung Road; intersects the official station line.",
            ),
            DirectionLinks(
                "WB",
                ("2558837020024f_seg_0",),
                (27.771,),
                "Named Lung Cheung Road; current OSM alignment is offset from the official line.",
            ),
        ),
    ),
    RoadSpec(
        station="S3024",
        name="West Kowloon Highway",
        region="Kowloon",
        section="Yau Ma Tei interchange area to Hing Wah Street West",
        directions=(
            DirectionLinks(
                "NB",
                ("2882050650003f",),
                (2.685,),
                "Named West Kowloon Highway; nearby Lin Cheung Road links excluded.",
            ),
            DirectionLinks(
                "SB",
                ("414155710000f",),
                (10.301,),
                "Named West Kowloon Highway mainline.",
            ),
        ),
    ),
    RoadSpec(
        station="S5003",
        name="Fanling Highway",
        region="New Territories North",
        section="So Kwun Po Interchange to Wo Hop Shek Interchange",
        directions=(
            DirectionLinks(
                "NB",
                ("2775094060022f_seg_1",),
                (0.0,),
                "Named Fanling Highway; official line intersects full OSM geometry.",
            ),
            DirectionLinks(
                "SB",
                ("468903080002f_seg_0",),
                (0.0,),
                "Named Fanling Highway; official line intersects full OSM geometry.",
            ),
        ),
    ),
    RoadSpec(
        station="S5012",
        name="Tuen Mun Road",
        region="New Territories West",
        section="Sham Tseng to Tsing Long Highway / Ting Kau Bridge",
        directions=(
            DirectionLinks(
                "EB",
                ("6459993710009f",),
                (0.0,),
                "Named Tuen Mun Road; intersects the official station line.",
            ),
            DirectionLinks(
                "WB",
                ("6459993730011f",),
                (0.0,),
                "Named Tuen Mun Road; intersects the official station line.",
            ),
        ),
    ),
    RoadSpec(
        station="S5013",
        name="Tolo Highway",
        region="New Territories East",
        section="North of Ma Liu Shui Interchange to Yuen Shin Road Interchange",
        directions=(
            DirectionLinks(
                "NB",
                ("2456496020023f_seg_1",),
                (0.0,),
                "Named Tolo Highway; full curved OSM geometry intersects the station line.",
            ),
            DirectionLinks(
                "SB",
                ("12060764450007f",),
                (0.0,),
                "Named Tolo Highway; intersects the official station line.",
            ),
        ),
    ),
    RoadSpec(
        station="S5026",
        name="Tsing Kwai Highway",
        region="New Territories West",
        section="Ching Lai Court to Cho Yiu Chuen",
        directions=(
            DirectionLinks(
                "NB",
                ("414151390035f",),
                (0.0,),
                "Named Tsing Kwai Highway / Kwai Chung Viaduct; ground road excluded.",
            ),
            DirectionLinks(
                "SB",
                ("8892287350005f", "8892287360002f"),
                (0.0, 0.0),
                "Two mutually exclusive same-screenline branches; summed before their merge.",
            ),
        ),
    ),
)


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Plot SmartSim versus ATC hourly profiles at seven main roads."
    )
    parser.add_argument("--sim-input", type=Path, default=DEFAULT_SIM_INPUT)
    parser.add_argument("--atc-dir", type=Path, default=DEFAULT_ATC_DIR)
    parser.add_argument("--output-dir", type=Path, default=DEFAULT_OUTPUT_DIR)
    parser.add_argument("--chunk-size", type=int, default=500_000)
    return parser.parse_args()


def normalize(values: np.ndarray) -> np.ndarray:
    total = float(np.sum(values))
    if not math.isfinite(total) or total <= 0:
        raise ValueError(f"Cannot normalize non-positive series: total={total}")
    return np.asarray(values, dtype=np.float64) / total


def unresolved_mask(series: pd.Series) -> pd.Series:
    if pd.api.types.is_bool_dtype(series.dtype):
        return series.fillna(False)
    return series.astype(str).str.strip().str.lower().eq("true")


def load_simulation_counts(
    path: Path, chunk_size: int
) -> tuple[Dict[str, np.ndarray], Dict[str, Dict[str, np.ndarray]], Dict[str, float]]:
    link_to_station = {
        link_id: road.station
        for road in ROADS
        for link_id in road.link_ids
    }
    expected_links = set(link_to_station)
    seen_links: set[str] = set()
    total_counts = {road.station: np.zeros(24, dtype=np.float64) for road in ROADS}
    class_counts = {
        road.station: {
            vehicle_class: np.zeros(24, dtype=np.float64)
            for vehicle_class in MODELED_CLASSES
        }
        for road in ROADS
    }
    link_daily_counts = {link_id: 0.0 for link_id in expected_links}

    columns = ["hour_of_day", "link_id", "vehicle_class", "count", "unresolved"]
    for chunk in pd.read_csv(
        path,
        usecols=columns,
        chunksize=chunk_size,
        low_memory=False,
    ):
        selected = chunk.loc[
            chunk["link_id"].isin(expected_links)
            & (~unresolved_mask(chunk["unresolved"]))
            & chunk["vehicle_class"].isin(MODELED_CLASSES)
        ].copy()
        if selected.empty:
            continue
        selected["hour_of_day"] = pd.to_numeric(
            selected["hour_of_day"], errors="coerce"
        )
        selected["count"] = pd.to_numeric(selected["count"], errors="coerce")
        selected = selected.dropna(subset=["hour_of_day", "count"])
        selected = selected.loc[selected["hour_of_day"].between(0, 23)]
        selected["hour_of_day"] = selected["hour_of_day"].astype("int8")
        selected["station"] = selected["link_id"].map(link_to_station)
        seen_links.update(selected["link_id"].astype(str).unique())

        grouped = selected.groupby(
            ["station", "vehicle_class", "hour_of_day"], sort=False
        )["count"].sum()
        for (station, vehicle_class, hour), value in grouped.items():
            class_counts[str(station)][str(vehicle_class)][int(hour)] += float(value)
            total_counts[str(station)][int(hour)] += float(value)

        by_link = selected.groupby("link_id", sort=False)["count"].sum()
        for link_id, value in by_link.items():
            link_daily_counts[str(link_id)] += float(value)

    missing = expected_links - seen_links
    if missing:
        raise ValueError(f"Selected simulation links not found: {sorted(missing)}")
    return total_counts, class_counts, link_daily_counts


def load_atc_data(
    atc_dir: Path,
) -> tuple[Dict[str, np.ndarray], Dict[str, float], Dict[str, np.ndarray]]:
    hourly_profiles: Dict[str, np.ndarray] = {}
    weekday_daily_flows: Dict[str, float] = {}
    matched_class_shares: Dict[str, np.ndarray] = {}

    for road in ROADS:
        path = atc_dir / f"{road.station}.xls"
        workbook = xlrd.open_workbook(path)
        main_sheet = workbook.sheet_by_index(0)
        occupancy_sheet = workbook.sheet_by_index(1)

        published_shares = np.asarray(
            [float(main_sheet.cell_value(row, 11)) for row in range(7, 31)],
            dtype=np.float64,
        )
        if len(published_shares) != 24 or not np.isclose(
            published_shares.sum(), 100.0, atol=0.2
        ):
            raise ValueError(
                f"Unexpected hourly shares in {path}: {published_shares.sum():.5f}"
            )
        daily_flow = float(main_sheet.cell_value(102, 39)) + float(
            main_sheet.cell_value(114, 39)
        )
        if daily_flow <= 0:
            raise ValueError(f"Invalid weekday daily flow in {path}: {daily_flow}")

        class_shares = []
        for hour_index in range(16):
            row = 7 + 2 * hour_index
            if str(occupancy_sheet.cell_value(row, 1)).strip() != "Pro":
                raise ValueError(f"Expected Pro row {row + 1} in {path}")
            # Private Car + Taxi + Franchised Bus single-deck + double-deck.
            value = sum(
                float(occupancy_sheet.cell_value(row, column))
                for column in (3, 4, 10, 11)
            )
            class_shares.append(value / 100.0)

        hourly_profiles[road.station] = normalize(published_shares)
        weekday_daily_flows[road.station] = daily_flow
        matched_class_shares[road.station] = np.asarray(
            class_shares, dtype=np.float64
        )

    return hourly_profiles, weekday_daily_flows, matched_class_shares


def shape_metrics(observed: np.ndarray, simulated: np.ndarray) -> tuple[float, float]:
    correlation = float(np.corrcoef(observed, simulated)[0, 1])
    wape = float(np.abs(simulated - observed).sum() / observed.sum() * 100.0)
    return correlation, wape


def absolute_metrics(
    observed: np.ndarray, simulated: np.ndarray
) -> tuple[float, float, float, float]:
    observed_total = float(observed.sum())
    simulated_total = float(simulated.sum())
    ratio = simulated_total / observed_total
    wape = float(np.abs(simulated - observed).sum() / observed_total * 100.0)
    bias = (simulated_total - observed_total) / observed_total * 100.0
    rmse = float(np.sqrt(np.mean(np.square(simulated - observed))))
    return ratio, wape, bias, rmse


def aggregate_series(
    atc_profiles: Mapping[str, np.ndarray],
    atc_daily: Mapping[str, float],
    sim_counts: Mapping[str, np.ndarray],
    matched_shares: Mapping[str, np.ndarray],
) -> tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    atc_all_flow = sum(
        atc_profiles[road.station] * atc_daily[road.station] for road in ROADS
    )
    sim_all_flow = sum(sim_counts[road.station] for road in ROADS)
    atc_matched = sum(
        atc_profiles[road.station][7:23]
        * atc_daily[road.station]
        * matched_shares[road.station]
        for road in ROADS
    )
    sim_matched = sim_all_flow[7:23]
    return (
        normalize(atc_all_flow),
        normalize(sim_all_flow),
        np.asarray(atc_matched),
        np.asarray(sim_matched),
    )


def write_crosswalk_csv(path: Path, link_daily_counts: Mapping[str, float]) -> None:
    fields = [
        "station",
        "road",
        "region",
        "section",
        "direction",
        "link_id",
        "station_line_distance_m",
        "simulation_daily_count",
        "selection_note",
        "station_line_source",
    ]
    with path.open("w", newline="", encoding="utf-8-sig") as handle:
        writer = csv.DictWriter(handle, fieldnames=fields)
        writer.writeheader()
        for road in ROADS:
            for direction in road.directions:
                for link_id, distance in zip(direction.link_ids, direction.distance_m):
                    writer.writerow(
                        {
                            "station": road.station,
                            "road": road.name,
                            "region": road.region,
                            "section": road.section,
                            "direction": direction.direction,
                            "link_id": link_id,
                            "station_line_distance_m": f"{distance:.3f}",
                            "simulation_daily_count": int(link_daily_counts[link_id]),
                            "selection_note": direction.note,
                            "station_line_source": ATC_STATION_LINE_SOURCE,
                        }
                    )


def write_hourly_csv(
    path: Path,
    atc_profiles: Mapping[str, np.ndarray],
    atc_daily: Mapping[str, float],
    matched_shares: Mapping[str, np.ndarray],
    sim_counts: Mapping[str, np.ndarray],
    sim_class_counts: Mapping[str, Mapping[str, np.ndarray]],
) -> None:
    fields = [
        "panel",
        "station",
        "road",
        "hour_start",
        "atc_all_vehicle_flow",
        "simulation_three_class_flow",
        "atc_daily_share_percent",
        "simulation_daily_share_percent",
        "atc_matched_class_share_percent",
        "atc_matched_class_flow",
        "simulation_private_car_flow",
        "simulation_taxi_flow",
        "simulation_bus_flow",
    ]
    with path.open("w", newline="", encoding="utf-8-sig") as handle:
        writer = csv.DictWriter(handle, fieldnames=fields)
        writer.writeheader()
        for road in ROADS:
            station = road.station
            sim_profile = normalize(sim_counts[station])
            for hour in range(24):
                class_share = (
                    float(matched_shares[station][hour - 7])
                    if 7 <= hour < 23
                    else None
                )
                atc_all_flow = atc_profiles[station][hour] * atc_daily[station]
                writer.writerow(
                    {
                        "panel": road.key,
                        "station": station,
                        "road": road.name,
                        "hour_start": hour,
                        "atc_all_vehicle_flow": round(float(atc_all_flow), 3),
                        "simulation_three_class_flow": int(sim_counts[station][hour]),
                        "atc_daily_share_percent": round(
                            float(atc_profiles[station][hour] * 100.0), 6
                        ),
                        "simulation_daily_share_percent": round(
                            float(sim_profile[hour] * 100.0), 6
                        ),
                        "atc_matched_class_share_percent": (
                            round(class_share * 100.0, 4)
                            if class_share is not None
                            else ""
                        ),
                        "atc_matched_class_flow": (
                            round(float(atc_all_flow * class_share), 3)
                            if class_share is not None
                            else ""
                        ),
                        "simulation_private_car_flow": int(
                            sim_class_counts[station]["private_car"][hour]
                        ),
                        "simulation_taxi_flow": int(
                            sim_class_counts[station]["taxi"][hour]
                        ),
                        "simulation_bus_flow": int(
                            sim_class_counts[station]["bus"][hour]
                        ),
                    }
                )

        atc_profile, sim_profile, atc_matched, sim_matched = aggregate_series(
            atc_profiles, atc_daily, sim_counts, matched_shares
        )
        atc_all_flow = sum(
            atc_profiles[road.station] * atc_daily[road.station] for road in ROADS
        )
        sim_all_flow = sum(sim_counts[road.station] for road in ROADS)
        for hour in range(24):
            writer.writerow(
                {
                    "panel": "aggregate",
                    "station": "+".join(road.station for road in ROADS),
                    "road": "Seven-road aggregate",
                    "hour_start": hour,
                    "atc_all_vehicle_flow": round(float(atc_all_flow[hour]), 3),
                    "simulation_three_class_flow": int(sim_all_flow[hour]),
                    "atc_daily_share_percent": round(
                        float(atc_profile[hour] * 100.0), 6
                    ),
                    "simulation_daily_share_percent": round(
                        float(sim_profile[hour] * 100.0), 6
                    ),
                    "atc_matched_class_share_percent": "",
                    "atc_matched_class_flow": (
                        round(float(atc_matched[hour - 7]), 3)
                        if 7 <= hour < 23
                        else ""
                    ),
                    "simulation_private_car_flow": int(
                        sum(
                            sim_class_counts[road.station]["private_car"][hour]
                            for road in ROADS
                        )
                    ),
                    "simulation_taxi_flow": int(
                        sum(
                            sim_class_counts[road.station]["taxi"][hour]
                            for road in ROADS
                        )
                    ),
                    "simulation_bus_flow": int(
                        sum(
                            sim_class_counts[road.station]["bus"][hour]
                            for road in ROADS
                        )
                    ),
                }
            )


def write_metrics_csv(
    path: Path,
    atc_profiles: Mapping[str, np.ndarray],
    atc_daily: Mapping[str, float],
    matched_shares: Mapping[str, np.ndarray],
    sim_counts: Mapping[str, np.ndarray],
) -> None:
    fields = [
        "station",
        "road",
        "atc_weekday_daily_all_vehicles",
        "simulation_daily_three_classes",
        "shape_pearson_r",
        "shape_profile_wape_percent",
        "matched_atc_07_23",
        "matched_simulation_07_23",
        "matched_sim_to_atc_ratio",
        "matched_wape_percent",
        "matched_bias_percent",
        "matched_rmse_veh_per_hour",
    ]
    rows = []
    for road in ROADS:
        station = road.station
        atc_shape = atc_profiles[station]
        sim_shape = normalize(sim_counts[station])
        correlation, profile_wape = shape_metrics(atc_shape, sim_shape)
        atc_matched = (
            atc_shape[7:23] * atc_daily[station] * matched_shares[station]
        )
        sim_matched = sim_counts[station][7:23]
        ratio, wape, bias, rmse = absolute_metrics(atc_matched, sim_matched)
        rows.append(
            {
                "station": station,
                "road": road.name,
                "atc_weekday_daily_all_vehicles": round(atc_daily[station], 3),
                "simulation_daily_three_classes": int(sim_counts[station].sum()),
                "shape_pearson_r": round(correlation, 6),
                "shape_profile_wape_percent": round(profile_wape, 6),
                "matched_atc_07_23": round(float(atc_matched.sum()), 3),
                "matched_simulation_07_23": int(sim_matched.sum()),
                "matched_sim_to_atc_ratio": round(ratio, 6),
                "matched_wape_percent": round(wape, 6),
                "matched_bias_percent": round(bias, 6),
                "matched_rmse_veh_per_hour": round(rmse, 3),
            }
        )

    atc_shape, sim_shape, atc_matched, sim_matched = aggregate_series(
        atc_profiles, atc_daily, sim_counts, matched_shares
    )
    correlation, profile_wape = shape_metrics(atc_shape, sim_shape)
    ratio, wape, bias, rmse = absolute_metrics(atc_matched, sim_matched)
    rows.append(
        {
            "station": "AGGREGATE",
            "road": "Seven-road aggregate",
            "atc_weekday_daily_all_vehicles": round(sum(atc_daily.values()), 3),
            "simulation_daily_three_classes": int(
                sum(sim_counts[road.station].sum() for road in ROADS)
            ),
            "shape_pearson_r": round(correlation, 6),
            "shape_profile_wape_percent": round(profile_wape, 6),
            "matched_atc_07_23": round(float(atc_matched.sum()), 3),
            "matched_simulation_07_23": int(sim_matched.sum()),
            "matched_sim_to_atc_ratio": round(ratio, 6),
            "matched_wape_percent": round(wape, 6),
            "matched_bias_percent": round(bias, 6),
            "matched_rmse_veh_per_hour": round(rmse, 3),
        }
    )

    with path.open("w", newline="", encoding="utf-8-sig") as handle:
        writer = csv.DictWriter(handle, fieldnames=fields)
        writer.writeheader()
        writer.writerows(rows)


def _style_axis(axis: plt.Axes) -> None:
    axis.grid(axis="y", color="#D9D9D9", linewidth=0.75, alpha=0.8)
    axis.grid(axis="x", visible=False)
    axis.spines["top"].set_visible(False)
    axis.spines["right"].set_visible(False)
    axis.spines["left"].set_color("#8A8A8A")
    axis.spines["bottom"].set_color("#8A8A8A")


def plot_shape_profiles(
    png_path: Path,
    pdf_path: Path,
    atc_profiles: Mapping[str, np.ndarray],
    atc_daily: Mapping[str, float],
    matched_shares: Mapping[str, np.ndarray],
    sim_counts: Mapping[str, np.ndarray],
) -> None:
    panels: list[tuple[str, str, np.ndarray, np.ndarray]] = []
    for road in ROADS:
        panels.append(
            (
                road.station,
                road.name,
                atc_profiles[road.station],
                normalize(sim_counts[road.station]),
            )
        )
    atc_aggregate, sim_aggregate, _, _ = aggregate_series(
        atc_profiles, atc_daily, sim_counts, matched_shares
    )
    panels.append(("7 sites", "Selected-road aggregate", atc_aggregate, sim_aggregate))

    plt.rcParams.update(
        {
            "font.family": "DejaVu Sans",
            "font.size": 9.5,
            "axes.titlesize": 11,
            "axes.labelsize": 9.5,
            "xtick.labelsize": 8.5,
            "ytick.labelsize": 8.5,
            "legend.fontsize": 9.5,
        }
    )
    figure, axes = plt.subplots(2, 4, figsize=(16.0, 8.7), sharex=True, sharey=True)
    hours = np.arange(24)
    atc_color = "#1769AA"
    sim_color = "#D55E00"
    global_max = max(
        float(max(np.max(atc), np.max(sim))) for _, _, atc, sim in panels
    ) * 100.0
    y_max = math.ceil((global_max + 0.35) * 2.0) / 2.0

    for index, (axis, (station, name, atc, sim)) in enumerate(
        zip(axes.flat, panels)
    ):
        axis.plot(
            hours,
            atc * 100.0,
            color=atc_color,
            linewidth=2.0,
            marker="o",
            markersize=3.0,
            label="ATC 2024 Mon–Fri",
        )
        axis.plot(
            hours,
            sim * 100.0,
            color=sim_color,
            linewidth=1.9,
            linestyle="--",
            marker="s",
            markersize=2.8,
            label="SmartSim",
        )
        correlation, wape = shape_metrics(atc, sim)
        axis.text(
            0.025,
            0.955,
            f"r={correlation:.3f}  WAPE={wape:.1f}%",
            transform=axis.transAxes,
            ha="left",
            va="top",
            fontsize=8.2,
            color="#303030",
            bbox={
                "boxstyle": "round,pad=0.22",
                "facecolor": "white",
                "edgecolor": "#D7D7D7",
                "alpha": 0.88,
            },
        )
        label = chr(ord("a") + index)
        axis.set_title(f"({label}) {name} ({station})", loc="left", pad=8)
        axis.set_xlim(0, 23)
        axis.set_ylim(0, y_max)
        axis.set_xticks(np.arange(0, 24, 3))
        _style_axis(axis)

    for axis in axes[:, 0]:
        axis.set_ylabel("Share of daily flow (%)")
    for axis in axes[1, :]:
        axis.set_xlabel("Hour starting")

    handles, labels = axes[0, 0].get_legend_handles_labels()
    figure.legend(
        handles,
        labels,
        loc="upper center",
        ncol=2,
        frameon=False,
        bbox_to_anchor=(0.5, 0.985),
    )
    figure.suptitle(
        "Hourly flow shapes at seven Hong Kong ATC main-road stations",
        fontsize=15,
        fontweight="bold",
        y=1.018,
    )
    figure.text(
        0.5,
        0.012,
        "ATC: combined bounds, all vehicle classes. SmartSim: selected screenline "
        "links, private car + taxi + bus. Each 24-hour series sums to 100%.",
        ha="center",
        va="bottom",
        fontsize=8.8,
        color="#4A4A4A",
    )
    figure.tight_layout(rect=(0.018, 0.055, 0.995, 0.935), h_pad=2.0, w_pad=1.2)
    figure.savefig(png_path, dpi=320, bbox_inches="tight", facecolor="white")
    figure.savefig(pdf_path, bbox_inches="tight", facecolor="white")
    plt.close(figure)


def plot_matched_flows(
    png_path: Path,
    pdf_path: Path,
    atc_profiles: Mapping[str, np.ndarray],
    atc_daily: Mapping[str, float],
    matched_shares: Mapping[str, np.ndarray],
    sim_counts: Mapping[str, np.ndarray],
) -> None:
    panels: list[tuple[str, str, np.ndarray, np.ndarray]] = []
    for road in ROADS:
        station = road.station
        atc = (
            atc_profiles[station][7:23]
            * atc_daily[station]
            * matched_shares[station]
        )
        sim = sim_counts[station][7:23]
        panels.append((station, road.name, atc, sim))
    _, _, atc_aggregate, sim_aggregate = aggregate_series(
        atc_profiles, atc_daily, sim_counts, matched_shares
    )
    panels.append(
        ("7 sites", "Selected-road aggregate", atc_aggregate, sim_aggregate)
    )

    plt.rcParams.update(
        {
            "font.family": "DejaVu Sans",
            "font.size": 9.5,
            "axes.titlesize": 11,
            "axes.labelsize": 9.5,
            "xtick.labelsize": 8.5,
            "ytick.labelsize": 8.5,
            "legend.fontsize": 9.5,
        }
    )
    figure, axes = plt.subplots(2, 4, figsize=(16.0, 8.7), sharex=True)
    hours = np.arange(7, 23)
    atc_color = "#1769AA"
    sim_color = "#D55E00"

    for index, (axis, (station, name, atc, sim)) in enumerate(
        zip(axes.flat, panels)
    ):
        axis.plot(
            hours,
            atc,
            color=atc_color,
            linewidth=2.0,
            marker="o",
            markersize=3.0,
            label="ATC matched classes",
        )
        axis.plot(
            hours,
            sim,
            color=sim_color,
            linewidth=1.9,
            linestyle="--",
            marker="s",
            markersize=2.8,
            label="SmartSim",
        )
        ratio, wape, _, _ = absolute_metrics(atc, sim)
        axis.text(
            0.025,
            0.955,
            f"Sim/ATC={ratio:.2f}  WAPE={wape:.1f}%",
            transform=axis.transAxes,
            ha="left",
            va="top",
            fontsize=8.2,
            color="#303030",
            bbox={
                "boxstyle": "round,pad=0.22",
                "facecolor": "white",
                "edgecolor": "#D7D7D7",
                "alpha": 0.88,
            },
        )
        label = chr(ord("a") + index)
        axis.set_title(f"({label}) {name} ({station})", loc="left", pad=8)
        axis.set_xlim(7, 22)
        axis.set_ylim(bottom=0)
        axis.set_xticks([7, 10, 13, 16, 19, 22])
        axis.ticklabel_format(axis="y", style="plain")
        _style_axis(axis)

    for axis in axes[:, 0]:
        axis.set_ylabel("Matched-class flow (veh/h)")
    for axis in axes[1, :]:
        axis.set_xlabel("Hour starting")

    handles, labels = axes[0, 0].get_legend_handles_labels()
    figure.legend(
        handles,
        labels,
        loc="upper center",
        ncol=2,
        frameon=False,
        bbox_to_anchor=(0.5, 0.985),
    )
    figure.suptitle(
        "Matched-class hourly flows at seven Hong Kong ATC main-road stations",
        fontsize=15,
        fontweight="bold",
        y=1.018,
    )
    figure.text(
        0.5,
        0.012,
        "Monday–Friday, 07:00–23:00, combined bounds. ATC matched classes: "
        "private car + taxi + franchised bus SD/DD; SmartSim: private_car + taxi + bus.",
        ha="center",
        va="bottom",
        fontsize=8.8,
        color="#4A4A4A",
    )
    figure.tight_layout(rect=(0.018, 0.055, 0.995, 0.935), h_pad=2.0, w_pad=1.2)
    figure.savefig(png_path, dpi=320, bbox_inches="tight", facecolor="white")
    figure.savefig(pdf_path, bbox_inches="tight", facecolor="white")
    plt.close(figure)


def print_summary(metrics_path: Path) -> None:
    frame = pd.read_csv(metrics_path)
    columns = [
        "station",
        "road",
        "shape_pearson_r",
        "shape_profile_wape_percent",
        "matched_sim_to_atc_ratio",
        "matched_wape_percent",
    ]
    print(frame[columns].to_csv(index=False).strip())


def main() -> None:
    args = parse_args()
    args.output_dir.mkdir(parents=True, exist_ok=True)

    sim_counts, sim_class_counts, link_daily_counts = load_simulation_counts(
        args.sim_input, args.chunk_size
    )
    atc_profiles, atc_daily, matched_shares = load_atc_data(args.atc_dir)

    crosswalk_path = args.output_dir / "atc_main_road_link_crosswalk.csv"
    hourly_path = args.output_dir / "atc_vs_sim_main_road_hourly_data.csv"
    metrics_path = args.output_dir / "atc_vs_sim_main_road_metrics.csv"
    shape_png = args.output_dir / "atc_vs_sim_main_road_hourly_profiles.png"
    shape_pdf = args.output_dir / "atc_vs_sim_main_road_hourly_profiles.pdf"
    matched_png = args.output_dir / "atc_vs_sim_main_road_matched_flows.png"
    matched_pdf = args.output_dir / "atc_vs_sim_main_road_matched_flows.pdf"

    write_crosswalk_csv(crosswalk_path, link_daily_counts)
    write_hourly_csv(
        hourly_path,
        atc_profiles,
        atc_daily,
        matched_shares,
        sim_counts,
        sim_class_counts,
    )
    write_metrics_csv(
        metrics_path, atc_profiles, atc_daily, matched_shares, sim_counts
    )
    plot_shape_profiles(
        shape_png,
        shape_pdf,
        atc_profiles,
        atc_daily,
        matched_shares,
        sim_counts,
    )
    plot_matched_flows(
        matched_png,
        matched_pdf,
        atc_profiles,
        atc_daily,
        matched_shares,
        sim_counts,
    )
    print_summary(metrics_path)
    for path in (
        crosswalk_path,
        hourly_path,
        metrics_path,
        shape_png,
        shape_pdf,
        matched_png,
        matched_pdf,
    ):
        print(f"Wrote {path}")


if __name__ == "__main__":
    main()
