"""Compare frozen and updated navigation, with the exact same PDR positions."""
import json
from pathlib import Path


def read(path):
    trace, updates = [], []
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        tag, *fields = line.split("\t")
        if tag in {"PATH", "POINT", "REFERENCE"}:
            trace.append(line)
        if tag == "NAV":
            time, steps, skipped, progress, remaining, lateral, arrived, status = fields
            updates.append(dict(time_s=int(time) / 1e9, steps=int(steps), skipped=int(skipped),
                                progress_m=float(progress), remaining_m=float(remaining), lateral_m=float(lateral),
                                arrived=arrived == "true", status=status))
    return trace, updates


def summarize(updates):
    recovered = [tick for tick in updates if tick["status"].startswith("路线进度已重新匹配")]
    return dict(ticks=len(updates), near_car_ticks=sum(tick["arrived"] for tick in updates),
                recoveries=len(recovered), first_recovery=recovered[0] if recovered else None,
                maximum_displayed_progress_m=max(tick["progress_m"] for tick in updates), final=updates[-1])


def main():
    here = Path(__file__).resolve().parent
    base_trace, before = read(here.parent / "garage-385f1fd4" / "replay.tsv")
    new_trace, after = read(here / "replay.tsv")
    if base_trace != new_trace or len(before) != len(after):
        raise ValueError("The paired navigation replay must use identical positions, path and ticks.")
    metrics = dict(replay_rows_match=True, before=summarize(before), after=summarize(after))
    text = json.dumps(metrics, indent=2, ensure_ascii=False)
    (here / "report.json").write_text(text + "\n", encoding="utf-8")
    print(text)


if __name__ == "__main__":
    main()
