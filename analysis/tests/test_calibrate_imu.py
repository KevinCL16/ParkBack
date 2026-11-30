"""Software fixtures with known step lengths. Do not use them as field evidence."""
import numpy as np
import pandas as pd
import pytest

import analysis.calibrate_imu as calibration
from analysis.audit_height_reference import audit_recording
from analysis.make_synthetic import BASE_NS
from analysis.pdr import Recording, RecordingError


def synthetic_walk(identifier, first_heading, corner_position, measured_step_length=.85, slope=1.0):
    headings = np.full(48, first_heading)
    headings[corner_position:] += np.pi / 2
    timestamps = BASE_NS + np.arange(1, 49, dtype=np.int64) * 500_000_000
    rotation = pd.DataFrame({"timestamp_ns": timestamps, "sensor_type": "rotation_vector",
                             "value_0": 0., "value_1": 0., "value_2": -np.sin(headings / 2),
                             "value_3": np.cos(headings / 2), "value_count": 4, "accuracy": 3})
    steps = pd.DataFrame({"timestamp_ns": timestamps, "sensor_type": "step_detector"})
    seconds = np.arange(49) * .5
    height = np.maximum(0, seconds - 4) * slope
    pressure = pd.DataFrame({"timestamp_ns": np.r_[BASE_NS, timestamps], "sensor_type": "pressure",
                             "value_0": 1013.25 * (1 - height / 44330) ** 5.255})
    metadata = {"session_id": identifier, "synthetic": True, "start_elapsed_realtime_ns": BASE_NS,
                "sensors": [{"sensor_type": "step_detector", "registered": True}]}
    measured = np.cumsum(measured_step_length * (np.sin(headings) + 1j * np.cos(headings))) * np.exp(.27j)
    gps = pd.DataFrame({"timestamp_ns": timestamps,
                        "latitude_deg": np.degrees(measured.imag / 6335439.3273),
                        "longitude_deg": np.degrees(measured.real / 6378137.),
                        "horizontal_accuracy_m": 2., "is_mock": False})
    recording = Recording(pd.concat([rotation, steps, pressure], ignore_index=True), metadata, gps)
    barometer, _ = calibration.relative_height(calibration.imu_recording(recording))
    gps["altitude_wgs84_m"] = 182.0 + 1.25 * np.interp(timestamps - BASE_NS,
                                                      barometer.timestamp_ns - BASE_NS, barometer.relative_height_m)
    gps["vertical_accuracy_m"] = 2.0
    return recording


def test_learns_step_length_on_one_walk_and_evaluates_another_with_gps_outside_reconstruction(monkeypatch):
    train = synthetic_walk("calibration", 0., 29)
    target = synthetic_walk("unseen", np.pi / 2, 24, slope=-.9)
    real_reconstruct = calibration.reconstruct

    def verify_imu_input(recording, **settings):
        assert recording.gps is None
        return real_reconstruct(recording, **settings)

    monkeypatch.setattr(calibration, "reconstruct", verify_imu_input)
    profile = calibration.fit_profile([train])
    score = calibration.evaluate([target], profile)["evaluation_sessions"][0]
    assert profile["step_length_m"] == pytest.approx(.85, abs=1e-6)
    assert profile["heading_offset_deg"] == pytest.approx(-np.degrees(.27), abs=1e-6)
    assert profile["height_scale"] == pytest.approx(1.25, abs=1e-6)
    assert score["baseline_0_70m"]["rmse_m"] > 2.
    assert score["calibrated_imu"]["rmse_m"] < 1e-5
    assert score["calibrated_imu"]["first_displacement_heading_error_deg"] < 1e-5
    assert score["vertical"]["calibrated_rmse_m"] < 1e-5
    assert score["vertical"]["baseline_rmse_m"] > 1
    assert score["scored_fixes"] < score["usable_gps_fixes"]
    without_gps = Recording(target.events, target.metadata)
    track, height = calibration.apply_profile(without_gps, profile, start_altitude_wgs84_m=240)
    positions = track.east_m.to_numpy() + 1j * track.north_m.to_numpy()
    assert sum(abs(np.diff(positions))) == pytest.approx(48 * .85, abs=1e-5)
    assert height.altitude_wgs84_m.iloc[0] == 240
    assert height.altitude_wgs84_m.iloc[-1] < 225


def test_rejects_same_recording_and_its_linked_return():
    train = synthetic_walk("outbound", 0., 29)
    profile = calibration.fit_profile([train])
    with pytest.raises(RecordingError, match="reuse"):
        calibration.evaluate([train], profile)
    returning = synthetic_walk("return", np.pi, 19)
    returning.metadata["return_reference_session_id"] = "outbound"
    with pytest.raises(RecordingError, match="reuse"):
        calibration.evaluate([returning], profile)


def test_flat_or_missing_height_does_not_issue_3d_profile():
    recording = synthetic_walk("flat", 0., 29, slope=0)
    with pytest.raises(RecordingError, match="No usable altitude"):
        calibration.fit_profile([recording])


def test_height_support_audit_uses_the_same_pressure_span_gate():
    slope = audit_recording(synthetic_walk("slope", 0., 29))
    flat = audit_recording(synthetic_walk("flat", 0., 29, slope=.1))

    assert slope["calibration_gate"] and slope["overlapping_pressure_span_m"] >= 8
    assert flat["overlapping_quality_vertical_fixes"] >= 6
    assert flat["overlapping_pressure_span_m"] < 8
    assert not flat["calibration_gate"]


def test_height_support_audit_handles_legacy_exports_without_altitude():
    original = synthetic_walk("legacy", 0., 29)
    gps = original.gps.drop(columns=["altitude_wgs84_m", "vertical_accuracy_m"])
    report = audit_recording(Recording(original.events, original.metadata, gps))

    assert report["status"] == "altitude_columns_absent"
    assert report["pressure_points"] > 0 and report["raw_vertical_fixes"] == 0
