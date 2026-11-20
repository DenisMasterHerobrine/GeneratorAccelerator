"""Summarize raw GPU observations; positive deltas always mean Java takes more time."""
from __future__ import annotations

import argparse
import json
import statistics
import sys
from collections import defaultdict
from pathlib import Path


def middle(values):
    """Return the median of a nonempty numeric sample."""
    return statistics.median(values)


def delta_percent(manual, java):
    """Return 100*(Java/manual-1); a positive result is a slowdown in elapsed time."""
    if manual <= 0:
        raise ValueError("manual elapsed time must be positive")
    return 100 * (java / manual - 1)


def stage_name(name):
    """Normalize backend entry spellings while keeping APOINT distinct from final surface."""
    return name.removesuffix("JavaToGpu").lower().replace("corner32pc", "corner32")


def summarize_throughput(reports):
    """Pool independent runs, retain ranges, and identify the largest absolute device regressions."""
    signatures = {(r.get("side"), r.get("queues"), r.get("seed", 1234567), r.get("device")) for r in reports}
    if len(signatures) != 1:
        raise ValueError("cannot combine different side/queues/seed/device configurations")
    wall = defaultdict(list)
    apply = defaultdict(list)
    stages = defaultdict(lambda: defaultdict(list))
    fallbacks = defaultdict(list)
    paired = []
    for report in reports:
        pairs = defaultdict(dict)
        for sample in report["samples"]:
            backend = sample["backend"]
            wall[backend].append(sample["requestNs"] / sample["chunks"] / 1000)
            apply[backend].append(sample["applyNs"] / sample["chunks"] / 1000)
            fallbacks[backend].append(sample.get("surfaceFallbacks", 0))
            pairs[sample["round"]][backend] = sample["requestNs"] / sample["chunks"]
            for name, value in sample["kernelUsPerChunk"].items():
                stages[stage_name(name)][backend].append(value)
        for pair in pairs.values():
            if set(pair) != {"manual", "javatogpu"}:
                raise ValueError("every measured round must contain both backends")
            paired.append(delta_percent(pair["manual"], pair["javatogpu"]))
    a, b = middle(wall["manual"]), middle(wall["javatogpu"])
    regressions = []
    for name, samples in stages.items():
        old, new = middle(samples.get("manual", [0])), middle(samples.get("javatogpu", [0]))
        regressions.append(dict(stage=name, manualUs=old, javaUs=new, extraUs=new-old))
    return dict(manualUs=a, javaUs=b, deltaPercent=delta_percent(a, b),
                manualRangeUs=[min(wall["manual"]), max(wall["manual"])],
                javaRangeUs=[min(wall["javatogpu"]), max(wall["javatogpu"])],
                pairedMedianPercent=middle(paired), pairedRangePercent=[min(paired), max(paired)],
                manualApplyUs=middle(apply["manual"]), javaApplyUs=middle(apply["javatogpu"]),
                surfaceFallbackRanges={key: [min(value), max(value)] for key, value in fallbacks.items()},
                samplesPerBackend=len(wall["manual"]),
                stages=sorted(regressions, key=lambda row: row["extraUs"], reverse=True))


def summarize_preparation(reports):
    """Keep warm binary loading and serial source compilation in separate result groups."""
    rows = defaultdict(lambda: defaultdict(list))
    for report in reports:
        for sample in report["samples"]:
            rows[sample["mode"]][sample["backend"]].append(sample)
    out = {}
    for mode, backends in rows.items():
        row = {}
        for backend, samples in backends.items():
            row[backend] = {field: middle(s[field] for s in samples) for field in
                            ("prepareNs", "driverNs", "tableBytes", "tableUploads", "sourceChars", "sourceBuilds", "binaryLoads")}
        row["deltaPercent"] = delta_percent(row["manual"]["prepareNs"], row["javatogpu"]["prepareNs"])
        out[mode] = row
    return out


def main():
    """Read report directories and write a reproducible Markdown/JSON overview."""
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directories", nargs="+", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    grouped = defaultdict(lambda: defaultdict(list))
    paths = sorted({p.resolve() for directory in args.directories for p in directory.glob("*.json")
                    if p.name.startswith(("throughput-", "prepare-"))})
    if not paths:
        parser.error("no throughput/prepare reports found")
    for path in paths:
        run_summary = path.parent.parent / "summary.json"
        if run_summary.is_file():
            status = json.loads(run_summary.read_text(encoding="utf-8-sig"))
            if status.get("exitCode", 0) != 0 or status.get("status") == "timeout":
                raise ValueError(f"refusing partial results from a failed run: {path.parent}")
        report = json.loads(path.read_text(encoding="utf-8"))
        kind = "throughput" if path.name.startswith("throughput-") else "preparation"
        grouped[(report["scenario"], report["precision"])][kind].append(report)
    summary = {}
    lines = ["# Сравнение manual и JavaToGpu", "",
             "Положительная Δ означает, что JavaToGpu тратит больше времени. Медианы; мкс/чанк.", "",
             "| Сценарий | Точность | manual | JavaToGpu | Δ времени | пар/раундов |",
             "|---|---|---:|---:|---:|---:|"]
    for (scenario, precision), reports in sorted(grouped.items()):
        row = summary[f"{scenario}/{precision}"] = {}
        if "throughput" in reports:
            result = row["throughput"] = summarize_throughput(reports["throughput"])
            lines.append(f"| {scenario} | {precision} | {result['manualUs']:.1f} | {result['javaUs']:.1f} | {result['deltaPercent']:+.1f}% | {result['samplesPerBackend']} |")
        if "preparation" in reports:
            row["preparation"] = summarize_preparation(reports["preparation"])
    lines += ["", "surface включает noise/biomes, CPU apply, biome window и GPU surface; выполнение CPU fallback не включено, его маска должна совпасть между backend. Остальные строки — от запросов до готовых noise/biome результатов; CPU apply записан отдельно.",
              "", "## Подготовка", "", "Медианы в мс. Source serial отключает GA2 binary cache и меняет исходник nonce; внутренние кэши драйвера/ОС не очищаются.", "",
              "| Сценарий | Режим | manual, мс | Java, мс | driver manual/Java, мс | programs manual/Java | tables manual/Java, байт |",
              "|---|---|---:|---:|---:|---:|---:|"]
    for case, row in summary.items():
        for mode, result in row.get("preparation", {}).items():
            a, b = result["manual"], result["javatogpu"]
            count = "binaryLoads" if mode == "binaryWarm" else "sourceBuilds"
            lines.append(f"| {case} | {mode} | {a['prepareNs']/1e6:.1f} | {b['prepareNs']/1e6:.1f} | {a['driverNs']/1e6:.1f}/{b['driverNs']/1e6:.1f} | {a[count]:.0f}/{b[count]:.0f} | {a['tableBytes']:.0f}/{b['tableBytes']:.0f} |")
    lines += ["", "## Время отдельных GPU stages", "", "Суммы kernel durations перекрываются между очередями и не равны wall time. Ниже три наибольшие разницы в мкс/чанк.", ""]
    for case, row in summary.items():
        if "throughput" in row:
            stages = row["throughput"]["stages"][:3]
            lines.append(f"- {case}: " + "; ".join(f"{s['stage']} {s['manualUs']:.2f} → {s['javaUs']:.2f} ({s['extraUs']:+.2f})" for s in stages))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.with_suffix(".json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    args.output.with_suffix(".md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines[:22]))


if __name__ == "__main__":
    main()
