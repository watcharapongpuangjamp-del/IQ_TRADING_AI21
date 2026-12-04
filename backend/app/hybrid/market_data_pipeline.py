"""Validated, bounded in-memory candle cache and data-quality gate."""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
from threading import RLock
from typing import Iterable

from .models import Candle


@dataclass(frozen=True, slots=True)
class CandleQuality:
    score: int
    accepted: bool
    reasons: tuple[str, ...]
    duplicate_count: int
    gap_count: int


@dataclass(frozen=True, slots=True)
class MarketDataBatch:
    candles: tuple[Candle, ...]
    quality: CandleQuality
    generated_at: datetime

    @property
    def strategy_eligible(self) -> bool:
        return self.quality.accepted


class CandleCache:
    """Thread-safe bounded cache keyed by provider, asset and timeframe."""

    def __init__(self, *, max_candles_per_key: int = 2000) -> None:
        if max_candles_per_key < 2:
            raise ValueError("max_candles_per_key must be at least 2")
        self.max_candles_per_key = max_candles_per_key
        self._lock = RLock()
        self._items: dict[tuple[str, str, int], dict[datetime, Candle]] = {}

    def put_many(self, candles: Iterable[Candle]) -> int:
        inserted = 0
        with self._lock:
            for candle in candles:
                stamp = candle.timestamp.astimezone(timezone.utc)
                key = (candle.provider, candle.asset_id, candle.timeframe_seconds)
                bucket = self._items.setdefault(key, {})
                if stamp not in bucket:
                    inserted += 1
                bucket[stamp] = candle
                if len(bucket) > self.max_candles_per_key:
                    oldest = sorted(bucket)[:len(bucket) - self.max_candles_per_key]
                    for old_stamp in oldest:
                        del bucket[old_stamp]
        return inserted

    def get(self, provider: str, asset_id: str, timeframe_seconds: int, *, limit: int = 500) -> tuple[Candle, ...]:
        if limit < 1:
            raise ValueError("limit must be positive")
        key = (provider, asset_id, timeframe_seconds)
        with self._lock:
            rows = self._items.get(key, {})
            return tuple(rows[k] for k in sorted(rows)[-limit:])

    def clear(self) -> None:
        with self._lock:
            self._items.clear()


class MarketDataPipeline:
    def __init__(
        self, *, cache: CandleCache | None = None,
        stale_after_seconds: int = 120, minimum_candles: int = 20,
        minimum_quality_score: int = 90,
    ) -> None:
        if stale_after_seconds <= 0:
            raise ValueError("stale_after_seconds must be positive")
        if minimum_candles < 2:
            raise ValueError("minimum_candles must be at least 2")
        if not 0 <= minimum_quality_score <= 100:
            raise ValueError("minimum_quality_score must be between 0 and 100")
        self.cache = cache or CandleCache()
        self.stale_after_seconds = stale_after_seconds
        self.minimum_candles = minimum_candles
        self.minimum_quality_score = minimum_quality_score

    def ingest(self, candles: Iterable[Candle], *, now: datetime | None = None) -> MarketDataBatch:
        observed = now or datetime.now(timezone.utc)
        if observed.tzinfo is None:
            raise ValueError("now must be timezone-aware")
        observed = observed.astimezone(timezone.utc)
        incoming = list(candles)
        reasons: list[str] = []
        if not incoming:
            return MarketDataBatch((), CandleQuality(0, False, ("NO_DATA",), 0, 0), observed)

        groups = {(c.provider, c.asset_id, c.timeframe_seconds) for c in incoming}
        if len(groups) != 1:
            return MarketDataBatch((), CandleQuality(0, False, ("MIXED_SERIES",), 0, 0), observed)

        seen: dict[datetime, Candle] = {}
        duplicates = 0
        for candle in incoming:
            stamp = candle.timestamp
            if stamp.tzinfo is None:
                reasons.append("NAIVE_TIMESTAMP")
                continue
            stamp = stamp.astimezone(timezone.utc)
            if stamp > observed:
                reasons.append("FUTURE_TIMESTAMP")
                continue
            values = (candle.open, candle.high, candle.low, candle.close)
            if not all(value.is_finite() for value in values):
                reasons.append("NON_FINITE_PRICE")
                continue
            if candle.high < max(candle.open, candle.close, candle.low) or candle.low > min(candle.open, candle.close, candle.high):
                reasons.append("INVALID_OHLC")
                continue
            if stamp in seen:
                duplicates += 1
            seen[stamp] = candle

        ordered = tuple(seen[k] for k in sorted(seen))
        gap_count = 0
        if len(ordered) > 1:
            expected = ordered[0].timeframe_seconds
            for left, right in zip(ordered, ordered[1:]):
                delta = (right.timestamp.astimezone(timezone.utc) - left.timestamp.astimezone(timezone.utc)).total_seconds()
                if delta <= 0:
                    reasons.append("NON_MONOTONIC_TIME")
                elif delta > expected * 1.5:
                    gap_count += max(1, round(delta / expected) - 1)

        # Freshness is a property of the newest candle, not every historical
        # candle in a perfectly valid lookback window.
        if ordered:
            latest_age = (observed - ordered[-1].timestamp.astimezone(timezone.utc)).total_seconds()
            if latest_age > self.stale_after_seconds:
                reasons.append("STALE_CANDLE")
        if duplicates:
            reasons.append("DUPLICATE_CANDLES")
        if gap_count:
            reasons.append("MISSING_CANDLES")
        if len(ordered) < self.minimum_candles:
            reasons.append("INSUFFICIENT_HISTORY")

        deductions = {
            "NAIVE_TIMESTAMP": 100, "FUTURE_TIMESTAMP": 100,
            "INVALID_OHLC": 100, "NON_FINITE_PRICE": 100,
            "NON_MONOTONIC_TIME": 100, "STALE_CANDLE": 50,
            "MISSING_CANDLES": min(40, gap_count * 5),
            "DUPLICATE_CANDLES": min(20, duplicates * 2),
            "INSUFFICIENT_HISTORY": 20,
        }
        score = max(0, 100 - sum(deductions.get(reason, 0) for reason in set(reasons)))
        fatal = any(reason in reasons for reason in (
            "NAIVE_TIMESTAMP", "FUTURE_TIMESTAMP", "INVALID_OHLC",
            "NON_FINITE_PRICE", "NON_MONOTONIC_TIME",
        ))
        accepted = not fatal and score >= self.minimum_quality_score and len(ordered) >= self.minimum_candles
        if not accepted:
            reasons.append("STRATEGY_BLOCKED")

        self.cache.put_many(ordered)
        return MarketDataBatch(
            ordered,
            CandleQuality(score, accepted, tuple(dict.fromkeys(reasons)), duplicates, gap_count),
            observed,
        )

    def cached_batch(self, provider: str, asset_id: str, timeframe_seconds: int, *, limit: int = 500, now: datetime | None = None) -> MarketDataBatch:
        return self.ingest(self.cache.get(provider, asset_id, timeframe_seconds, limit=limit), now=now)
