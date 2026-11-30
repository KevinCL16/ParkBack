import numpy as np

from analysis.evaluate_magnetic_return import correct


def test_distinct_repeatable_field_corrects_lateral_drift_using_only_current_prefix():
    walked = np.arange(0., 100.5, .5)
    reference = walked.astype(complex)
    observed = reference + 2j * np.minimum(1., walked / 40.)
    rng = np.random.default_rng(7)
    features = rng.normal(0., 8., (len(walked), 2)) + [41., 22.]
    full, stats = correct(reference, features, observed, features)
    assert stats["committed_windows"] > 0
    assert abs(full[-1] - reference[-1]) < .8
    prefix, _ = correct(reference, features, observed[:121], features[:121])
    np.testing.assert_array_equal(full[:121], prefix)


def test_flat_and_missing_field_leave_the_inertial_path_unchanged():
    positions = np.arange(70.).astype(complex)
    observed = positions + 2j
    for features in (np.tile([41., 22.], (70, 1)), np.full((70, 2), np.nan)):
        fixed, stats = correct(positions, features, observed, features)
        np.testing.assert_array_equal(fixed, observed)
        assert stats["committed_windows"] == 0
        assert stats["adjusted_steps"] == 0
