"""Train and score a turn classifier only when independent field labels are available."""

import argparse
from collections import Counter, defaultdict
import csv
from dataclasses import dataclass
import json
from pathlib import Path

import numpy as np
from scipy.optimize import minimize
from scipy.special import logsumexp

from .audit_turn_labels import CLASSES, MIN_HOLDOUT_EVENTS, MIN_TRAIN_EVENTS
from .pdr import RecordingError, load_recording


LABEL_COLUMNS = ("session_id", "route_group", "partition", "label", "start_s", "end_s", "source", "evidence")
PARTITIONS = ("train", "holdout")
FEATURES = ("gyro_vertical_mean_rad_s", "gyro_vertical_rms_rad_s", "gyro_horizontal_rms_rad_s",
            "acceleration_magnitude_std_m_s2")
WINDOW_S = 0.6
FRAME_S = 0.1
MAX_GAP_S = 0.125
RULE_RATE = 0.35
MIN_RUN_FRAMES = 3
MATCH_TOLERANCE_S = 0.6
RIDGE = 0.05


@dataclass(frozen=True)
class Label:
    session_id: str
    route_group: str
    partition: str
    label: str
    start_s: float
    end_s: float
    source: str
    evidence: str


def read_labels(path):
    labels = []
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream)
        if tuple(reader.fieldnames or ()) != LABEL_COLUMNS:
            raise RecordingError(f"Expected label columns: {','.join(LABEL_COLUMNS)}")
        for row in reader:
            if None in row or any(value is None for value in row.values()):
                raise RecordingError(f"Unexpected label row width at line {reader.line_num}")
            row = {key: value.strip() for key, value in row.items()}
            if (row["partition"] not in PARTITIONS or row["label"] not in CLASSES
                    or row["source"] not in {"observer", "video"}
                    or not all(row[key] for key in ("session_id", "route_group", "evidence"))):
                raise RecordingError(f"Line {reader.line_num} needs a route, split and independently reviewed label")
            try:
                start, end = float(row["start_s"]), float(row["end_s"])
            except ValueError as exc:
                raise RecordingError(f"Invalid label timestamp at line {reader.line_num}") from exc
            if not np.isfinite([start, end]).all() or not 0 <= start < end:
                raise RecordingError(f"Invalid label interval at line {reader.line_num}")
            labels.append(Label(**{**row, "start_s": start, "end_s": end}))
    return labels


def check_labels(labels, recordings):
    groups, sessions = {}, defaultdict(list)
    for item in labels:
        record = recordings.get(item.session_id)
        if record is None or record.metadata["synthetic"]:
            raise RecordingError(f"Label {item.session_id} needs a real recording ZIP")
        if item.end_s > record.metadata["duration_ns"] / 1e9:
            raise RecordingError(f"Label extends beyond recording {item.session_id}")
        if groups.setdefault(item.route_group, item.partition) != item.partition:
            raise RecordingError(f"Route group {item.route_group} crosses train and holdout")
        sessions[item.session_id].append(item)
    for session, items in sessions.items():
        items.sort(key=lambda item: item.start_s)
        identity = items[0].route_group, items[0].partition
        if any((item.route_group, item.partition) != identity for item in items):
            raise RecordingError(f"Session {session} has mixed route groups or partitions")
        if any(a.end_s > b.start_s for a, b in zip(items, items[1:])):
            raise RecordingError(f"Overlapping events in {session} must be annotated once")
        linked = recordings[session].metadata.get("return_reference_session_id")
        if linked in sessions and sessions[linked][0].route_group != identity[0]:
            raise RecordingError(f"Linked outbound and return need the same route group: {session}")
    return sessions


