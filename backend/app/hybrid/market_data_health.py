"""Market-data freshness and availability classification."""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
from enum import Enum
from typing import Optional


class MarketDataState(str, Enum):
    CONNECTED = "CONNECTED"
    DATA_AVAILABLE = "DATA_AVAILABLE"
    NO_DATA = "NO_DATA"
    STALE_DATA = "STALE_DATA"
    API_ERROR = "API_ERROR"
    CONNECTION_LOST = "CONNECTION_LOST"


@dataclass(frozen=True, slots=True)
class MarketDataHealth:
    state: MarketDataState
    observed_at: datetime
    last_candle_at: Optional[datetime] = None
    detail: Optional[str] = None


class MarketDataHealthMonitor:
    """Classifies a market-data observation; it never fabricates candles."""

    def __init__(self, *, stale_after_seconds: int = 120) -> None:
        if stale_after_seconds <= 0:
            raise ValueError("stale_after_seconds must be positive")
        self.stale_after_seconds = stale_after_seconds

    def evaluate(
        self,
        *,
        connected: bool,
        candles: Optional[list],
        now: Optional[datetime] = None,
        last_candle_at: Optional[datetime] = None,
        api_error: Optional[str] = None,
    ) -> MarketDataHealth:
        observed = now or datetime.now(timezone.utc)
        if observed.tzinfo is None:
            raise ValueError("now must be timezone-aware")
        observed = observed.astimezone(timezone.utc)

        if not connected:
            return MarketDataHealth(MarketDataState.CONNECTION_LOST, observed, detail="Broker disconnected")
        if api_error:
            return MarketDataHealth(MarketDataState.API_ERROR, observed, detail=api_error)
        if not candles:
            return MarketDataHealth(MarketDataState.NO_DATA, observed, detail="No candles returned")

        latest = last_candle_at
        if latest is None:
            latest = max((getattr(item, "timestamp", None) for item in candles), key=lambda x: x or datetime.min.replace(tzinfo=timezone.utc))
        if latest is None or latest.tzinfo is None:
            return MarketDataHealth(MarketDataState.API_ERROR, observed, detail="Missing or naive candle timestamp")
        latest = latest.astimezone(timezone.utc)
        age = (observed - latest).total_seconds()
        if age < 0:
            return MarketDataHealth(MarketDataState.API_ERROR, observed, latest, "Candle timestamp is in the future")
        if age > self.stale_after_seconds:
            return MarketDataHealth(MarketDataState.STALE_DATA, observed, latest, f"Latest candle is {age:.1f}s old")
        return MarketDataHealth(MarketDataState.DATA_AVAILABLE, observed, latest)
