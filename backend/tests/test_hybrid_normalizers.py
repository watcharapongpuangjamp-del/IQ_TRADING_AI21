from datetime import datetime, timezone, timedelta
from decimal import Decimal
from types import SimpleNamespace
from enum import Enum

import pytest

from app.hybrid.models import Candle, MarketKind, OrderLifecycle, Payout, utc_from_epoch
from app.hybrid.normalizers import (
    normalize_iq_core_asset, normalize_iq_core_candle, normalize_iqair_candle,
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


def test_iq_core_naive_candle_uses_configured_source_timezone():
    raw = SimpleNamespace(
        from_time=datetime(2023, 11, 15, 5, 13, 20),
        open=1, high=2, low=0.5, close=1.5, volume=3, bid=1.4, ask=1.6,
    )
    source_tz = timezone(timedelta(hours=7))
    candle = normalize_iq_core_candle(
        raw, asset_id="2", timeframe_seconds=60, naive_timezone=source_tz
    )
    assert candle.timestamp == datetime(2023, 11, 14, 22, 13, 20, tzinfo=timezone.utc)


def test_iq_core_aware_candle_is_converted_to_utc():
    raw = SimpleNamespace(
        from_time=datetime(2023, 11, 14, 23, 13, 20, tzinfo=timezone(timedelta(hours=1))),
        open=1, high=2, low=0.5, close=1.5, volume=3, bid=1.4, ask=1.6,
    )
    candle = normalize_iq_core_candle(raw, asset_id="2", timeframe_seconds=60)
    assert candle.timestamp == datetime(2023, 11, 14, 22, 13, 20, tzinfo=timezone.utc)


def test_iq_core_asset_normalization():
    class Kind(Enum):
        BINARY = "binary-option"
    raw = SimpleNamespace(
        id=7, symbol="EURUSD", name="EUR/USD", type=[Kind.BINARY],
        is_open=True, is_enabled=True,
    )
    asset = normalize_iq_core_asset(raw)
    assert asset.provider_id == "7"
    assert asset.symbol == "EURUSD"
    assert asset.market_kind == MarketKind.BINARY
    assert asset.is_open and asset.is_enabled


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