def feature_frames(recording):
    origin = recording.metadata["start_elapsed_realtime_ns"]
    duration = recording.metadata["duration_ns"] / 1e9
    streams = []
    for kind in ("accelerometer", "gyroscope"):
        data = recording.events[recording.events.sensor_type == kind]
        seconds = (data.timestamp_ns.to_numpy(dtype=np.int64) - origin) / 1e9
        streams.append((seconds, data[["value_0", "value_1", "value_2"]].to_numpy()))
    times, values = [], []
    for end in np.unique(np.ceil(streams[1][0] / FRAME_S - 1e-9)) * FRAME_S:
        start = end - WINDOW_S
        if start < 0 or end > duration + 1e-9:
            continue
        windows = []
        for seconds, axes in streams:
            lo, hi = np.searchsorted(seconds, (start - 1e-9, end + 1e-9))
            if hi - lo < 5 or np.max(np.diff(np.r_[start, seconds[lo:hi], end])) > MAX_GAP_S:
                break
            windows.append(axes[lo:hi])
        if len(windows) != 2:
            continue
        acceleration, gyro = windows
        mean = acceleration.mean(axis=0)
        norm = np.linalg.norm(mean)
        if not 3.0 <= norm <= 15.0:
            continue
        # Android positive rotation about an upward axis is counterclockwise.
        vertical = -(gyro @ (mean / norm))
        horizontal_power = np.maximum(0.0, np.sum(gyro ** 2, axis=1) - vertical ** 2)
        values.append([vertical.mean(), np.sqrt(np.mean(vertical ** 2)),
                       np.sqrt(horizontal_power.mean()), np.std(np.linalg.norm(acceleration, axis=1))])
        times.append(end)
    return np.array(times), np.array(values).reshape(-1, len(FEATURES))


def fit_classifier(values, classes, weight):
    weight = weight / weight.sum()
    center = np.average(values, axis=0, weights=weight)
    spread = np.sqrt(np.average((values - center) ** 2, axis=0, weights=weight))
    spread[spread < 1e-8] = 1.0
    design = np.column_stack([np.ones(len(values)), (values - center) / spread])
    targets = np.eye(len(CLASSES))[classes]

    def objective(flat):
        coefficients = flat.reshape(design.shape[1], len(CLASSES))
        logits = design @ coefficients
        log_probs = logits - logsumexp(logits, axis=1, keepdims=True)
        loss = -np.sum(weight[:, None] * targets * log_probs) + 0.5 * RIDGE * np.sum(coefficients[1:] ** 2)
        gradient = design.T @ (weight[:, None] * (np.exp(log_probs) - targets))
        gradient[1:] += RIDGE * coefficients[1:]
        return loss, gradient.ravel()

    fitted = minimize(objective, np.zeros(design.shape[1] * len(CLASSES)), jac=True, method="L-BFGS-B")
    if not fitted.success:
        raise RecordingError(f"Turn model did not converge: {fitted.message}")
    return center, spread, fitted.x.reshape(design.shape[1], len(CLASSES))


def model_predict(frames, fit):
    center, spread, coefficients = fit
    return np.argmax(coefficients[0] + ((frames - center) / spread) @ coefficients[1:], axis=1)


def rule_predict(frames):
    rate = frames[:, 0]
    return np.where(rate < -RULE_RATE, 1, np.where(rate > RULE_RATE, 2, 0))


def turn_runs(times, labels):
    edges = np.r_[0, np.flatnonzero((np.diff(labels) != 0) | (np.diff(times) > 1.5 * FRAME_S)) + 1, len(times)]
    return [(int(labels[start]), float(times[start])) for start, end in zip(edges, edges[1:])
            if end - start >= MIN_RUN_FRAMES and labels[start] != 0]


