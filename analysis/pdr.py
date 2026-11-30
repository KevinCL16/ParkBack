"""Version-1 export validation and a fixed-phone-pose pedestrian dead reckoning baseline."""
from dataclasses import dataclass
import io
import json
from pathlib import Path
import zipfile

import numpy as np
import pandas as pd
from scipy.signal import butter, find_peaks, sosfiltfilt
from scipy.spatial.transform import Rotation

COLUMNS = ["timestamp_ns", "sensor_type", "accuracy", "value_count",
           "value_0", "value_1", "value_2", "value_3", "value_4", "annotation"]
GPS_COLUMNS = ["timestamp_ns", "latitude_deg", "longitude_deg", "horizontal_accuracy_m", "is_mock"]
GPS_VERTICAL_COLUMNS = ["altitude_wgs84_m", "vertical_accuracy_m"]
GAME_VECTOR = "game_rotation_vector"
ARITIES = {"accelerometer": {3}, "gyroscope": {3}, "magnetometer": {3},
           "rotation_vector": {3, 4, 5}, GAME_VECTOR: {3, 4, 5},
           "step_detector": {1}, "pressure": {1}, "annotation": {0}}
MAX_CSV_BYTES = 512 * 1024 * 1024
MAX_NS = np.iinfo(np.int64).max


class RecordingError(ValueError):
    """Actionable error for invalid, incomplete, or insufficient recordings."""


@dataclass
class Recording:
    events: pd.DataFrame
    metadata: dict
    gps: pd.DataFrame | None = None


def _integer(value, name):
    if type(value) is not int or not 0 <= value <= MAX_NS:
        raise RecordingError(f"{name} must be a nonnegative int64 nanosecond integer")
    return value


def validate_gps(frame: pd.DataFrame, metadata: dict) -> pd.DataFrame:
    columns = frame.columns.tolist()
    has_vertical = columns == GPS_COLUMNS + GPS_VERTICAL_COLUMNS
    if columns != GPS_COLUMNS and not has_vertical:
        raise RecordingError("Unexpected gps.csv columns")
    info = metadata["gps"]
    if not isinstance(info, dict) or info.get("provider") != "gps" or _integer(info.get("fix_count"), "GPS fix_count") != len(frame):
        raise RecordingError("GPS metadata does not match the fix stream")
    frame["timestamp_ns"] = np.asarray([_integer(int(s), "GPS timestamp_ns") for s in frame.timestamp_ns], dtype=np.int64)
    start, end = (metadata[f"{key}_elapsed_realtime_ns"] for key in ("start", "end"))
    if np.any(np.diff(frame.timestamp_ns) <= 0) or not frame.timestamp_ns.between(start, end).all():
        raise RecordingError("GPS timestamps must increase strictly within the recording")
    for key in GPS_COLUMNS[1:4]:
        frame[key] = pd.to_numeric(frame[key], errors="raise").astype(float)
        if not np.isfinite(frame[key]).all():
            raise RecordingError(f"Nonfinite GPS field: {key}")
    if (not frame.latitude_deg.between(-90, 90).all() or not frame.longitude_deg.between(-180, 180).all()
            or (frame.horizontal_accuracy_m <= 0).any()):
        raise RecordingError("GPS coordinates or reported accuracy out of range")
    if not frame.is_mock.isin(["true", "false"]).all():
        raise RecordingError("Expected a true/false GPS mock flag")
    frame["is_mock"] = frame.is_mock.eq("true")
    if has_vertical:
        if info.get("altitude_datum") != "wgs84_ellipsoid":
            raise RecordingError("GPS altitude requires the WGS84 ellipsoid datum")
        for key in GPS_VERTICAL_COLUMNS:
            frame[key] = pd.to_numeric(frame[key].replace("", np.nan), errors="raise").astype(float)
            if np.isinf(frame[key]).any():
                raise RecordingError(f"Nonfinite GPS field: {key}")
        vertical = frame.vertical_accuracy_m
        if (vertical.dropna() <= 0).any() or (vertical.notna() & frame.altitude_wgs84_m.isna()).any():
            raise RecordingError("Invalid GPS vertical accuracy or missing altitude")
    return frame


