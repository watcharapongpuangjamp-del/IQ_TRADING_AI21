import pytest

from app.hybrid.model_drift import ModelDriftMonitor


def test_drift_monitor_detects_shifted_feature_distribution():
    baseline = [{"momentum": float(i % 5), "volatility": float(i % 3)} for i in range(60)]
    current = [{"momentum": float(30 + i % 5), "volatility": float(i % 3)} for i in range(60)]
    report = ModelDriftMonitor(minimum_samples=30).evaluate(baseline, current)
    assert report.drift_detected
    assert "momentum" in report.reasons[0]
    assert not next(item for item in report.features if item.feature == "volatility").drifted


def test_drift_monitor_accepts_similar_windows():
    baseline = [{"x": float(i % 7)} for i in range(60)]
    current = [{"x": float(i % 7)} for i in range(60)]
    report = ModelDriftMonitor(minimum_samples=30).evaluate(baseline, current)
    assert not report.drift_detected


def test_drift_monitor_fails_closed_on_bad_windows():
    monitor = ModelDriftMonitor(minimum_samples=10)
    with pytest.raises(ValueError):
        monitor.evaluate([{"x": 1.0}], [{"x": 1.0}])
    with pytest.raises(ValueError):
        monitor.evaluate([{"x": 1.0} for _ in range(10)],
                         [{"y": 1.0} for _ in range(10)])
    with pytest.raises(ValueError):
        monitor.evaluate([{"x": 1.0} for _ in range(10)],
                         [{"x": float("nan")} for _ in range(10)])
