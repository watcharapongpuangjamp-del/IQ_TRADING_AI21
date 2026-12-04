from dataclasses import replace
from datetime import datetime, timezone, timedelta
from decimal import Decimal

import pytest

from app.hybrid.ai_signal_gateway import (
    AISignal, FeatureBuilder, SignalAction, SignalDecision, SignalGateway,
)
from app.hybrid.market_data_pipeline import MarketDataPipeline
from app.hybrid.models import Candle


NOW = datetime(2026, 12, 4, 12, 0, tzinfo=timezone.utc)


def make_candles(count=25):
    start = NOW - timedelta(minutes=count - 1)
    rows = []
    for i in range(count):
        price = Decimal("1.1000") + Decimal(i) / Decimal("10000")
        rows.append(Candle(
            provider="iq-core==1.0.11", asset_id="76", timeframe_seconds=60,
            timestamp=start + timedelta(minutes=i), open=price,
            high=price + Decimal("0.0002"), low=price - Decimal("0.0002"),
            close=price + Decimal("0.0001"), volume=Decimal("10"),
        ))
    return rows


def eligible_features():
    batch = MarketDataPipeline().ingest(make_candles(), now=NOW)
    return FeatureBuilder().build(batch)


def valid_signal(features):
    return AISignal(
        provider=features.provider, asset_id=features.asset_id,
        timeframe_seconds=features.timeframe_seconds, action=SignalAction.CALL,
        confidence=0.8, generated_at=NOW, expires_at=NOW + timedelta(seconds=60),
        model_id="baseline-test-model",
    )


def test_feature_builder_creates_deterministic_features():
    features = eligible_features()
    assert features.asset_id == "76"
    assert features.candle_count == 25
    assert features.data_quality_score == 100
    assert "realized_volatility_5" in features.values
    assert "momentum_5" in features.values


def test_feature_builder_blocks_bad_market_data():
    batch = MarketDataPipeline().ingest(make_candles(5), now=NOW)
    with pytest.raises(PermissionError, match="quality gate"):
        FeatureBuilder().build(batch)


def test_gateway_accepts_matching_fresh_signal():
    features = eligible_features()
    result = SignalGateway().validate(valid_signal(features), features, now=NOW + timedelta(seconds=1))
    assert result.decision == SignalDecision.ACCEPTED
    assert result.reasons == ()


def test_gateway_rejects_asset_timeframe_and_provider_mismatch():
    features = eligible_features()
    signal = replace(valid_signal(features), asset_id="EURUSD", timeframe_seconds=300, provider="iqair")
    result = SignalGateway().validate(signal, features, now=NOW)
    assert result.decision == SignalDecision.REJECTED
    assert {"ASSET_MISMATCH", "TIMEFRAME_MISMATCH", "PROVIDER_MISMATCH"} <= set(result.reasons)


def test_gateway_rejects_stale_low_confidence_and_expired_signal():
    features = eligible_features()
    signal = replace(
        valid_signal(features), confidence=0.4,
        generated_at=NOW - timedelta(seconds=60),
        expires_at=NOW - timedelta(seconds=1),
    )
    result = SignalGateway().validate(signal, features, now=NOW)
    assert result.decision == SignalDecision.REJECTED
    assert {"LOW_CONFIDENCE", "STALE_SIGNAL", "EXPIRED_SIGNAL"} <= set(result.reasons)


def test_hold_signal_can_be_low_confidence_but_must_match_context():
    features = eligible_features()
    signal = replace(valid_signal(features), action=SignalAction.HOLD, confidence=0.1)
    result = SignalGateway().validate(signal, features, now=NOW)
    assert result.decision == SignalDecision.ACCEPTED


def test_gateway_rejects_naive_timestamps_and_missing_model_id():
    features = eligible_features()
    signal = replace(valid_signal(features), generated_at=datetime(2026, 12, 4, 12, 0), model_id=" ")
    result = SignalGateway().validate(signal, features, now=NOW)
    assert result.decision == SignalDecision.REJECTED
    assert {"NAIVE_SIGNAL_TIMESTAMP", "MISSING_MODEL_ID"} <= set(result.reasons)



def test_gateway_rejects_stale_or_future_features():
    features = eligible_features()
    stale = replace(features, generated_at=NOW - timedelta(seconds=300))
    result = SignalGateway().validate(valid_signal(stale), stale, now=NOW)
    assert "STALE_FEATURES" in result.reasons

    future = replace(features, generated_at=NOW + timedelta(seconds=5))
    result = SignalGateway().validate(valid_signal(future), future, now=NOW)
    assert "FUTURE_FEATURES" in result.reasons


def test_gateway_rejects_signal_generated_before_its_features():
    features = eligible_features()
    signal = replace(
        valid_signal(features),
        generated_at=NOW - timedelta(seconds=1),
        expires_at=NOW + timedelta(seconds=30),
    )
    result = SignalGateway().validate(signal, features, now=NOW)
    assert "SIGNAL_PRECEDES_FEATURES" in result.reasons
