"""Validate T31/T32 and XML test reports before generating a release evidence index."""

import argparse
import hashlib
import json
from pathlib import Path
import xml.etree.ElementTree as ET

from staging_smoke import expect


def build_index(staging_path, recovery_path, reports_dir):
    staging = json.loads(staging_path.read_text(encoding="utf-8"))
    recovery = json.loads(recovery_path.read_text(encoding="utf-8"))
    expect(staging["state"] == "passed" and staging["cleanup"] == "passed", "T31 did not pass")
    expect(recovery["state"] == "passed" and recovery["cleanup"] == "passed", "T32 did not pass")
    candidate = recovery["images"]["candidate"]
    expect(staging["revision"] == candidate["revision"] and staging["image_id"] == candidate["image_id"],
           "T31 and T32 tested different candidates")
    totals = {}
    files = [staging_path, recovery_path]
    for suite_name, minimum in (("surefire", 78), ("failsafe", 71)):
        reports = sorted(reports_dir.glob(f"**/{suite_name}-reports/TEST-*.xml"))
        expect(bool(reports), f"Missing {suite_name} XML reports")
        counters = {name: 0 for name in ("tests", "failures", "errors", "skipped")}
        for report_path in reports:
            root = ET.parse(report_path).getroot()
            for name in counters:
                counters[name] += int(root.attrib.get(name, 0))
        expect(counters["tests"] >= minimum and not any(counters[name] for name in ("failures", "errors", "skipped")),
               f"{suite_name} test gate failed: {counters}")
        totals[suite_name] = counters
        files.extend(reports)
    return {"status": "passed", "candidate": candidate, "tests": totals,
            "decision": "GO for isolated Phase 2 demo; production capacity remains unqualified",
            "known_limitations": ["T25 uniform successful RPS regression 33.7%; cause not isolated",
                                  "T25 measures 72e0edd, not this release candidate",
                                  "Rollback proven only for compatible V3; older schema needs matched backup"],
            "files": [{"path": path.relative_to(path.parent.parent).as_posix(),
                       "sha256": hashlib.sha256(path.read_bytes()).hexdigest()} for path in files]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--staging", type=Path, required=True)
    parser.add_argument("--recovery", type=Path, required=True)
    parser.add_argument("--reports", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    index = build_index(args.staging, args.recovery, args.reports)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(index, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"status": index["status"], "tests": index["tests"]}))


if __name__ == "__main__":
    main()
