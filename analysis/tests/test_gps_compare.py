import json
import zipfile

import numpy as np
import pandas as pd
import pytest

from analysis.gps_compare import compare, local_correction
from analysis.make_synthetic import create_fixture
from analysis.pdr import RecordingError, load_recording, reconstruct


def gps_recording(tmp_path):
    source = create_fixture(tmp_path / "original.zip")
    recording = load_recording(source)
    trajectory, _ = reconstruct(recording, step_length=1.1)
    steps = trajectory.iloc[1:]
    xy = steps.east_m.to_numpy() + 1j * steps.north_m.to_numpy()
    measured = 1.5 * np.exp(0.3j) * xy
    gps = pd.DataFrame({
        "timestamp_ns": steps.timestamp_ns.to_numpy(),
        "latitude_deg": np.degrees(measured.imag / 6335439.3273),
        "longitude_deg": np.degrees(measured.real / 6378137.0),
        "horizontal_accuracy_m": 2.0,
        "is_mock": "false",
    })
    return source, gps


def bundle(source, destination, gps, metadata_gps=True):
    with zipfile.ZipFile(source) as original, zipfile.ZipFile(destination, "w") as output:
        metadata = json.loads(original.read("metadata.json"))
        metadata["step_length"] = {"algorithm": "fixed", "fallback_m": 1.1}
        if metadata_gps:
            metadata["gps"] = {"provider": "gps", "fix_count": len(gps)}
            if "altitude_wgs84_m" in gps:
                metadata["gps"]["altitude_datum"] = "wgs84_ellipsoid"
        output.writestr("metadata.json", json.dumps(metadata))
        output.writestr("sensors.csv", original.read("sensors.csv"))
        output.writestr("gps.csv", gps.to_csv(index=False))
    return destination


def test_gps_altitude_schema_round_trips_and_allows_missing_vertical_fields(tmp_path):
    source, gps = gps_recording(tmp_path)
    gps["altitude_wgs84_m"] = 420.
    gps["vertical_accuracy_m"] = 4.
    gps.loc[0, ["altitude_wgs84_m", "vertical_accuracy_m"]] = np.nan
    read = load_recording(bundle(source, tmp_path / "altitude.zip", gps))
    assert pd.isna(read.gps.altitude_wgs84_m.iloc[0])
    assert read.gps.altitude_wgs84_m.iloc[1] == 420
    assert read.gps.vertical_accuracy_m.iloc[1] == 4
    gps.loc[0, "vertical_accuracy_m"] = 4.
    with pytest.raises(RecordingError, match="missing altitude"):
        load_recording(bundle(source, tmp_path / "orphan.zip", gps))


def test_gps_zip_preserves_ns_and_recovers_known_scale_and_rotation(tmp_path):
    source, gps = gps_recording(tmp_path)
    recording = load_recording(bundle(source, tmp_path / "gps.zip", gps))
    assert recording.gps.timestamp_ns.to_list() == gps.timestamp_ns.to_list()
    trajectory, fixes, result = compare(recording)
    assert result["horizontal_fit"]["step_scale"] == pytest.approx(1.5, abs=1e-6)
    assert result["horizontal_fit"]["rotation_ccw_deg"] == pytest.approx(np.degrees(.3), abs=1e-6)
    assert result["held_out_gps_agreement"]["gps_corrected"]["rmse_m"] < 1e-5
    assert (fixes.role == "held_out").sum() == 6
    assert "corrected_east_m" in trajectory
    assert result["synthetic"]
    assert load_recording(source).gps is None


def test_holdout_cannot_change_fitted_track(tmp_path):
    source, gps = gps_recording(tmp_path)
    gps_file = bundle(source, tmp_path / "gps.zip", gps)
    first, _, baseline = compare(load_recording(gps_file))
    gps.loc[gps.index % 3 == 2, "latitude_deg"] += np.degrees(1.8 / 6335439.3273)
    second, _, experiment = compare(load_recording(bundle(source, tmp_path / "changed.zip", gps)))
    np.testing.assert_allclose(first.corrected_north_m, second.corrected_north_m)
    assert experiment["held_out_gps_agreement"]["gps_corrected"]["rmse_m"] == pytest.approx(1.8, abs=1e-4)
    assert baseline["held_out_gps_agreement"]["gps_corrected"]["rmse_m"] < 1e-5


def test_bad_fixes_are_excluded_and_unanchored_correction_fades(tmp_path):
    source, gps = gps_recording(tmp_path)
    gps.loc[2, "is_mock"] = "true"
    gps.loc[6, "horizontal_accuracy_m"] = 40
    gps.loc[9, "latitude_deg"] += .001
    _, _, summary = compare(load_recording(bundle(source, tmp_path / "gps.zip", gps)))
    assert summary["gps_fixes"]["mock_rejected"] == 1
    assert summary["gps_fixes"]["accuracy_rejected"] == 1
    assert summary["gps_fixes"]["jump_rejected"] == 1
    delta = local_correction(np.array([-13., 0., 13.]), np.array([0.]), np.array([4 + 2j]), np.array([4.]))
    np.testing.assert_allclose(delta, [0., 2 + 1j, 0.])


def test_missing_or_bad_gps_fails_clearly(tmp_path):
    source, gps = gps_recording(tmp_path)
    with pytest.raises(RecordingError, match="No GPS fixes"):
        compare(load_recording(source))
    with pytest.raises(RecordingError, match="metadata and ZIP members"):
        load_recording(bundle(source, tmp_path / "unlinked.zip", gps, metadata_gps=False))
    gps.loc[1, "timestamp_ns"] = gps.loc[0, "timestamp_ns"]
    with pytest.raises(RecordingError, match="increase strictly"):
        load_recording(bundle(source, tmp_path / "duplicate.zip", gps))


def test_gps_cli_writes_metrics_and_plot(tmp_path):
    from analysis.gps_compare import main
    source, gps = gps_recording(tmp_path)
    path = bundle(source, tmp_path / "gps.zip", gps)
    output = tmp_path / "out"
    assert main([str(path), "--output", str(output)]) == 0
    assert set(p.name for p in output.iterdir()) == {"trajectory.csv", "gps_fixes.csv", "summary.json", "paths.png"}
    assert json.loads((output / "summary.json").read_text())["synthetic"] is True
