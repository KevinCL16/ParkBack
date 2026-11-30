import pandas as pd
import pytest

from analysis.check_live_return import check_return
from analysis.pdr import Recording, RecordingError


ORIGIN = 9_876_543_210_123_456


def fixture_pair(annotations, trace=None):
    df = pd.DataFrame([(ORIGIN + round(t * 1e9), "annotation", name) for t, name in annotations],
                      columns=["timestamp_ns", "sensor_type", "annotation"])
    outbound = Recording(df.iloc[:0], dict(session_id="SYNTHETIC-OUT", field_test="G-out", synthetic=True))
    metadata = dict(session_id="SYNTHETIC-RETURN", return_reference_session_id="SYNTHETIC-OUT",
                    field_test="G-return", synthetic=True, start_elapsed_realtime_ns=ORIGIN,
                    end_elapsed_realtime_ns=ORIGIN + 20_000_000_000)
    if trace is not None:
        metadata["navigation_ui_trace"] = trace
    return outbound, Recording(df, metadata)


def test_old_recordings_do_not_claim_zero_actual_arrival_cues():
    report = check_return(*fixture_pair([(10, "stationary")]))

    assert report["status"] == "ui_trace_absent"
    assert "near_car_onsets_before_arrival" not in report


def test_real_time_mark_and_direction_report_with_software_only_input():
    annotations = [(1, "nav_ui:left"), (2, "turn_left"), (4, "nav_ui:right"), (5, "turn_right"),
                   (8, "nav_ui:near_car"), (10, "stationary"), (12, "nav_ui:continue")]
    info = dict(schema_version=1, source="android_return_ui_updates", update_count=41, transition_count=4,
                first_update_ns=ORIGIN + 1_000_000_000, last_update_ns=ORIGIN + 14_000_000_000)
    outbound, returned = fixture_pair(annotations, info)
    report = check_return(outbound, returned)

    assert report["synthetic"] and report["status"] == "ui_trace_present"
    assert report["near_car_onsets_before_arrival"] == 1
    assert report["cue_at_arrival"] == "near_car"
    assert report["observed_turn_marks"] == [dict(mark_s=2, observed="left", cue_at_mark="left"),
                                              dict(mark_s=5, observed="right", cue_at_mark="right")]
    assert report["cue_intervals"][-1] == dict(cue="continue", start_s=12, end_s=14)

    returned.metadata["navigation_ui_trace"]["transition_count"] = 7
    with pytest.raises(RecordingError, match="counts disagree"):
        check_return(outbound, returned)


def test_requires_the_recordings_linked_outbound():
    outbound, returned = fixture_pair([(10, "stationary")])
    returned.metadata["return_reference_session_id"] = "other"
    with pytest.raises(RecordingError, match="linked"):
        check_return(outbound, returned)
