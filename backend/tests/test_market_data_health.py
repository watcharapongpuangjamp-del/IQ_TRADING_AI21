from datetime import datetime, timezone, timedelta
from types import SimpleNamespace

import pytest

from app.hybrid.market_data_health import MarketDataHealthMonitor, MarketDataState


NOW = datetime(2026, 12, 4, 12, 0, tzinfo=timezone.utc)


def test_disconnected_takes_precedence():
    result = MarketDataHealthMonitor().evaluate(
        connected=False, candles=[], now=NOW, api_error="ignored"
    )
    assert result.state == MarketDataState.CONNECTION_LOST


def test_api_error_is_distinct_from_no_data():
    monitor = MarketDataHealthMonitor()
    assert monitor.evaluate(connected=True, candles=[], now=NOW).state == MarketDataState.NO_DATA
    assert monitor.evaluate(
        connected=True, candles=[], now=NOW, api_error="rate limited"
    ).state == MarketDataState.API_ERROR


def test_fresh_and_stale_candles_are_distinguished():
    monitor = MarketDataHealthMonitor(stale_after_seconds=60)
    fresh = [SimpleNamespace(timestamp=NOW - timedelta(seconds=10))]
    stale = [SimpleNamespace(timestamp=NOW - timedelta(seconds=61))]
    assert monitor.evaluate(connected=True, candles=fresh, now=NOW).state == MarketDataState.DATA_AVAILABLE
    assert monitor.evaluate(connected=True, candles=stale, now=NOW).state == MarketDataState.STALE_DATA


def test_naive_and_future_timestamps_fail_closed():
    monitor = MarketDataHealthMonitor()
    naive = [SimpleNamespace(timestamp=datetime(2026, 12, 4, 12, 0))]
    future = [SimpleNamespace(timestamp=NOW + timedelta(seconds=1))]
    assert monitor.evaluate(connected=True, candles=naive, now=NOW).state == MarketDataState.API_ERROR
    assert monitor.evaluate(connected=True, candles=future, now=NOW).state == MarketDataState.API_ERROR


def test_monitor_requires_positive_stale_threshold():
    with pytest.raises(ValueError):
        MarketDataHealthMonitor(stale_after_seconds=0)
