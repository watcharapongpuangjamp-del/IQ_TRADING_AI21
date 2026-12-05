from datetime import datetime, timezone

import pytest

from app.hybrid.ai_signal_gateway import FeatureSet, SignalAction
from app.hybrid.directional_inference import (
    DirectionalInferenceService, PlattCalibrator,
)
from app.hybrid.training_pipeline import LogisticTrainingPipeline, TrainingExample


def test_platt_calibrator_fits_held_out_probabilities():
    probabilities = tuple(0.2 if i % 2 == 0 else 0.8 for i in range(40))
    labels = tuple(0 if i % 2 == 0 else 1 for i in range(40))
    fitted = PlattCalibrator().fit(probabilities, labels)
    assert fitted.samples == 40
    assert fitted.apply(0.8) > fitted.apply(0.2)


def test_platt_calibrator_rejects_single_class_and_small_sample():
    with pytest.raises(ValueError):
        PlattCalibrator().fit((0.2, 0.8, 0.3, 0.7), (1, 1, 1, 1))
    with pytest.raises(ValueError):
        PlattCalibrator().fit((0.2, 0.8), (0, 1))


def test_directional_inference_scores_both_actions_and_emits_hold_when_no_edge():
    examples = tuple(
        TrainingExample({"momentum": float(i % 2), "action_call": float(i % 2 == 0),
                         "action_put": float(i % 2 == 1)}, int(i % 2 == 0))
        for i in range(60)
    )
    artifact = LogisticTrainingPipeline(minimum_samples=30).train(examples)
    calibration = PlattCalibrator().fit(
        tuple(0.5 for _ in range(40)), tuple(i % 2 for i in range(40))
    )
    features = FeatureSet(
        provider="test", asset_id="EURUSD", timeframe_seconds=60,
        generated_at=datetime.now(timezone.utc), candle_count=20,
        data_quality_score=100, values={"momentum": 0.5},
    )
    service = DirectionalInferenceService(
        artifact=artifact, calibration=calibration, payout=__import__("decimal").Decimal("0.8"),
        minimum_probability_gap=0.99,
    )
    result = service.evaluate(features)
    assert result.signal.action is SignalAction.HOLD
    assert 0 <= result.call_probability <= 1
    assert 0 <= result.put_probability <= 1
