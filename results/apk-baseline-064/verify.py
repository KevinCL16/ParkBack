"""Verify exact archived APK replay parity and the unchanged O1/O2 score."""

import hashlib
import json
from collections import defaultdict
from pathlib import Path
from statistics import median
from zipfile import ZipFile


HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
WORK = ROOT / ".tooling/apk-baseline-064"


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def traces(path):
    points = defaultdict(list)
    for row in path.read_text(encoding="utf-8-sig").splitlines():
        session, time, east, north, length = row.split("\t")
        # Java's %a stores each IEEE-754 value exactly, including signed zero.
        points[session].append((int(time), east, north, length))
    return points


def apk_provenance(version):
    path = ROOT / "output" / f"ParkBack-{version}-debug.apk"
    with ZipFile(path) as apk:
        dex = apk.read("classes3.dex")
    return dict(apk_sha256=sha256(path), dex_entry="classes3.dex", dex_sha256=hashlib.sha256(dex).hexdigest())


def main():
    versions = ("0.6.4", "0.6.9", "jvm")
    paths = {version: WORK / f"exact-{version}.tsv" for version in versions}
    data = {version: traces(path) for version, path in paths.items()}
    old = data["0.6.4"]
    audited = json.loads((ROOT / "results/final-corpus/report.json").read_text(encoding="utf-8"))["recordings"]
    if set(old) != set(audited) or old != data["0.6.9"] or old != data["jvm"]:
        raise ValueError("Archived APK replays differ, or the validated field corpus is incomplete")

    scored = json.loads((HERE / "heading-score/report.json").read_text(encoding="utf-8"))
    original = json.loads((ROOT / "results/heading-067/report.json").read_text(encoding="utf-8"))
    if scored != original:
        raise ValueError("Heading scores differ with the 0.6.4 APK replay as baseline")
    o2 = scored["ce155291"]
    direction = {}
    intervals = {}
    for arm in ("original", "candidate"):
        windows = o2[arm]["windows"]
        direction[arm] = dict(scored_windows=len(windows),
                              median_abs_error_deg=median(abs(row["signed_bearing_error_deg"]) for row in windows))
        intervals[arm] = [(row["start_s"], row["end_s"]) for row in windows]
    if intervals["original"] != intervals["candidate"]:
        raise ValueError("The O2 orientation arms did not score the same GPS windows")

    report = dict(recordings=len(old), points=sum(map(len, old.values())),
                  replay_tsv_sha256={version: sha256(path) for version, path in paths.items()},
                  points_by_session={session: len(points) for session, points in old.items()},
                  apks={version: apk_provenance(version) for version in versions[:2]},
                  converter=dict(version="dex2jar v2.4 / ASM 9.5", archive_sha256=sha256(WORK / "dex-tools-v2.4.zip")),
                  jvm_bytecode_verification="-Xverify:all", score_matches_previous_run=True,
                  o2_scored_gps_fixes=o2["original"]["gps_scored"], o2_20s_direction=direction)
    (HERE / "report.json").write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    print(f"{report['recordings']} recordings and {report['points']} lossless points agree; O1/O2 scores unchanged.")


if __name__ == "__main__":
    main()
