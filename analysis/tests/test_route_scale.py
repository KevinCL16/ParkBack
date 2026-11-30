import numpy as np

from analysis.evaluate_local_return import distance_along
from analysis.evaluate_route_scale import calibrate


def stepped(vertices):
    parts = [np.linspace(start, end, 33)[:-1] for start, end in zip(vertices, vertices[1:])]
    return np.r_[np.concatenate(parts), vertices[-1]]


def test_distance_update_affects_only_steps_after_a_confirmed_bend():
    reference = stepped(np.array([0, 16j, 16+16j, 16+32j, 32+32j, 32+48j]))
    raw = reference * 1.06
    corrected, stats = calibrate(reference, raw, raw)

    assert len(stats["matched_bends"]) == 4
    assert stats["adjusted_steps"] > 0
    first = stats["updates"][0]["apply_after_m"]
    untouched = distance_along(raw) <= first
    np.testing.assert_allclose(corrected[untouched], raw[untouched], atol=1e-12)
    assert abs(corrected[-1]-reference[-1]) < abs(raw[-1]-reference[-1])


def test_one_bend_cannot_change_the_distance_scale():
    reference = stepped(np.array([0, 16j, 16+16j]))
    raw = reference * 1.06
    corrected, stats = calibrate(reference, raw, raw)

    assert len(stats["matched_bends"]) == 1 and stats["updates"] == []
    np.testing.assert_array_equal(corrected, raw)
