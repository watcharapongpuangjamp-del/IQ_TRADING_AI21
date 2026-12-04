"""Provider-neutral market and order domain models.

All timestamps are timezone-aware UTC. Monetary and payout values use Decimal
at the boundary; provider-specific payloads must not leak into strategy code.
"""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
from decimal import Decimal
from enum import Enum
from typing import Optional


class MarketKind(str, Enum):
    BINARY = "binary"
    DIGITAL = "digital"
    BLITZ = "blitz"
    FOREX = "forex"
    CFD = "cfd"
    CRYPTO = "crypto"
    UNKNOWN = "unknown"


class OrderLifecycle(str, Enum):
    SUBMITTED = "submitted"
    PENDING = "pending"
    OPEN = "open"
    PARTIALLY_FILLED = "partially_filled"
    WON = "won"
    LOST = "lost"
    DRAW = "draw"
    CLOSED = "closed"
    CANCELLED = "cancelled"
    REJECTED = "rejected"
    UNKNOWN = "unknown"


TERMINAL_ORDER_STATES = frozenset({
    OrderLifecycle.WON, OrderLifecycle.LOST, OrderLifecycle.DRAW,
    OrderLifecycle.CLOSED, OrderLifecycle.CANCELLED, OrderLifecycle.REJECTED,
})


@dataclass(frozen=True, slots=True)
class Asset:
    provider: str
    provider_id: str
    symbol: str
    name: str
    market_kind: MarketKind = MarketKind.UNKNOWN
    is_open: Optional[bool] = None
    is_enabled: Optional[bool] = None
    payout_percent: Optional[Decimal] = None


@dataclass(frozen=True, slots=True)
class Candle:
    provider: str
    asset_id: str
    timeframe_seconds: int
    timestamp: datetime
    open: Decimal
    high: Decimal
    low: Decimal
    close: Decimal
    volume: Optional[Decimal] = None
    bid: Optional[Decimal] = None
    ask: Optional[Decimal] = None

    def __post_init__(self) -> None:
        if self.timestamp.tzinfo is None:
            raise ValueError("Candle timestamp must be timezone-aware.")
        if self.timeframe_seconds <= 0:
            raise ValueError("Candle timeframe must be positive.")
        if self.high < max(self.open, self.close, self.low):
            raise ValueError("Candle high is inconsistent with OHLC values.")
        if self.low > min(self.open, self.close, self.high):
            raise ValueError("Candle low is inconsistent with OHLC values.")


@dataclass(frozen=True, slots=True)
class Payout:
    provider: str
    asset_id: str
    market_kind: MarketKind
    expiration_seconds: int
    payout_percent: Decimal
    observed_at: datetime

    def __post_init__(self) -> None:
        if self.expiration_seconds <= 0:
            raise ValueError("Payout expiration must be positive.")
        if self.payout_percent < 0:
            raise ValueError("Payout percentage cannot be negative.")
        if self.observed_at.tzinfo is None:
            raise ValueError("Payout timestamp must be timezone-aware.")


@dataclass(frozen=True, slots=True)
class OrderSnapshot:
    provider: str
    order_id: str
    asset_id: str
    market_kind: MarketKind
    lifecycle: OrderLifecycle
    amount: Decimal
    direction: Optional[str] = None
    opened_at: Optional[datetime] = None
    closed_at: Optional[datetime] = None
    pnl: Optional[Decimal] = None
    raw_status: Optional[str] = None

    @property
    def is_terminal(self) -> bool:
        return self.lifecycle in TERMINAL_ORDER_STATES


def utc_from_epoch(value: int | float, *, unit: str = "seconds") -> datetime:
    """Convert an epoch value without relying on the host machine timezone."""
    seconds = float(value)
    if unit == "nanoseconds":
        seconds /= 1_000_000_000
    elif unit == "milliseconds":
        seconds /= 1_000
    elif unit != "seconds":
        raise ValueError(f"Unsupported epoch unit: {unit}")
    return datetime.fromtimestamp(seconds, tz=timezone.utc)
