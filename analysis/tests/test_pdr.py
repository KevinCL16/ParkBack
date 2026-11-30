import copy
import json
from pathlib import Path
import subprocess
import sys
import zipfile

import numpy as np
import pandas as pd
import pytest

from analysis.compare_headings import compare
from analysis.make_synthetic import BASE_NS, create_fixture
from analysis.pdr import (COLUMNS, GAME_VECTOR, RecordingError, detect_steps, integrate_steps, load_recording,
                          reconstruct, rotation_headings, synchronize_headings, validate_recording)


@pytest.fixture
def recording(tmp_path):
    return load_recording(create_fixture(tmp_path / "synthetic.zip"))


def raw(recording):
    frame = recording.events.copy()
    for column in COLUMNS:
        if column.startswith("value_") and column != "value_count":
            frame[column] = frame[column].map(lambda value: "" if pd.isna(value) else str(value))
        else:
            frame[column] = frame[column].astype(str)
    return frame, copy.deepcopy(recording.metadata)


def recount(frame, metadata):
    for sensor in metadata["sensors"]:
        sensor["event_count"] = int((frame.sensor_type == sensor["sensor_type"]).sum())


def test_game_rotation_comparison_accepts_old_exports_and_removes_initial_offset(recording):
    old, old_rows = compare(recording)
    assert old["status"] == "optional_stream_absent" and not old_rows

    frame, metadata = raw(recording)
    game = frame[frame.sensor_type == "rotation_vector"].copy()
    game["sensor_type"] = GAME_VECTOR
    game["value_4"] = ""
    game["value_count"] = "4"
    half_angle = np.arctan2(game.value_2.astype(float), game.value_3.astype(float)) + np.deg2rad(160 / 2)
    game["value_2"] = np.sin(half_angle).astype(str)
    game["value_3"] = np.cos(half_angle).astype(str)
    frame = pd.concat([frame, game], ignore_index=True)
    with pytest.raises(RecordingError, match="sensor description"):
        validate_recording(frame, metadata)
    metadata["sensors"].append(dict(sensor_type=GAME_VECTOR, available=True, registered=True, event_count=len(game)))
    new = validate_recording(frame, metadata)
    result, rows = compare(new)
    assert result["status"] == "compared" and result["synthetic"]
    assert len(rows) == result["grid_samples"] == 141
    assert rows[0][0] == BASE_NS and rows[-1][0] == BASE_NS + 14_000_000_000
    assert rows[-1][2] == pytest.approx(90.0) and rows[-1][3] == pytest.approx(90.0)
    assert result["p95_disagreement_deg"] == pytest.approx(0.0, abs=1e-10)
    legacy, _ = reconstruct(recording)
    extended, summary = reconstruct(new)
    pd.testing.assert_frame_equal(legacy, extended)
    assert summary["sensor_event_counts"][GAME_VECTOR] == len(game)

    gap = game.timestamp_ns.astype(np.int64).between(BASE_NS + 1_000_000_000,
                                                      BASE_NS + 2_000_000_000, inclusive="left")
    sparse = frame.drop(frame.index[frame.sensor_type.eq(GAME_VECTOR)][gap.to_numpy()])
    recount(sparse, metadata)
    _, rows = compare(validate_recording(sparse, metadata))
    assert len(rows) == 131
    assert all(not 1.0 <= row[1] < 2.0 for row in rows)


def test_parses_ns_without_float_rounding_and_sorts(recording):
    frame, metadata = raw(recording)
    result = validate_recording(frame.iloc[::-1], metadata)
    assert result.events.timestamp_ns.iloc[0] == BASE_NS
    assert result.events.timestamp_ns.dtype == np.dtype("int64")
    assert np.diff(result.events.timestamp_ns).min() >= 0
    assert metadata["synthetic"] is True


def test_preserves_single_nanosecond_precision():
    # A float conversion before subtraction would lose this 1 ns difference.
    times = np.array([BASE_NS, BASE_NS + 2], dtype=np.int64)
    heading = synchronize_headings([BASE_NS + 1], times, [0, np.pi / 2])
    assert heading[0] == pytest.approx(np.pi / 4)


