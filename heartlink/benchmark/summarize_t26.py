"""Reconcile the T25 HTTP raw bundle and compute the T26 descriptive statistics."""

import argparse
import gzip
import json
import math
from collections import Counter, defaultdict
from pathlib import Path
from statistics import median


MODULE = Path(__file__).resolve().parents[1]
BUNDLE = MODULE / "benchmark/results/t25-final"


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def p95(values):
    return sorted(values)[math.ceil(0.95 * len(values)) - 1]


def spread(values):
    return {key: round(value, 4) for key, value in (
        ("min", min(values)), ("median", median(values)), ("max", max(values))
    )}


def key(row):
    return row["version"], row["run"], row["case"], row["kind"]


def summarize(bundle):
    with gzip.open(bundle / "raw_requests.json.gz", "rt", encoding="utf-8") as file:
        raw = json.load(file)
    groups = defaultdict(list)
    for row in raw:
        groups[key(row)].append((row["status"], row["latency_ms"]))
    raw_count = len(raw)
    del raw

    reference = load(bundle / "summary.json")
    if len(reference) != len(groups) or {key(row) for row in reference} != groups.keys():
        raise ValueError("Raw and T25 summary contain different measurement groups")
    runs = {}
    for row in reference:
        version, run, case, kind = key(row)
        samples = groups[key(row)]
        statuses = Counter(str(status) for status, _ in samples)
        latencies = [latency for _, latency in samples]
        seconds = row["seconds"]
        successful_rps = sum(count for status, count in statuses.items()
                             if 200 <= int(status) < 300) / seconds
        latency_p95 = p95(latencies)
        if (len(samples) != row["requests"] or statuses != row["status_counts"]
                or not math.isclose(successful_rps, row["successful_rps"])
                or not math.isclose(latency_p95, row["p95_ms"])):
            raise ValueError(f"Raw and T25 summary disagree for {key(row)}")

        resources = bundle / f"{version}-{run}-{case}-resources.json"
        runs[key(row)] = {
            "offered_rps": len(samples) / seconds,
            "successful_rps": successful_rps,
            "latency_median_ms": median(latencies),
            "latency_p95_ms": latency_p95,
            "app_cpu_cores": load(resources)["cpu_seconds"] / seconds if resources.exists() else None,
            "status_counts": statuses,
        }

    workloads = []
    for version, case, kind in sorted({(v, c, k) for v, _, c, k in runs}):
        samples = [runs[version, run, case, kind] for run in (1, 2, 3)]
        metrics = {
            name: spread([sample[name] for sample in samples])
            for name in ("offered_rps", "successful_rps", "latency_median_ms", "latency_p95_ms")
        }
        cpu = [sample["app_cpu_cores"] for sample in samples]
        workloads.append({
            "version": version, "case": case, "kind": kind, **metrics,
            "admitted_rps": None,
            "app_cpu_cores": spread(cpu) if all(value is not None for value in cpu) else None,
            "status_counts": dict(sorted(sum((sample["status_counts"] for sample in samples),
                                              Counter()).items())),
        })

    chat = []
    mixed = []
    for version in ("phase1", "phase2"):
        for run in (1, 2, 3):
            path = bundle / f"{version}-{run}-chat.json"
            sample = load(path)
            polls = runs.get((version, run, "idle_chat", "poll"))
            chat.append({
                "version": version, "run": run, "consumers": sample["consumer_count"],
                "idle_rest_polls": sum(polls["status_counts"].values()) if polls else 0,
                "observed_messages": sample["received"], "sent_messages": sample["sent"],
                "sse_handshakes": sample["sse_handshakes"], "errors": sample["errors"],
                "observation_seconds": round(sample["observation_seconds"], 4),
                "post_start_to_observation_p95_ms": round(p95(sample["delays_ms"]), 4),
            })
            mixed_p95 = runs[version, run, "mixed", "chat_read"]["latency_p95_ms"]
            solo_p95 = runs[version, run, "read_only", "chat_read"]["latency_p95_ms"]
            mixed.append({
                "version": version, "run": run, "read_only_p95_ms": round(solo_p95, 4),
                "mixed_p95_ms": round(mixed_p95, 4), "mixed_to_read_only_ratio": round(mixed_p95 / solo_p95, 4),
            })

    audit_key = ("phase1", 1, "uniform", "swipe")
    audit = runs[audit_key]
    audit_seconds = next(row["seconds"] for row in reference if key(row) == audit_key)
    return {
        "raw_records_reconciled": raw_count, "t25_summary_rows_reconciled": len(reference),
        "workloads": workloads, "mixed_chat_by_run": mixed, "idle_chat_by_run": chat,
        "raw_audit_example": {
            "version": "phase1", "run": 1, "case": "uniform", "kind": "swipe",
            "seconds": round(audit_seconds, 6),
            **{name: round(audit[name], 4) for name in ("offered_rps", "successful_rps", "latency_p95_ms")},
            "status_counts": dict(sorted(audit["status_counts"].items())),
        },
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bundle", type=Path, default=BUNDLE)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--output", type=Path)
    mode.add_argument("--check", type=Path)
    args = parser.parse_args()
    result = summarize(args.bundle)
    if args.check:
        if result != load(args.check):
            parser.error(f"Recomputed summary differs from {args.check}")
        print(f"Verified {result['raw_records_reconciled']} raw requests and "
              f"{result['t25_summary_rows_reconciled']} run summaries")
        return
    serialized = json.dumps(result, indent=2) + "\n"
    if args.output:
        args.output.write_text(serialized, encoding="utf-8", newline="\n")
    else:
        print(serialized, end="")


if __name__ == "__main__":
    main()
