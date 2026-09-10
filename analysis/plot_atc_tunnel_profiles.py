#!/usr/bin/env python3
"""Compare SmartSim and ATC hourly flow shapes at three harbour tunnels.

The SmartSim input is streamed because the link-flow CSV can exceed 400 MiB.
For each tunnel, exactly one link per direction is counted at a fixed central
screenline.  Serial tunnel segments must never be summed because that would
count the same vehicle more than once.

The primary figure normalizes every 24-hour curve to 100 percent.  This makes
the temporal-shape comparison meaningful even though SmartSim currently logs
private cars, taxis, and buses while the ATC hourly curve covers all vehicles.
"""

from __future__ import annotations

import argparse
import csv
import math
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, Iterable, Mapping, Sequence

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

MODELED_CLASSES = frozenset({"private_car", "taxi", "bus"})


@dataclass(frozen=True)
class TunnelSpec:
    key: str
    name: str
    station: str
    link_ids: tuple[str, str]


TUNNELS: tuple[TunnelSpec, ...] = (
    TunnelSpec(
        key="cht",
        name="Cross-Harbour Tunnel",
        station="S1022",
        link_ids=("9585349550000f_seg_2", "9585349570000f_seg_1"),
    ),
    TunnelSpec(
        key="ehc",
        name="Eastern Harbour Crossing",
        station="S1025",
        link_ids=("1578117910009f_seg_2", "6818824960001f_seg_2"),
    ),
    TunnelSpec(
        key="whc",
        name="Western Harbour Crossing",
        station="S1026",
        link_ids=("11950571230001f_seg_1", "11950571220001f_seg_2"),
    ),
)


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Plot normalized SmartSim and ATC hourly tunnel-flow profiles."
    )
    parser.add_argument("--sim-input", type=Path, default=DEFAULT_SIM_INPUT)
    parser.add_argument("--atc-dir", type=Path, default=DEFAULT_ATC_DIR)
    parser.add_argument("--output-dir", type=Path, default=DEFAULT_OUTPUT_DIR)
    parser.add_argument("--chunk-size", type=int, default=500_000)
    return parser.parse_args()


def _unresolved_mask(series: pd.Series) -> pd.Series:
    if pd.api.types.is_bool_dtype(series.dtype):
        return series.fillna(False)
    return series.astype(str).str.strip().str.lower().eq("true")


def load_simulation_counts(path: Path, chunk_size: int) -> Dict[str, np.ndarray]:
    link_to_tunnel = {
        link_id: tunnel.key
        for tunnel in TUNNELS
        for link_id in tunnel.link_ids
    }
    expected_links = set(link_to_tunnel)
    seen_links: set[str] = set()
    counts = {tunnel.key: np.zeros(24, dtype=np.float64) for tunnel in TUNNELS}

    usecols = [
        "hour_of_day",
        "link_id",
        "vehicle_class",
        "count",
        "unresolved",
    ]
    for chunk in pd.read_csv(
        path,
        usecols=usecols,
        chunksize=chunk_size,
        low_memory=False,
    ):
        selected = chunk.loc[
            chunk["link_id"].isin(expected_links)
            & (~_unresolved_mask(chunk["unresolved"]))
            & chunk["vehicle_class"].isin(MODELED_CLASSES)
        ].copy()
        if selected.empty:
            continue

        seen_links.update(selected["link_id"].astype(str).unique())
        selected["hour_of_day"] = pd.to_numeric(
            selected["hour_of_day"], errors="coerce"
        )
        selected["count"] = pd.to_numeric(selected["count"], errors="coerce")
        selected = selected.dropna(subset=["hour_of_day", "count"])
        selected = selected.loc[selected["hour_of_day"].between(0, 23)]
        selected["hour_of_day"] = selected["hour_of_day"].astype("int8")
        selected["tunnel"] = selected["link_id"].map(link_to_tunnel)

        grouped = selected.groupby(["tunnel", "hour_of_day"], sort=False)[
            "count"
        ].sum()
        for (tunnel_key, hour), value in grouped.items():
            counts[str(tunnel_key)][int(hour)] += float(value)

    missing = expected_links - seen_links
    if missing:
        raise ValueError(f"Simulation links not found in {path}: {sorted(missing)}")
    for tunnel in TUNNELS:
        if counts[tunnel.key].sum() <= 0:
            raise ValueError(f"No positive simulation flow found for {tunnel.station}")
    return counts


