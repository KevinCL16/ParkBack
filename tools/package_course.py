"""Package the final course project and optionally write a clean publication snapshot."""

import argparse
from hashlib import sha256
import json
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED


ROOT = Path(__file__).resolve().parents[1]
FINAL = Path("output/ParkBack-Final")
SAFE = {".md", ".kt", ".java", ".xml", ".json", ".txt", ".py", ".csv", ".tsv", ".png"}


def files():
    for name in (".gitignore", "README.md", "pytest.ini", "android/build.gradle.kts",
                 "android/settings.gradle.kts", "android/gradle.properties", "android/gradlew",
                 "android/gradlew.bat", "android/app/build.gradle.kts",
                 "android/gradle/wrapper/gradle-wrapper.properties", "android/gradle/wrapper/gradle-wrapper.jar",
                 "tools/build_course_materials.py", "tools/package_course.py"):
        yield Path(name)
    for tree in ("android/app/src", "analysis", "docs", "results"):
        for p in sorted((ROOT/tree).rglob("*")):
            name = p.relative_to(ROOT)
            if not p.is_file() or "__pycache__" in name.parts:
                continue
            if name.as_posix() == "analysis/fixtures/synthetic_l.zip":
                yield name
            elif p.suffix.lower() in SAFE and p.name not in {"gps.csv", "sensors.csv"}:
                yield name
    for name in ("ParkBack-1.0.0.apk", "ParkBack_Final_Report.pdf", "ParkBack_Final_Report.docx",
                 "ParkBack_Final_Presentation.pptx", "START_HERE.md"):
        yield FINAL/name


def build(snapshot=None):
    target = ROOT/"output/ParkBack_Final_Submission_1.0.0.zip"
    digests = {}
    with ZipFile(target.with_suffix(".tmp"), "w", ZIP_DEFLATED, compresslevel=6) as archive:
        for name in files():
            raw = (ROOT/name).read_bytes()
            if name.name == "summary.json" and "results" in name.parts:
                summary = json.loads(raw)
                if isinstance(summary.get("input"), str):
                    summary["input"] = summary["input"].replace("\\", "/").rsplit("/", 1)[-1]
                    raw = (json.dumps(summary, indent=2, ensure_ascii=False)+"\n").encode()
            arcname = "ParkBack/" + name.as_posix()
            assert arcname not in digests
            digests[arcname] = sha256(raw).hexdigest()
            archive.writestr(arcname, raw)
            if snapshot:
                out = snapshot/name
                out.parent.mkdir(parents=True, exist_ok=True)
                out.write_bytes(raw)
    with ZipFile(target.with_suffix(".tmp")) as arc:
        assert arc.testzip() is None
        assert all(sha256(arc.read(n)).hexdigest() == digest for n,digest in digests.items())
        assert [n for n in arc.namelist() if n.endswith(".zip")] == ["ParkBack/analysis/fixtures/synthetic_l.zip"]
    target.with_suffix(".tmp").replace(target)
    print(f"{len(digests)} files verified in {target.name}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--snapshot", type=Path)
    args = parser.parse_args()
    if args.snapshot and args.snapshot.exists():
        parser.error("Use a new snapshot directory to preserve prior files.")
    build(args.snapshot)
