from datetime import datetime, timezone
from decimal import Decimal
from types import SimpleNamespace

import pytest

from app.hybrid.models import (
    Candle, MarketKind, OrderLifecycle, OrderSnapshot, Payout, utc_from_epoch,
)
from app.hybrid.normalizers import (
    normalize_iq_core_candle, normalize_iqair_candle,
    normalize_iqair_position, normalize_iq_core_trade_result,
)


def test_epoch_conversion_is_utc_and_unit_aware():
    assert utc_from_epoch(1_700_000_000).tzinfo == timezone.utc
    assert utc_from_epoch(1_700_000_000_000, unit="milliseconds") == utc_from_epoch(1_700_000_000)


def test_iqair_candle_normalization():
    candle = normalize_iqair_candle({
        "asset_id": 1, "timeframe": 60, "open": 1.1, "close": 1.3,
        "min": 1.0, "max": 1.4, "bid": 1.2, "ask": 1.21,
        "volume": 12, "from_ts": 1_700_000_000,
    })
    assert candle.provider == "iqair==1.0.0"
    assert candle.timestamp.tzinfo == timezone.utc
    assert candle.high == Decimal("1.4")


def test_iq_core_candle_normalization_uses_explicit_utc():
    raw = SimpleNamespace(
        from_time=datetime(2023, 11, 14, 22, 13, 20, tzinfo=timezone.utc),
        open=1, high=2, low=0.5, close=1.5, volume=3, bid=1.4, ask=1.6,
    )
    candle = normalize_iq_core_candle(raw, asset_id="2", timeframe_seconds=60)
    assert candle.timestamp == raw.from_time
    assert candle.timestamp.tzinfo == timezone.utc


def test_invalid_ohlc_is_rejected():
    with pytest.raises(ValueError, match="high"):
        Candle("test", "1", 60, datetime.now(timezone.utc),
               Decimal("2"), Decimal("1"), Decimal("0"), Decimal("2"))


def test_iqair_position_lifecycle_mapping():
    raw = SimpleNamespace(
        state="closed", close_reason="win", order_id=42, asset_id=3,
        instrument_type="turbo-option", amount=10, side="call",
        open_time=1_700_000_000, pnl=8, pnl_net=8,
    )
    order = normalize_iqair_position(raw)
    assert order.lifecycle == OrderLifecycle.WON
    assert order.is_terminal
    assert order.order_id == "42"


def test_iq_core_trade_result_completed_state():
    raw = SimpleNamespace(
        result="draw", id=9, invest=5, open_time=1_700_000_000_000,
        close_time=1_700_000_060_000, pnl=0, status="closed",
    )
    order = normalize_iq_core_trade_result(raw, asset_id="4", market_kind=MarketKind.BINARY)
    assert order.lifecycle == OrderLifecycle.DRAW
    assert order.is_terminal


def test_payout_requires_timezone_and_nonnegative_rate():
    Payout("iq-core", "1", MarketKind.BINARY, 60, Decimal("85"),
           datetime.now(timezone.utc))
    with pytest.raises(ValueError):
        Payout("iq-core", "1", MarketKind.BINARY, 60, Decimal("-1"),
               datetime.now(timezone.utc))
