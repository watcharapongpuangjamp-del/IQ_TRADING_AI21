from dataclasses import replace
from datetime import datetime, timezone, timedelta
from decimal import Decimal

from app.hybrid.models import Candle
from app.hybrid.market_data_pipeline import CandleCache, MarketDataPipeline


NOW = datetime(2026, 12, 4, 12, 0, tzinfo=timezone.utc)


def make_candles(count=25, *, start=NOW - timedelta(minutes=24), step=60):
    rows = []
    for i in range(count):
        price = Decimal("1.1000") + Decimal(i) / Decimal("10000")
        rows.append(Candle(
            provider="iq-core==1.0.11", asset_id="76", timeframe_seconds=60,
            timestamp=start + timedelta(seconds=i * step),
            open=price, high=price + Decimal("0.0002"),
            low=price - Decimal("0.0002"), close=price + Decimal("0.0001"),
            volume=Decimal("10"),
        ))
    return rows


def test_pipeline_accepts_clean_series_and_caches_it():
    pipeline = MarketDataPipeline(minimum_candles=20)
    batch = pipeline.ingest(make_candles(), now=NOW)
    assert batch.strategy_eligible
    assert batch.quality.score == 100
    assert len(batch.candles) == 25
    assert len(pipeline.cache.get("iq-core==1.0.11", "76", 60)) == 25


def test_duplicate_candles_are_deduplicated():
    rows = make_candles()
    batch = MarketDataPipeline(minimum_candles=20).ingest(rows + [rows[-1]], now=NOW)
    assert len(batch.candles) == 25
    assert batch.quality.duplicate_count == 1
    assert "DUPLICATE_CANDLES" in batch.quality.reasons


def test_gap_blocks_strategy_without_misclassifying_old_lookback_as_stale():
    rows = make_candles(10, start=NOW - timedelta(minutes=29))
    rows += make_candles(15, start=NOW - timedelta(minutes=14))
    batch = MarketDataPipeline(minimum_candles=20).ingest(rows, now=NOW)
    assert not batch.strategy_eligible
    assert "MISSING_CANDLES" in batch.quality.reasons
    assert "STALE_CANDLE" not in batch.quality.reasons


def test_stale_latest_candle_blocks_strategy():
    rows = make_candles(start=NOW - timedelta(minutes=30))
    batch = MarketDataPipeline(minimum_candles=20).ingest(rows, now=NOW)
    assert not batch.strategy_eligible
    assert "STALE_CANDLE" in batch.quality.reasons


def test_insufficient_history_blocks_strategy():
    batch = MarketDataPipeline(minimum_candles=20).ingest(make_candles(5), now=NOW)
    assert not batch.strategy_eligible
    assert "INSUFFICIENT_HISTORY" in batch.quality.reasons


def test_mixed_assets_are_rejected():
    rows = make_candles()
    other = replace(rows[0], asset_id="EURUSD")
    batch = MarketDataPipeline().ingest(rows + [other], now=NOW)
    assert not batch.strategy_eligible
    assert "MIXED_SERIES" in batch.quality.reasons


def test_cache_is_bounded_and_deduplicates_by_timestamp():
    cache = CandleCache(max_candles_per_key=5)
    rows = make_candles(8)
    assert cache.put_many(rows) == 8
    assert len(cache.get("iq-core==1.0.11", "76", 60, limit=20)) == 5
    assert cache.put_many(rows[-1:]) == 0