def load_recording(path: str | Path) -> Recording:
    """Read ZIP members without extracting; preserve integer ns before any float operation."""
    try:
        with zipfile.ZipFile(path) as archive:
            members = sorted(archive.namelist())
            base = ["metadata.json", "sensors.csv"]
            has_gps = members == ["gps.csv", *base]
            if members != base and not has_gps:
                raise RecordingError("ZIP must contain exactly one sensors.csv and one metadata.json, plus optional gps.csv at its root")
            if archive.getinfo("sensors.csv").file_size > MAX_CSV_BYTES:
                raise RecordingError("CSV exceeds the 512 MiB safety limit; split long sessions")
            if archive.getinfo("metadata.json").file_size > 1024 * 1024:
                raise RecordingError("Metadata exceeds 1 MiB")
            metadata = json.loads(archive.read("metadata.json").decode("utf-8"))
            events = pd.read_csv(io.BytesIO(archive.read("sensors.csv")), dtype=str, keep_default_na=False)
            recording = validate_recording(events, metadata)
            if has_gps != ("gps" in metadata):
                raise RecordingError("GPS metadata and ZIP members disagree")
            if has_gps:
                if archive.getinfo("gps.csv").file_size > 16 * 1024 * 1024:
                    raise RecordingError("GPS CSV exceeds 16 MiB")
                frame = pd.read_csv(io.BytesIO(archive.read("gps.csv")), dtype=str, keep_default_na=False)
                recording.gps = validate_gps(frame, metadata)
        return recording
    except RecordingError:
        raise
    except (OSError, ValueError, KeyError, RuntimeError, zipfile.BadZipFile, UnicodeError) as error:
        raise RecordingError(f"Cannot read recording: {error}") from error


def validate_recording(events: pd.DataFrame, metadata: dict) -> Recording:
    if not isinstance(metadata, dict) or type(metadata.get("schema_version")) is not int or metadata["schema_version"] != 1:
        raise RecordingError("Unsupported metadata schema_version; expected 1")
    if metadata.get("complete") is not True or type(metadata.get("synthetic")) is not bool:
        raise RecordingError("Session must be complete and explicitly declare synthetic=true/false")
    if metadata.get("time_base") != "elapsed_realtime_ns":
        raise RecordingError("Expected elapsed_realtime_ns time_base")
    if metadata.get("phone_pose") != "flat_screen_up_top_edge_forward":
        raise RecordingError("Unsupported phone_pose; baseline requires flat screen-up top-edge-forward holding")
    if metadata.get("coordinate_frame") != "east_north_up_magnetic":
        raise RecordingError("Expected east_north_up_magnetic coordinate_frame")
    if not isinstance(metadata.get("csv_schema"), dict) or metadata["csv_schema"].get("columns") != COLUMNS:
        raise RecordingError("Metadata CSV schema does not match version 1")
    start = _integer(metadata.get("start_elapsed_realtime_ns"), "Session start")
    end = _integer(metadata.get("end_elapsed_realtime_ns"), "Session end")
    if end <= start or metadata.get("duration_ns") != end - start:
        raise RecordingError("Invalid session time bounds or duration_ns")
    if list(events.columns) != COLUMNS or events.empty:
        raise RecordingError("CSV is empty or its columns do not match version 1")
    events = events.copy()
    for column in ["timestamp_ns", "accuracy", "value_count"]:
        if not events[column].str.fullmatch(r"-?\d+").all():
            raise RecordingError(f"{column} must contain decimal integers (no float conversion)")
        integers = [int(value) for value in events[column]]
        if any(value < -MAX_NS - 1 or value > MAX_NS for value in integers):
            raise RecordingError(f"{column} exceeds int64 range")
        events[column] = np.array(integers, dtype=np.int64)
    if not events.timestamp_ns.between(start, end).all():
        raise RecordingError("Event timestamp outside session bounds")
    if not events.accuracy.isin([-1, 0, 1, 2, 3]).all():
        raise RecordingError("Invalid Android sensor accuracy")
    if not events.sensor_type.isin(ARITIES).all():
        raise RecordingError("Unknown sensor_type")
    for index in range(5):
        column = f"value_{index}"
        try:
            values = np.array([float(value) if value else np.nan for value in events[column]])
        except ValueError as error:
            raise RecordingError(f"Invalid numeric value in {column}") from error
        used = events.value_count.to_numpy() > index
        if not np.isfinite(values[used]).all() or not (events.loc[~used, column] == "").all():
            raise RecordingError(f"Missing/nonfinite used values or nonempty unused values in {column}")
        events[column] = values
    for sensor_type, group in events.groupby("sensor_type"):
        if not group.value_count.isin(ARITIES[sensor_type]).all():
            raise RecordingError(f"Invalid value_count for {sensor_type}")
        if sensor_type == "annotation":
            if (group.annotation == "").any() or not (group.accuracy == -1).all():
                raise RecordingError("Annotations need a label and accuracy=-1")
        elif group.timestamp_ns.duplicated().any():
            raise RecordingError(f"Duplicate timestamps in {sensor_type}")
        elif (group.annotation != "").any():
            raise RecordingError("Sensor rows must have an empty annotation")
        if sensor_type == "step_detector" and not (group.value_0 == 1).all():
            raise RecordingError("Each step_detector event must have value_0=1")
    sensors = metadata.get("sensors")
    if not isinstance(sensors, list) or any(not isinstance(sensor, dict) for sensor in sensors):
        raise RecordingError("Metadata sensors must be a list of sensor descriptions")
    names = [sensor.get("sensor_type") for sensor in sensors]
    if (not all(isinstance(name, str) for name in names) or len(names) != len(set(names))
            or set(names) - {GAME_VECTOR} != set(ARITIES) - {"annotation", GAME_VECTOR}):
        raise RecordingError("Metadata must describe each of the six sensor types exactly once")
    if GAME_VECTOR not in names and events.sensor_type.eq(GAME_VECTOR).any():
        raise RecordingError("Game Rotation Vector events need a sensor description")
    for sensor in sensors:
        count = int((events.sensor_type == sensor["sensor_type"]).sum())
        if type(sensor.get("available")) is not bool or type(sensor.get("registered")) is not bool:
            raise RecordingError("Sensor available/registered must be booleans")
        if type(sensor.get("event_count")) is not int or sensor["event_count"] != count:
            raise RecordingError(f"Metadata event_count mismatch for {sensor['sensor_type']}")
        if (sensor["registered"] and not sensor["available"]) or (count and not sensor["registered"]):
            raise RecordingError(f"Events contradict sensor registration for {sensor['sensor_type']}")
    return Recording(events.sort_values("timestamp_ns", kind="stable").reset_index(drop=True), metadata)