def test_circular_interpolation_and_edge_hold():
    times = np.array([BASE_NS, BASE_NS + 100_000_000])
    result = synchronize_headings([BASE_NS - 10_000_000, BASE_NS + 50_000_000],
                                 times, np.radians([359, 1]))
    assert np.degrees(result) == pytest.approx([-1, 0])


@pytest.mark.parametrize("step,times", [
    (BASE_NS - 600_000_000, [BASE_NS]),
    (BASE_NS + 600_000_000, [BASE_NS]),
    (BASE_NS + 100_000_000, [BASE_NS, BASE_NS + 1_000_000_000]),
])
def test_rejects_stale_or_gapped_heading(step, times):
    with pytest.raises(RecordingError, match="heading|orientation gap"):
        synchronize_headings([step], times, np.zeros(len(times)))


def test_l_path_integration(recording):
    trajectory, summary = reconstruct(recording)
    assert summary["step_count"] == 20
    assert summary["distance_m"] == 14
    assert trajectory.east_m.iloc[10] == pytest.approx(0, abs=1e-8)
    assert trajectory.north_m.iloc[10] == pytest.approx(7)
    assert trajectory[["east_m", "north_m"]].iloc[-1].to_numpy() == pytest.approx([7, 7])
    assert trajectory.timestamp_ns.iloc[1] == BASE_NS + 1_000_000_000


def test_cardinal_heading_integration():
    trajectory = integrate_steps([1, 2, 3, 4], np.radians([0, 90, 180, 270]), 1)
    np.testing.assert_allclose(trajectory.east_m, [0, 0, 1, 1, 0], atol=1e-12)
    np.testing.assert_allclose(trajectory.north_m, [0, 1, 1, 0, 0], atol=1e-12)


def test_three_component_rotation_vector(recording):
    frame, metadata = raw(recording)
    mask = frame.sensor_type == "rotation_vector"
    frame.loc[mask, ["value_3", "value_4"]] = ""
    frame.loc[mask, "value_count"] = "3"
    _, heading = rotation_headings(validate_recording(frame, metadata).events)
    assert np.degrees(heading[[0, -1]]) == pytest.approx([0, 90])


def test_acceleration_fallback_end_to_end(tmp_path):
    recording = load_recording(create_fixture(tmp_path / "fallback.zip", detector=False))
    trajectory, summary = reconstruct(recording)
    assert summary["step_source"] == "accelerometer"
    assert summary["step_count"] == 20
    np.testing.assert_allclose(trajectory[["east_m", "north_m"]].iloc[-1], [7, 7], atol=0.05)


def test_stationary_fallback_does_not_create_steps(tmp_path):
    recording = load_recording(create_fixture(tmp_path / "fallback.zip", detector=False))
    recording.events.loc[recording.events.sensor_type == "accelerometer", "value_2"] = 9.80665
    steps, _ = detect_steps(recording)
    assert len(steps) == 0


def test_registered_silent_detector_does_not_silently_use_fallback(recording):
    frame, metadata = raw(recording)
    frame = frame[frame.sensor_type != "step_detector"]
    recount(frame, metadata)
    result, summary = reconstruct(validate_recording(frame, metadata))
    assert len(result) == 1
    assert summary["step_source"] == "step_detector"
    assert summary["step_count"] == 0


@pytest.mark.parametrize("column,value,message", [
    ("timestamp_ns", "9876543210123456.0", "decimal integers"),
    ("timestamp_ns", "99999999999999999999", "int64"),
    ("timestamp_ns", "0", "bounds"),
    ("accuracy", "5", "accuracy"),
    ("value_0", "nan", "nonfinite"),
    ("value_1", "", "Missing"),
    ("value_count", "2", "unused|value_count"),
])
def test_invalid_sensor_data(recording, column, value, message):
    frame, metadata = raw(recording)
    row = frame.index[frame.sensor_type == "accelerometer"][0]
    frame.loc[row, column] = value
    with pytest.raises(RecordingError, match=message):
        validate_recording(frame, metadata)


