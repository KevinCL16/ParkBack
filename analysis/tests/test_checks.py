import json

import numpy as np
import pytest

from analysis.check_recording import heading_consistency, inspect, main
from analysis.height import altitude, relative_height, reverse_reference
from analysis.make_synthetic import BASE_NS, create_fixture
from analysis.pdr import load_recording


@pytest.fixture
def recording(tmp_path):
    return load_recording(create_fixture(tmp_path / "fixture.zip"))


def test_constant_pressure_has_relative_zero_and_reversed_origin(recording):
    frame, summary = relative_height(recording)
    assert summary["calibrated"]
    assert summary["requires_floor_height"] is False
    assert frame.timestamp_ns.iloc[0] == BASE_NS + 3_000_000_000
    assert frame.relative_height_m.abs().max() == 0
    reverse = reverse_reference(frame)
    assert reverse.relative_height_m.iloc[0] == 0
    assert reverse.reverse_elapsed_s.iloc[0] == 0


def test_rising_pressure_inferred_descent_reverses_sign_without_floor_height(recording):
    mask = recording.events.sensor_type == "pressure"
    t = (recording.events.loc[mask, "timestamp_ns"].to_numpy() - BASE_NS) / 1e9
    height = np.clip((t - 4) * .5, 0, 3)
    pressure = 1013.25 * (1 - height / 44330) ** 5.255
    recording.events.loc[mask, "value_0"] = pressure
    frame, summary = relative_height(recording)
    assert summary["final_relative_height_m"] == pytest.approx(3, abs=.03)
    reversed_frame = reverse_reference(frame)
    assert reversed_frame.relative_height_m.iloc[-1] == pytest.approx(-3, abs=.03)
    assert np.diff(reversed_frame.reverse_elapsed_s).min() > 0


def test_altitude_difference_is_relative_not_a_floor_number():
    assert float(altitude(1000)) > float(altitude(1001))
    assert float(altitude(1013.25)) == 0


def test_missing_pressure_is_reported_without_breaking_other_checks(recording):
    recording.events = recording.events[recording.events.sensor_type != "pressure"]
    next(sensor for sensor in recording.metadata["sensors"] if sensor["sensor_type"] == "pressure")["event_count"] = 0
    frame, summary = relative_height(recording)
    assert frame.empty
    assert not summary["calibrated"]
    assert reverse_reference(frame).empty
    assert inspect(recording)["schema_valid"] is True


def test_sensor_agreement_reports_both_counts_without_accuracy_claim(recording):
    report = inspect(recording)
    assert report["ground_truth_accuracy"] == "NOT MEASURED"
    assert report["step_agreement"]["detector_events"] == 20
    assert report["step_agreement"]["accelerometer_peaks"] == 20
    assert report["step_agreement"]["peak_minus_detector_count"] == 0


def test_consistency_detects_disagreement_without_choosing_ground_truth(recording):
    recording.events = recording.events.drop(recording.events.index[recording.events.sensor_type == "step_detector"][0])
    next(sensor for sensor in recording.metadata["sensors"] if sensor["sensor_type"] == "step_detector")["event_count"] = 19
    report = inspect(recording)
    assert report["step_agreement"]["detector_events"] == 19
    assert report["step_agreement"]["accelerometer_peaks"] == 20
    assert report["step_agreement"]["peak_minus_detector_count"] == 1
    assert report["ground_truth_accuracy"] == "NOT MEASURED"


def test_stationary_heading_gyro_agree_and_missing_gyro_is_explicit(recording):
    events = recording.events
    rv = events.sensor_type == "rotation_vector"
    events.loc[rv, ["value_0", "value_1", "value_2", "value_3"]] = [0., 0., 0., 1.]
    events.loc[events.sensor_type == "gyroscope", ["value_0", "value_1", "value_2"]] = 0
    report = heading_consistency(recording)
    assert report["available"]
    assert report["net_difference_deg"] == 0
    assert report["one_second_residual_rms_deg"] == 0
    recording.events = events[events.sensor_type != "gyroscope"]
    assert not heading_consistency(recording)["available"]


def test_bad_pose_prevents_misleading_heading_consistency_score(recording):
    mask = recording.events.sensor_type == "rotation_vector"
    recording.events.loc[mask, ["value_0", "value_1", "value_2", "value_3"]] = [np.sqrt(.5), 0., 0., np.sqrt(.5)]
    report = heading_consistency(recording)
    assert not report["available"]
    assert "vertical" in report["reason"]


def test_pressure_gap_breaks_both_plot_directions(recording):
    frame = recording.events
    pressure = frame.sensor_type == "pressure"
    elapsed = (frame.timestamp_ns - BASE_NS) / 1e9
    recording.events = frame[~(pressure & elapsed.between(7, 10))]
    profile, _ = relative_height(recording)
    assert profile.break_before.any()
    assert reverse_reference(profile).break_before.any()


def test_check_cli_outputs_machine_report_and_height_artifacts(tmp_path):
    fixture = create_fixture(tmp_path / "synthetic.zip")
    output = tmp_path / "check"
    assert main([str(fixture), "--output", str(output)]) == 0
    report = json.loads((output / "check_report.json").read_text())
    assert report["synthetic"] is True
    assert report["ground_truth_accuracy"] == "NOT MEASURED"
    assert (output / "height_profile.png").read_bytes().startswith(b"\x89PNG")
    assert (output / "reverse_height_reference.csv").is_file()
    assert main([str(tmp_path / "missing.zip"), "--output", str(tmp_path / "bad")]) == 2
