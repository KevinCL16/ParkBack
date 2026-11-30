import numpy as np
import pytest

from analysis.check_exit_alignment import compare


@pytest.mark.parametrize("clockwise", [-15.0, 15.0])
def test_recovers_known_signed_rotation_without_changing_step_distances(clockwise):
    matched = np.r_[1j * np.arange(11), 10j + np.arange(1, 11)]
    outbound = matched[::-1] - matched[-1]
    turned = matched * np.exp(-1j * np.deg2rad(clockwise))
    result = compare(outbound, turned, restart_gap_s=5.0)

    assert result["applied_clockwise_deg"] == pytest.approx(-clockwise)
    assert result["raw_endpoint_m"] > 1.0
    assert result["aligned_endpoint_m"] == pytest.approx(0.0, abs=1e-12)
    assert result["aligned_route_agreement_rmse_m"] == pytest.approx(0.0, abs=1e-12)


@pytest.mark.parametrize(("clockwise", "gap", "reason"), [
    (15.0, 20.0, "restart_gap"),
    (40.0, 5.0, "offset_too_large"),
    (2.0, 5.0, "offset_too_small"),
])
def test_rejected_alignment_leaves_the_original_path(clockwise, gap, reason):
    matched = np.arange(21) * 1j
    outbound = matched[::-1] - matched[-1]
    turned = matched * np.exp(-1j * np.deg2rad(clockwise))
    result = compare(outbound, turned, restart_gap_s=gap)

    assert result["gate"] == reason
    assert result["aligned_endpoint_m"] == result["raw_endpoint_m"]


def test_turn_inside_the_exit_window_prevents_alignment():
    matched = np.r_[np.arange(3), 2 + 1j * np.arange(1, 19)]
    result = compare(matched[::-1] - matched[-1], matched, restart_gap_s=5.0)

    assert result["gate"] == "unstable_exit_window"
    assert result["candidate_clockwise_deg"] is None
