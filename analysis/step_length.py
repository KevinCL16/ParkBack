"""amplitude_v1: matches the phone's trailing-window heuristic, not a trained gait model."""
import numpy as np


def estimate_lengths(events, step_ns, coefficient=0.4, fallback_m=0.7):
    coefficient = float(coefficient)
    fallback_m = float(fallback_m)
    if not np.isfinite(coefficient) or not 0.1 <= coefficient <= 1.2:
        raise ValueError("Step coefficient must be finite and within 0.1–1.2")
    if not np.isfinite(fallback_m) or fallback_m <= 0:
        raise ValueError("Fallback step length must be positive and finite")
    acceleration = events[events.sensor_type == "accelerometer"].sort_values("timestamp_ns")
    times = acceleration.timestamp_ns.to_numpy(dtype=np.int64)
    values = acceleration[["value_0", "value_1", "value_2"]].to_numpy(dtype=float)
    magnitudes = np.linalg.norm(values, axis=1)
    lengths = []
    fallbacks = clipped = 0
    for step in np.asarray(step_ns, dtype=np.int64):
        left = np.searchsorted(times, step - np.int64(800_000_000), side="left")
        right = np.searchsorted(times, step, side="right")
        window = times[left:right]
        if (len(window) < 8 or window[-1] - window[0] < 250_000_000
                or step - window[-1] > 100_000_000
                or np.any(np.diff(window) > 100_000_000)):
            lengths.append(fallback_m)
            fallbacks += 1
            continue
        ordered = np.sort(magnitudes[left:right])
        amplitude = ordered[int((len(ordered)-1)*0.95)] - ordered[int((len(ordered)-1)*0.05)]
        if not np.isfinite(amplitude) or amplitude < 0.1:
            lengths.append(fallback_m)
            fallbacks += 1
            continue
        raw = coefficient * amplitude**0.25
        lengths.append(float(np.clip(raw, 0.25, 1.2)))
        clipped += int(not 0.25 <= raw <= 1.2)
    return np.asarray(lengths, dtype=float), {"fallback_steps": fallbacks, "clipped_steps": clipped}
