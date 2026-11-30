"""Synthetic software checks; these cannot validate physical stride estimates."""
import json
from pathlib import Path
import numpy as np
import pytest

from analysis.make_synthetic import create_fixture
from analysis.pdr import load_recording, reconstruct, integrate_steps, RecordingError
from analysis.step_length import estimate_lengths
from analysis.reconstruct import main


@pytest.fixture
def recording(tmp_path):
    return load_recording(create_fixture(tmp_path / "synthetic.zip"))


def test_auto_lengths_have_valid_bounds_and_preserve_timestamps(recording):
    result, summary = reconstruct(recording, length_mode="auto")
    assert summary["step_count"] == 20
    assert result.step_length_m.iloc[1:].between(0.25, 1.2).all()
    np.testing.assert_array_equal(result.timestamp_ns.iloc[1:],
                                  recording.events.query("sensor_type == 'step_detector'").timestamp_ns)
    assert summary["distance_m"] == pytest.approx(result.step_length_m.sum())
    assert summary["synthetic"]
    assert any("UNCALIBRATED" in warning for warning in summary["warnings"])


def test_future_samples_do_not_change_past_step_length(recording):
    step = recording.events.query("sensor_type == 'step_detector'").timestamp_ns.iloc[0]
    past = recording.events[recording.events.timestamp_ns <= step]
    a, _ = estimate_lengths(recording.events, [step])
    b, _ = estimate_lengths(past, [step])
    np.testing.assert_array_equal(a, b)


def test_missing_and_weak_acceleration_use_explicit_fallback(recording):
    missing = recording.events[recording.events.sensor_type != "accelerometer"]
    lengths, diagnostics = estimate_lengths(missing, [10_000_000_000_000_000], fallback_m=0.72)
    assert lengths.tolist() == [0.72]
    assert diagnostics["fallback_steps"] == 1


def test_recorded_settings_reproduce_coefficient_and_fallback(recording):
    recording.metadata["step_length"] = {"algorithm": "amplitude_v1", "coefficient": 0.5,
                                         "fallback_m": 0.71, "calibration_session_id": "separate"}
    a, summary = reconstruct(recording, length_mode="recorded")
    b, _ = reconstruct(recording, 0.71, length_mode="auto", step_coefficient=0.5)
    np.testing.assert_allclose(a.east_m, b.east_m)
    assert summary["step_coefficient"] == 0.5
    assert any("distance-calibrated" in w for w in summary["warnings"])


def test_variable_step_integration_and_invalid_lengths():
    result = integrate_steps([10, 20], [0, np.pi/2], step_lengths=[0.5, 0.8])
    assert result.north_m.iloc[-1] == pytest.approx(0.5)
    assert result.east_m.iloc[-1] == pytest.approx(0.8)
    with pytest.raises(RecordingError):
        integrate_steps([10, 20], [0, 0], step_lengths=[0.7, np.nan])
    with pytest.raises(ValueError):
        estimate_lengths(None, [], coefficient=float("nan"))


def test_auto_cli_exports_per_step_lengths(recording, tmp_path):
    source = create_fixture(tmp_path / "cli.zip")
    output = tmp_path / "result"
    assert main([str(source), "--length-mode", "auto", "--output", str(output)]) == 0
    summary = json.loads((output / "summary.json").read_text())
    assert summary["length_mode"] == "amplitude_v1"
    assert (output / "trajectory.png").is_file()