def load_atc_profiles(atc_dir: Path) -> tuple[Dict[str, np.ndarray], Dict[str, float]]:
    profiles: Dict[str, np.ndarray] = {}
    weekday_daily_flows: Dict[str, float] = {}

    for tunnel in TUNNELS:
        path = atc_dir / f"{tunnel.station}.xls"
        workbook = xlrd.open_workbook(path)
        sheet = workbook.sheet_by_index(0)

        # Rows 8:31 contain hours 00.5:23.5. Column L is Mon.-Fri.
        shares = np.asarray(
            [float(sheet.cell_value(row, 11)) for row in range(7, 31)],
            dtype=np.float64,
        )
        if len(shares) != 24 or not np.isclose(shares.sum(), 100.0, atol=0.2):
            raise ValueError(
                f"Unexpected Mon.-Fri. hourly shares in {path}: sum={shares.sum():.4f}"
            )

        # Mon.-Fri. directional average weekday flows are in AN103 and AN115.
        daily_flow = float(sheet.cell_value(102, 39)) + float(
            sheet.cell_value(114, 39)
        )
        if daily_flow <= 0:
            raise ValueError(f"Invalid weekday daily flow in {path}: {daily_flow}")

        # Remove the tiny floating/rounding residual in the published series so
        # the reconstructed 24-hour flow reconciles exactly to the daily base.
        profiles[tunnel.key] = normalize(shares)
        weekday_daily_flows[tunnel.key] = daily_flow

    return profiles, weekday_daily_flows


def normalize(values: np.ndarray) -> np.ndarray:
    total = float(np.sum(values))
    if not math.isfinite(total) or total <= 0:
        raise ValueError(f"Cannot normalize non-positive series: total={total}")
    return np.asarray(values, dtype=np.float64) / total


def profile_metrics(observed: np.ndarray, simulated: np.ndarray) -> tuple[float, float]:
    correlation = float(np.corrcoef(observed, simulated)[0, 1])
    wape = float(np.abs(simulated - observed).sum() / observed.sum() * 100.0)
    return correlation, wape


def combined_profile(
    profiles: Mapping[str, np.ndarray], weights: Mapping[str, float]
) -> np.ndarray:
    combined = sum(profiles[key] * float(weights[key]) for key in profiles)
    return normalize(np.asarray(combined, dtype=np.float64))


def write_profile_csv(
    path: Path,
    atc_profiles: Mapping[str, np.ndarray],
    atc_daily_flows: Mapping[str, float],
    sim_counts: Mapping[str, np.ndarray],
) -> None:
    fieldnames = [
        "panel",
        "station",
        "tunnel",
        "hour_start",
        "atc_weekday_all_vehicle_flow",
        "simulation_three_class_flow",
        "atc_daily_share_percent",
        "simulation_daily_share_percent",
    ]
    with path.open("w", newline="", encoding="utf-8-sig") as handle:
        writer = csv.DictWriter(handle, fieldnames=fieldnames)
        writer.writeheader()

        for tunnel in TUNNELS:
            atc_flow = atc_profiles[tunnel.key] * atc_daily_flows[tunnel.key]
            sim_profile = normalize(sim_counts[tunnel.key])
            for hour in range(24):
                writer.writerow(
                    {
                        "panel": tunnel.key,
                        "station": tunnel.station,
                        "tunnel": tunnel.name,
                        "hour_start": hour,
                        "atc_weekday_all_vehicle_flow": round(float(atc_flow[hour]), 3),
                        "simulation_three_class_flow": int(sim_counts[tunnel.key][hour]),
                        "atc_daily_share_percent": round(
                            float(atc_profiles[tunnel.key][hour] * 100.0), 6
                        ),
                        "simulation_daily_share_percent": round(
                            float(sim_profile[hour] * 100.0), 6
                        ),
                    }
                )

        atc_combined_flow = sum(
            atc_profiles[tunnel.key] * atc_daily_flows[tunnel.key]
            for tunnel in TUNNELS
        )
        sim_combined_flow = sum(sim_counts[tunnel.key] for tunnel in TUNNELS)
        atc_combined_profile = normalize(atc_combined_flow)
        sim_combined_profile = normalize(sim_combined_flow)
        for hour in range(24):
            writer.writerow(
                {
                    "panel": "total",
                    "station": "S1022+S1025+S1026",
                    "tunnel": "Three-tunnel total",
                    "hour_start": hour,
                    "atc_weekday_all_vehicle_flow": round(
                        float(atc_combined_flow[hour]), 3
                    ),
                    "simulation_three_class_flow": int(sim_combined_flow[hour]),
                    "atc_daily_share_percent": round(
                        float(atc_combined_profile[hour] * 100.0), 6
                    ),
                    "simulation_daily_share_percent": round(
                        float(sim_combined_profile[hour] * 100.0), 6
                    ),
                }
            )


