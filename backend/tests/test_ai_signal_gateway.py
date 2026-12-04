from dataclasses import replace
from datetime import datetime, timezone, timedelta

import pytest

from app.hybrid.ai_signal_gateway import (
    AISignal, FeatureBuilder, SignalAction, SignalDecision, SignalGateway,
)
from app.hybrid.market_data_pipeline import MarketDataPipeline
from app.hybrid.models import Candle
from test_hybrid_market_data_pipeline import make_candles, NOW


def test_feature_builder_creates_deterministic_features_from_eligible_data():
    batch = MarketDataPipeline().ingest(make_candles(), now=NOW)
    features = FeatureBuilder().build(batch)
    assert features.asset_id == "76"
    assert features.candle_count == 25
    assert features.data_quality_score == 100
    assert "realized_volatility_5" in features.values
    assert "momentum_5" in features.values


def test_feature_builder_blocks_bad_market_data():
    batch = MarketDataPipeline().ingest(make_candles(5), now=NOW)
    with pytest.raises(PermissionError, match="quality gate"):
        FeatureBuilder().build(batch)


def valid_signal(features):
    return AISignal(
        provider=features.provider, asset_id=features.asset_id,
        timeframe_seconds=features.timeframe_seconds,
        action=SignalAction.CALL, confidence=0.8,
        generated_at=NOW, expires_at=NOW + timedelta(seconds=60),
        model_id="baseline-test-model",
    )


def test_gateway_accepts_matching_fresh_signal():
    features = FeatureBuilder().build(MarketDataPipeline().ingest(make_candles(), now=NOW))
    result = SignalGateway().validate(valid_signal(features), features, now=NOW + timedelta(seconds=1))
    assert result.decision == SignalDecision.ACCEPTED
    assert result.reasons == ()


def test_gateway_rejects_asset_timeframe_and_provider_mismatch():
    features = FeatureBuilder().build(MarketDataPipeline().ingest(make_candles(), now=NOW))
    signal = replace(valid_signal(features), asset_id="EURUSD", timeframe_seconds=300, provider="iqair")
    result = SignalGateway().validate(signal, features, now=NOW)
    assert result.decision == SignalDecision.REJECTED
    assert {"ASSET_MISMATCH", "TIMEFRAME_MISMATCH", "PROVIDER_MISMATCH"} <= set(result.reasons)


def test_gateway_rejects_stale_low_confidence_and_expired_signal():
    features = FeatureBuilder().build(MarketDataPipeline().ingest(make_candles(), now=NOW))
    signal = replace(valid_signal(features), confidence=0.4, generated_at=NOW - timedelta(seconds=60),
                     expires_at=NOW - timedelta(seconds=1))
    result = SignalGateway().validate(signal, features, now=NOW)
    assert result.decision == SignalDecision.REJECTED
    assert {"LOW_CONFIDENCE", "STALE_SIGNAL", "EXPIRED_SIGNAL"} <= set(result.reasons)


def test_hold_signal_can_be_low_confidence_but_must_match_context():
    features = FeatureBuilder().build(MarketDataPipeline().ingest(make_candles(), now=NOW))
    signal = replace(valid_signal(features), action=SignalAction.HOLD, confidence=0.1)
    result = SignalGateway().validate(signal, features, now=NOW)
    assert result.decision == SignalDecision.ACCEPTED