@pytest.mark.parametrize("missing", ["rotation_vector", "accelerometer"])
def test_missing_required_processing_stream(recording, missing):
    frame, metadata = raw(recording)
    frame = frame[frame.sensor_type != missing]
    recount(frame, metadata)
    result = validate_recording(frame, metadata)
    with pytest.raises(RecordingError, match="Rotation Vector|Accelerometer"):
        reconstruct(result, step_source="accelerometer")


def test_duplicate_sensor_timestamp_rejected(recording):
    frame, metadata = raw(recording)
    rows = frame.index[frame.sensor_type == "accelerometer"][:2]
    frame.loc[rows[1], "timestamp_ns"] = frame.loc[rows[0], "timestamp_ns"]
    with pytest.raises(RecordingError, match="Duplicate timestamps"):
        validate_recording(frame, metadata)


@pytest.mark.parametrize("key,value", [("schema_version", 2), ("complete", False),
    ("time_base", "wall_clock"), ("phone_pose", "pocket"), ("duration_ns", 1)])
def test_invalid_metadata(recording, key, value):
    frame, metadata = raw(recording)
    metadata[key] = value
    with pytest.raises(RecordingError):
        validate_recording(frame, metadata)


def test_metadata_count_detects_truncated_csv(recording):
    frame, metadata = raw(recording)
    frame = frame.drop(frame.index[frame.sensor_type == "gyroscope"][0])
    with pytest.raises(RecordingError, match="event_count mismatch"):
        validate_recording(frame, metadata)


def test_malformed_sensor_description_has_actionable_error(recording):
    frame, metadata = raw(recording)
    metadata["sensors"][0]["sensor_type"] = ["accelerometer"]
    with pytest.raises(RecordingError, match="six sensor types"):
        validate_recording(frame, metadata)


def test_invalid_quaternion_and_vertical_pose(recording):
    events = recording.events.copy()
    mask = events.sensor_type == "rotation_vector"
    events.loc[mask, ["value_0", "value_1", "value_2", "value_3"]] = 0
    with pytest.raises(RecordingError, match="quaternion norm"):
        rotation_headings(events)
    events.loc[mask, ["value_0", "value_3"]] = np.sqrt(0.5)
    with pytest.raises(RecordingError, match="too vertical"):
        rotation_headings(events)


@pytest.mark.parametrize("step_length", [0, -0.7, np.nan, np.inf])
def test_invalid_step_length(step_length):
    with pytest.raises(RecordingError, match="step_length"):
        integrate_steps([1], [0], step_length)


def test_bad_zip_and_missing_members(tmp_path):
    bad = tmp_path / "bad.zip"
    bad.write_text("not a zip")
    with pytest.raises(RecordingError, match="Cannot read"):
        load_recording(bad)
    with zipfile.ZipFile(bad, "w") as archive:
        archive.writestr("../sensors.csv", "")
    with pytest.raises(RecordingError, match="exactly"):
        load_recording(bad)


def test_cli_creates_real_png_csv_and_summary(tmp_path):
    root = Path(__file__).resolve().parents[2]
    output = tmp_path / "result"
    fixture = create_fixture(tmp_path / "synthetic.zip")
    result = subprocess.run([sys.executable, str(root / "analysis/reconstruct.py"), str(fixture),
                             "--output", str(output)], capture_output=True, text=True)
    assert result.returncode == 0, result.stderr
    assert "SYNTHETIC" in result.stdout
    assert (output / "trajectory.png").read_bytes().startswith(b"\x89PNG\r\n\x1a\n")
    assert len(pd.read_csv(output / "trajectory.csv")) == 21
    summary = json.loads((output / "summary.json").read_text())
    assert summary["step_count"] == 20
    assert summary["endpoint_east_m"] == pytest.approx(7)


def test_committed_fixture_matches_generator(tmp_path):
    root = Path(__file__).resolve().parents[1]
    assert (root / "fixtures/synthetic_l.zip").read_bytes() == create_fixture(tmp_path / "generated.zip").read_bytes()