def rotation_headings(events: pd.DataFrame, *, sensor_type="rotation_vector",
                      skip_vertical=False) -> tuple[np.ndarray, np.ndarray]:
    """Project device +Y into the sensor's horizontal frame, clockwise from its Y axis."""
    samples = events[events.sensor_type == sensor_type]
    if samples.empty:
        if sensor_type == GAME_VECTOR:
            raise RecordingError("No Game Rotation Vector events; use a supported phone and a field test preset")
        raise RecordingError("No Rotation Vector events; absolute heading cannot be reconstructed")
    xyz = samples[["value_0", "value_1", "value_2"]].to_numpy()
    w = samples.value_3.to_numpy().copy()
    missing_w = samples.value_count.to_numpy() == 3
    if (np.sum(xyz[missing_w] ** 2, axis=1) > 1 + 1e-5).any():
        raise RecordingError("Invalid three-component Rotation Vector")
    w[missing_w] = np.sqrt(np.maximum(0, 1 - np.sum(xyz[missing_w] ** 2, axis=1)))
    quaternions = np.column_stack([xyz, w])
    norms = np.linalg.norm(quaternions, axis=1)
    if ((norms < 0.95) | (norms > 1.05)).any():
        raise RecordingError("Invalid Rotation Vector quaternion norm")
    forward = Rotation.from_quat(quaternions).apply(np.tile([0., 1., 0.], (len(samples), 1)))
    usable = np.hypot(forward[:, 0], forward[:, 1]) >= 0.5
    if not skip_vertical and not usable.all():
        raise RecordingError("Phone top edge is too vertical for the fixed-pose heading assumption")
    return samples.timestamp_ns.to_numpy()[usable], np.arctan2(forward[usable, 0], forward[usable, 1])


def synchronize_headings(step_ns, orientation_ns, heading_rad, max_gap_s=0.5):
    """Offline circular linear interpolation, with bounded edge hold and bounded internal gaps.

    Subtract integer timestamps first: absolute monotonic ns may exceed float64 exact range.
    """
    steps = np.asarray(step_ns, dtype=np.int64)
    times = np.asarray(orientation_ns, dtype=np.int64)
    angles = np.asarray(heading_rad, dtype=float)
    if not np.isfinite(max_gap_s) or max_gap_s <= 0:
        raise RecordingError("max_heading_gap must be positive and finite")
    if not len(times) or len(times) != len(angles) or not np.isfinite(angles).all():
        raise RecordingError("Missing or invalid heading samples")
    if np.any(np.diff(times) <= 0):
        raise RecordingError("Heading timestamps must increase strictly")
    right = np.searchsorted(times, steps, side="left")
    left = np.clip(right - 1, 0, len(times) - 1)
    right = np.clip(right, 0, len(times) - 1)
    exact = times[right] == steps
    gap = times[right] - times[left]
    nearest = np.minimum(np.abs(steps - times[left]), np.abs(steps - times[right]))
    limit_ns = max_gap_s * 1e9
    if np.any((~exact & (gap > limit_ns)) | (nearest > limit_ns)):
        raise RecordingError("Step has no sufficiently recent heading, or straddles an orientation gap; inspect sensor status")
    relative_samples = (times - times[0]).astype(float)
    relative_steps = (steps - times[0]).astype(float)
    result = np.interp(relative_steps, relative_samples, np.unwrap(angles))
    return (result + np.pi) % (2 * np.pi) - np.pi