def score(sessions, frames, predict):
    matrix = np.zeros((len(CLASSES), len(CLASSES)), dtype=int)
    onset_errors = []
    total_turns, covered_runs, matched = 0, 0, 0
    for session, items in sessions.items():
        times, values = frames[session]
        predicted = predict(values)
        runs = turn_runs(times, predicted)
        expected = [item for item in items if item.label != "straight"]
        total_turns += len(expected)
        covered_runs += sum(any(item.start_s <= onset < item.end_s for item in items) for _, onset in runs)
        for item in items:
            inside = predicted[(times >= item.start_s) & (times < item.end_s)]
            majority = np.argmax(np.bincount(inside, minlength=len(CLASSES)))
            matrix[CLASSES.index(item.label), majority] += 1
        candidates = sorted((abs(onset - item.start_s), i, j)
                            for i, item in enumerate(expected) for j, (label, onset) in enumerate(runs)
                            if CLASSES[label] == item.label
                            and item.start_s - MATCH_TOLERANCE_S <= onset <= item.end_s + MATCH_TOLERANCE_S)
        used_expected, used_runs = set(), set()
        for error, i, j in candidates:
            if i not in used_expected and j not in used_runs:
                used_expected.add(i)
                used_runs.add(j)
                onset_errors.append(error)
        matched += len(used_expected)
    total_by_class = matrix.sum(axis=0) + matrix.sum(axis=1)
    f1 = np.divide(2 * np.diag(matrix), total_by_class, out=np.zeros(len(CLASSES)), where=total_by_class > 0)
    return dict(confusion_matrix=matrix.tolist(), macro_f1=float(f1.mean()),
                turns_matched=matched, turns_expected=total_turns, detected_onsets_within_reviewed_intervals=covered_runs,
                mean_absolute_onset_error_s=float(np.mean(onset_errors)) if onset_errors else None)


def evaluate(labels, recordings):
    sessions = check_labels(labels, recordings)
    frames = {session: feature_frames(recording) for session, recording in recordings.items()
              if not recording.metadata["synthetic"]}
    used = {partition: [] for partition in PARTITIONS}
    excluded = []
    for session, items in sessions.items():
        times, values = frames[session]
        for item in items:
            inside = values[(times >= item.start_s) & (times < item.end_s)]
            if len(inside) < MIN_RUN_FRAMES:
                excluded.append(dict(session_id=session, start_s=item.start_s, label=item.label, frames=len(inside)))
            else:
                used[item.partition].append((item, inside))
    counts = {split: dict(Counter(item.label for item, _ in events)) for split, events in used.items()}
    groups = {split: sorted({item.route_group for item, _ in events}) for split, events in used.items()}
    missing = {split: {label: max(0, minimum - counts[split].get(label, 0)) for label in CLASSES}
               for split, minimum in zip(PARTITIONS, (MIN_TRAIN_EVENTS, MIN_HOLDOUT_EVENTS))}
    group_shortfall = max(0, 2 - len(groups["train"]))
    report = dict(status="insufficient_confirmed_events", classes=CLASSES, feature_names=FEATURES,
                  recordings_supplied=len(recordings), labels=len(labels),
                  labelled_sessions=len(sessions), sensor_supported_counts=counts, route_groups=groups,
                  eligible_event_shortfall=missing, training_route_group_shortfall=group_shortfall,
                  eligible_imu_frames={session: len(times) for session, (times, _) in frames.items()},
                  unsupported_labels=excluded)
    if any(any(deficit.values()) for deficit in missing.values()) or group_shortfall:
        return report
    train = used["train"]
    truth = np.concatenate([np.full(len(values), CLASSES.index(item.label)) for item, values in train])
    weights = np.concatenate([np.full(len(values), 1 / (counts["train"][item.label] * len(values)))
                              for item, values in train])
    fit = fit_classifier(np.concatenate([values for _, values in train]), truth, weights)
    held_out = defaultdict(list)
    for item, _ in used["holdout"]:
        held_out[item.session_id].append(item)
    center, scale, coefficients = fit
    report.update(status="scored", baseline=score(held_out, frames, rule_predict),
                  learned=score(held_out, frames, lambda data: model_predict(data, fit)),
                  model=dict(center=center.tolist(), scale=scale.tolist(), coefficients=coefficients.tolist(), ridge=RIDGE))
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recordings", type=Path, nargs="+")
    parser.add_argument("--labels", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        recordings = {}
        for path in args.recordings:
            recording = load_recording(path)
            session = recording.metadata["session_id"]
            if session in recordings:
                raise RecordingError(f"Duplicate recording {session}")
            recordings[session] = recording
        report = evaluate(read_labels(args.labels), recordings)
    except (RecordingError, OSError) as exc:
        parser.error(str(exc))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    print(f"{report['status']}: {report['labels']} independently labelled field events")


if __name__ == "__main__":
    main()
