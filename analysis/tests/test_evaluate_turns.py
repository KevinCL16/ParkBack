from dataclasses import replace
from types import SimpleNamespace

import numpy as np
import pytest

from analysis.evaluate_turns import (CLASSES, Label, check_labels, evaluate, feature_frames, fit_classifier,
                                     model_predict, read_labels, rule_predict, score)
from analysis.make_synthetic import create_fixture
from analysis.pdr import RecordingError, load_recording


def label(session="field", group="route", split="train", kind="straight", start=1.0, end=2.0):
    return Label(session, group, split, kind, start, end, "observer", "software test input")


def metadata_stub(synthetic=False, link=None):
    return SimpleNamespace(metadata=dict(synthetic=synthetic, duration_ns=15_000_000_000,
                                         return_reference_session_id=link))


def test_readiness_requires_reviewed_real_labels_and_minimum_counts(tmp_path):
    empty = evaluate([], {})
    assert empty["status"] == "insufficient_confirmed_events" and "model" not in empty
    assert empty["eligible_event_shortfall"]["train"] == dict.fromkeys(CLASSES, 8)
    assert empty["eligible_event_shortfall"]["holdout"] == dict.fromkeys(CLASSES, 4)
    with pytest.raises(RecordingError, match="real recording"):
        check_labels([label()], {"field": metadata_stub(synthetic=True)})
    labels = tmp_path / "labels.csv"
    labels.write_text("session_id,route_group,partition,label,start_s,end_s,source,evidence\n"
                      "field,route,train,left,1,2,gps,gps audit\n", encoding="utf8")
    with pytest.raises(RecordingError, match="independently reviewed"):
        read_labels(labels)


def test_related_sessions_cannot_cross_groups_or_partitions():
    recordings = {"field": metadata_stub(), "linked": metadata_stub(link="field")}
    with pytest.raises(RecordingError, match="crosses train and holdout"):
        check_labels([label(), label("linked", split="holdout")], recordings)
    with pytest.raises(RecordingError, match="same route group"):
        check_labels([label(), label("linked", group="other", split="holdout")], recordings)
    with pytest.raises(RecordingError, match="Overlapping"):
        check_labels([label(), replace(label(), start_s=1.5, end_s=3.0)], recordings)


def test_causal_gyro_features_follow_android_clockwise_sign_on_software_fixture(tmp_path):
    recording = load_recording(create_fixture(tmp_path / "software-only.zip"))
    times, values = feature_frames(recording)
    labels = rule_predict(values)
    assert 0 not in times and times.min() >= 0.6
    assert (labels == 2).sum() >= 3
    assert set(labels) == {0, 2}
    assert times[labels == 2].min() > 6.55


def test_fit_predict_and_event_metrics_on_constructed_feature_arrays():
    classes = np.repeat(np.arange(3), 4)
    samples = np.column_stack([np.repeat([0.0, -1.0, 1.0], 4), np.repeat([0.2, 1.1, 1.1], 4),
                               np.zeros(12), np.ones(12)])
    fit = fit_classifier(samples, classes, np.ones(len(samples)))
    result = model_predict(samples, fit)
    np.testing.assert_array_equal(result, classes)
    times = 1.0 + np.arange(12) * 0.1
    truth = [label(kind=kind, start=1.0 + 0.4 * index, end=1.0 + 0.4 * (index + 1))
             for index, kind in enumerate(CLASSES)]
    metrics = score({"field": truth}, {"field": (times, samples)}, lambda data: model_predict(data, fit))
    assert metrics["confusion_matrix"] == np.eye(3, dtype=int).tolist()
    assert metrics["macro_f1"] == 1.0 and metrics["turns_matched"] == 2
    assert metrics["mean_absolute_onset_error_s"] == pytest.approx(0.0)