def detect_steps(recording: Recording, mode="auto", prominence=0.8):
    if mode not in {"auto", "detector", "accelerometer"}:
        raise RecordingError("Unknown step source")
    if not np.isfinite(prominence) or prominence <= 0:
        raise RecordingError("Acceleration prominence must be positive and finite")
    events = recording.events
    detector = events[events.sensor_type == "step_detector"]
    info = next(sensor for sensor in recording.metadata["sensors"] if sensor["sensor_type"] == "step_detector")
    # Zero detections from a registered detector may mean no walking. Never silently invent steps.
    use_detector = mode == "detector" or mode == "auto" and info["registered"]
    if use_detector:
        if not info["registered"]:
            raise RecordingError("Step Detector was unavailable or not registered; choose accelerometer mode")
        return detector.timestamp_ns.to_numpy(), "step_detector"
    accel = events[events.sensor_type == "accelerometer"]
    if len(accel) < 25:
        raise RecordingError("Accelerometer fallback requires at least 25 samples")
    times = (accel.timestamp_ns.to_numpy() - accel.timestamp_ns.iloc[0]).astype(float) / 1e9
    intervals = np.diff(times)
    if np.median(intervals) > 0.05 or intervals.max() > 0.25:
        raise RecordingError("Accelerometer fallback requires >=20 Hz and no gaps >0.25 seconds")
    # Resample irregular arrivals to 50 Hz; filter magnitude rather than a pose-sensitive axis.
    grid = np.arange(0, times[-1] + 1e-9, 0.02)
    if len(grid) < 50:
        raise RecordingError("Accelerometer fallback requires at least one second of data")
    magnitude = np.linalg.norm(accel[["value_0", "value_1", "value_2"]].to_numpy(), axis=1)
    uniform = np.interp(grid, times, magnitude)
    filtered = sosfiltfilt(butter(2, [0.7, 3.0], btype="bandpass", fs=50, output="sos"), uniform)
    peaks, _ = find_peaks(filtered, prominence=prominence, distance=15)
    timestamps = accel.timestamp_ns.iloc[0] + np.rint(grid[peaks] * 1e9).astype(np.int64)
    return np.asarray(timestamps), "accelerometer"


def integrate_steps(step_ns, headings, step_length=0.7, origin_ns=0, step_lengths=None):
    if not np.isfinite(step_length) or step_length <= 0:
        raise RecordingError("step_length must be positive and finite")
    timestamps = np.asarray(step_ns, dtype=np.int64)
    angles = np.asarray(headings, dtype=float)
    if len(timestamps) != len(angles) or not np.isfinite(angles).all():
        raise RecordingError("Every step must have a finite heading")
    if len(timestamps) and (np.any(np.diff(timestamps) <= 0) or timestamps[0] < origin_ns):
        raise RecordingError("Step timestamps must increase and follow the session start")
    lengths = np.full(len(timestamps), step_length) if step_lengths is None else np.asarray(step_lengths, dtype=float)
    if lengths.shape != angles.shape or not np.isfinite(lengths).all() or np.any(lengths <= 0):
        raise RecordingError("Every step must have a positive finite length")
    east = np.r_[0., np.cumsum(lengths * np.sin(angles))]
    north = np.r_[0., np.cumsum(lengths * np.cos(angles))]
    return pd.DataFrame({"timestamp_ns": np.r_[np.int64(origin_ns), timestamps],
                         "elapsed_s": np.r_[0., (timestamps - origin_ns) / 1e9],
                         "step_index": np.arange(len(timestamps) + 1),
                         "heading_deg": np.r_[np.nan, np.degrees(angles) % 360],
                         "east_m": east, "north_m": north})