def plot_profiles(
    output_png: Path,
    output_pdf: Path,
    atc_profiles: Mapping[str, np.ndarray],
    atc_daily_flows: Mapping[str, float],
    sim_counts: Mapping[str, np.ndarray],
) -> None:
    panels: list[tuple[str, str, np.ndarray, np.ndarray]] = []
    for tunnel in TUNNELS:
        panels.append(
            (
                tunnel.station,
                tunnel.name,
                atc_profiles[tunnel.key],
                normalize(sim_counts[tunnel.key]),
            )
        )

    atc_total = combined_profile(atc_profiles, atc_daily_flows)
    sim_total_counts = sum(sim_counts[tunnel.key] for tunnel in TUNNELS)
    panels.append(
        (
            "S1022 + S1025 + S1026",
            "Three-tunnel total",
            atc_total,
            normalize(sim_total_counts),
        )
    )

    plt.rcParams.update(
        {
            "font.family": "DejaVu Sans",
            "font.size": 10,
            "axes.titlesize": 12,
            "axes.labelsize": 10,
            "xtick.labelsize": 9,
            "ytick.labelsize": 9,
            "legend.fontsize": 10,
        }
    )
    figure, axes = plt.subplots(2, 2, figsize=(13.2, 8.2), sharex=True, sharey=True)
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
            linewidth=2.25,
            marker="o",
            markersize=3.8,
            label="ATC 2024 Mon–Fri",
        )
        axis.plot(
            hours,
            sim * 100.0,
            color=sim_color,
            linewidth=2.1,
            linestyle="--",
            marker="s",
            markersize=3.4,
            label="SmartSim",
        )
        correlation, wape = profile_metrics(atc, sim)
        axis.text(
            0.025,
            0.955,
            f"r = {correlation:.3f}   profile WAPE = {wape:.1f}%",
            transform=axis.transAxes,
            ha="left",
            va="top",
            fontsize=9,
            color="#303030",
            bbox={
                "boxstyle": "round,pad=0.25",
                "facecolor": "white",
                "edgecolor": "#D7D7D7",
                "alpha": 0.88,
            },
        )
        panel_label = chr(ord("a") + index)
        axis.set_title(f"({panel_label}) {name} ({station})", loc="left", pad=10)
        axis.set_xlim(0, 23)
        axis.set_ylim(0, y_max)
        axis.set_xticks(np.arange(0, 24, 3))
        axis.grid(axis="y", color="#D9D9D9", linewidth=0.75, alpha=0.8)
        axis.grid(axis="x", visible=False)
        axis.spines["top"].set_visible(False)
        axis.spines["right"].set_visible(False)
        axis.spines["left"].set_color("#8A8A8A")
        axis.spines["bottom"].set_color("#8A8A8A")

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
        bbox_to_anchor=(0.5, 0.987),
    )
    figure.suptitle(
        "Hourly traffic-flow shape: SmartSim versus Hong Kong ATC",
        fontsize=15,
        fontweight="bold",
        y=1.025,
    )
    figure.text(
        0.5,
        0.012,
        "ATC: combined bounds, all vehicle classes. SmartSim: both directions, "
        "private car + taxi + bus. Each 24-hour curve sums to 100%.",
        ha="center",
        va="bottom",
        fontsize=9,
        color="#4A4A4A",
    )
    figure.tight_layout(rect=(0.02, 0.055, 0.99, 0.94), h_pad=2.0, w_pad=1.6)
    figure.savefig(output_png, dpi=320, bbox_inches="tight", facecolor="white")
    figure.savefig(output_pdf, bbox_inches="tight", facecolor="white")
    plt.close(figure)


def print_summary(
    atc_profiles: Mapping[str, np.ndarray],
    atc_daily_flows: Mapping[str, float],
    sim_counts: Mapping[str, np.ndarray],
) -> None:
    print("station,tunnel,atc_weekday_daily_all_vehicles,sim_daily_three_classes,r,profile_wape")
    for tunnel in TUNNELS:
        atc = atc_profiles[tunnel.key]
        sim = normalize(sim_counts[tunnel.key])
        correlation, wape = profile_metrics(atc, sim)
        print(
            f"{tunnel.station},{tunnel.name},{atc_daily_flows[tunnel.key]:.0f},"
            f"{sim_counts[tunnel.key].sum():.0f},{correlation:.6f},{wape:.6f}"
        )

    atc_total = combined_profile(atc_profiles, atc_daily_flows)
    sim_total_counts = sum(sim_counts[tunnel.key] for tunnel in TUNNELS)
    sim_total = normalize(sim_total_counts)
    correlation, wape = profile_metrics(atc_total, sim_total)
    print(
        f"TOTAL,Three-tunnel total,{sum(atc_daily_flows.values()):.0f},"
        f"{sim_total_counts.sum():.0f},{correlation:.6f},{wape:.6f}"
    )


def main() -> None:
    args = parse_args()
    args.output_dir.mkdir(parents=True, exist_ok=True)

    sim_counts = load_simulation_counts(args.sim_input, args.chunk_size)
    atc_profiles, atc_daily_flows = load_atc_profiles(args.atc_dir)

    csv_path = args.output_dir / "atc_vs_sim_tunnel_hourly_profiles.csv"
    png_path = args.output_dir / "atc_vs_sim_tunnel_hourly_profiles.png"
    pdf_path = args.output_dir / "atc_vs_sim_tunnel_hourly_profiles.pdf"
    write_profile_csv(csv_path, atc_profiles, atc_daily_flows, sim_counts)
    plot_profiles(png_path, pdf_path, atc_profiles, atc_daily_flows, sim_counts)
    print_summary(atc_profiles, atc_daily_flows, sim_counts)
    print(f"Wrote {csv_path}")
    print(f"Wrote {png_path}")
    print(f"Wrote {pdf_path}")


if __name__ == "__main__":
    main()