def reconstruct(recording, step_length=0.7, step_source="auto", max_heading_gap=0.5, accel_prominence=0.8,
                length_mode="fixed", step_coefficient=None, heading_offset_deg=None):
    if length_mode not in ("fixed", "auto", "recorded"):
        raise RecordingError("Unknown step length mode")
    config = recording.metadata.get("step_length", {}) if length_mode == "recorded" else {}
    if not isinstance(config, dict) or config.get("algorithm") not in (None, "fixed", "amplitude_v1"):
        raise RecordingError("Unsupported recorded step-length configuration")
    automatic = length_mode == "auto" or config.get("algorithm") == "amplitude_v1"
    if length_mode == "recorded":
        step_length = config.get("fallback_m", recording.metadata.get("live_preview", {}).get("step_length_m", step_length))
    coefficient = config.get("coefficient", 0.4) if step_coefficient is None else step_coefficient
    times, heading = rotation_headings(recording.events)
    step_ns, source = detect_steps(recording, step_source, accel_prominence)
    if heading_offset_deg is None:
        calibration = recording.metadata.get("imu_calibration", {}) if length_mode == "recorded" else {}
        heading_offset_deg = calibration.get("heading_offset_deg", 0.0)
    if not np.isfinite(heading_offset_deg) or abs(heading_offset_deg) > 180:
        raise RecordingError("Heading offset must be finite and within ±180 degrees")
    aligned = synchronize_headings(step_ns, times, heading, max_heading_gap) + np.deg2rad(heading_offset_deg)
    lengths = None
    diagnostics = {}
    if automatic:
        if __package__:
            from .step_length import estimate_lengths
        else:
            from step_length import estimate_lengths
        lengths, diagnostics = estimate_lengths(recording.events, step_ns, coefficient, step_length)
    trajectory = integrate_steps(step_ns, aligned, step_length, recording.metadata["start_elapsed_realtime_ns"], lengths)
    if automatic:
        trajectory["step_length_m"] = np.r_[np.nan, lengths]
    warnings = []
    if recording.metadata["synthetic"]:
        warnings.append("SYNTHETIC software fixture: this is not field data or evidence of navigation accuracy.")
    if not len(step_ns):
        warnings.append("No steps detected; output contains only the origin. A registered but silent Step Detector is not automatically replaced.")
    if source == "accelerometer":
        warnings.append("Heuristic accelerometer fallback: shaking and pauses may produce false/missed steps; validate against manual counts.")
    rotation = recording.events[recording.events.sensor_type == "rotation_vector"]
    if (rotation.accuracy <= 0).any():
        warnings.append("Rotation Vector includes unreliable/no-contact accuracy; heading may be invalid.")
    if len(times) > 1 and np.max(np.diff(times)) > max_heading_gap * 1e9:
        warnings.append("Orientation stream contains long gaps outside accepted step interpolations.")
    if automatic:
        warnings.append("Auto step length is a magnitude-amplitude heuristic; scale is " +
                        ("distance-calibrated" if config.get("calibration_session_id") else "UNCALIBRATED") +
                        "; no physical accuracy guarantee.")
        if diagnostics["fallback_steps"]:
            warnings.append(f"{diagnostics['fallback_steps']} steps used manual length: acceleration missing/gapped/weak.")
        if diagnostics["clipped_steps"]:
            warnings.append(f"{diagnostics['clipped_steps']} steps clipped to 0.25–1.2 m.")
    warnings.append("Phone alignment assumed; magnetic distortion and sensor fusion error are not corrected.")
    return trajectory, {"schema_version": 1, "synthetic": recording.metadata["synthetic"],
                        "session_id": recording.metadata.get("session_id"), "step_source": source,
                        "step_count": len(step_ns), "step_length_m": float(np.mean(lengths)) if automatic and len(lengths) else step_length,
                        "length_mode": "amplitude_v1" if automatic else "fixed", "length_diagnostics": diagnostics,
                        "step_coefficient": coefficient if automatic else None,
                        "distance_m": float(np.sum(lengths)) if automatic else len(step_ns) * step_length,
                        "endpoint_east_m": float(trajectory.east_m.iloc[-1]),
                        "endpoint_north_m": float(trajectory.north_m.iloc[-1]),
                        "max_heading_gap_s": max_heading_gap, "accel_prominence_m_s2": accel_prominence,
                        "sensor_event_counts": recording.events.sensor_type.value_counts().to_dict(),
                        "coordinate_frame": "east_north_up_calibrated" if heading_offset_deg else "east_north_up_magnetic",
                        "heading_offset_deg": heading_offset_deg, "warnings": warnings}
