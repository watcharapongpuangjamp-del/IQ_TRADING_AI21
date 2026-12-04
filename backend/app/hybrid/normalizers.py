"""Pure normalization helpers for inspected IQ Option provider payloads."""
from __future__ import annotations

from decimal import Decimal
from typing import Any

from .models import (
    Asset, Candle, MarketKind, OrderLifecycle, OrderSnapshot, utc_from_epoch,
)


def _decimal(value: Any, *, field: str) -> Decimal:
    try:
        result = Decimal(str(value))
    except Exception as exc:
        raise ValueError(f"Invalid decimal value for {field}: {value!r}") from exc
    if not result.is_finite():
        raise ValueError(f"Non-finite decimal value for {field}")
    return result


def normalize_iq_core_candle(raw: Any, *, asset_id: str, timeframe_seconds: int) -> Candle:
    """Normalize iq-core Candle entity (from_time is a datetime)."""
    return Candle(
        provider="iq-core==1.0.11",
        asset_id=str(asset_id),
        timeframe_seconds=int(timeframe_seconds),
        timestamp=raw.from_time.replace(tzinfo=raw.from_time.tzinfo) if raw.from_time.tzinfo else raw.from_time.astimezone(),
        open=_decimal(raw.open, field="open"),
        high=_decimal(raw.high, field="high"),
        low=_decimal(raw.low, field="low"),
        close=_decimal(raw.close, field="close"),
        volume=_decimal(raw.volume, field="volume"),
        bid=_decimal(raw.bid, field="bid"),
        ask=_decimal(raw.ask, field="ask"),
    )


def normalize_iqair_candle(raw: dict[str, Any]) -> Candle:
    """Normalize iqair Candle.from_raw shape; its from_ts is epoch seconds."""
    return Candle(
        provider="iqair==1.0.0",
        asset_id=str(raw["asset_id"]),
        timeframe_seconds=int(raw["timeframe"]),
        timestamp=utc_from_epoch(raw["from_ts"]),
        open=_decimal(raw["open"], field="open"),
        high=_decimal(raw["max"], field="high"),
        low=_decimal(raw["min"], field="low"),
        close=_decimal(raw["close"], field="close"),
        volume=_decimal(raw["volume"], field="volume"),
        bid=_decimal(raw["bid"], field="bid"),
        ask=_decimal(raw["ask"], field="ask"),
    )


def normalize_iq_core_asset(raw: Any) -> Asset:
    kinds = {
        "binary-option": MarketKind.BINARY,
        "turbo-option": MarketKind.BINARY,
        "digital-option": MarketKind.DIGITAL,
        "blitz-option": MarketKind.BLITZ,
    }
    raw_types = raw.type or []
    first_type = raw_types[0].value if raw_types else "unknown"
    return Asset(
        provider="iq-core==1.0.11",
        provider_id=str(raw.id),
        symbol=str(raw.symbol or raw.name),
        name=str(raw.name),
        market_kind=kinds.get(first_type, MarketKind.UNKNOWN),
        is_open=bool(raw.is_open),
        is_enabled=bool(raw.is_enabled),
    )


def normalize_iqair_position(raw: Any) -> OrderSnapshot:
    """Normalize iqair Position model without inventing a pending state."""
    status = str(raw.state or "").lower()
    close_reason = str(raw.close_reason or "").lower()
    if status == "open":
        lifecycle = OrderLifecycle.OPEN
    elif status == "closed" and close_reason in {"win", "won"}:
        lifecycle = OrderLifecycle.WON
    elif status == "closed" and close_reason in {"loose", "lost", "loss"}:
        lifecycle = OrderLifecycle.LOST
    elif status == "closed" and close_reason == "sold":
        lifecycle = OrderLifecycle.CLOSED
    elif status == "closed":
        lifecycle = OrderLifecycle.CLOSED
    else:
        lifecycle = OrderLifecycle.UNKNOWN
    kind_map = {
        "turbo-option": MarketKind.BINARY,
        "binary-option": MarketKind.BINARY,
        "digital-option": MarketKind.DIGITAL,
        "blitz-option": MarketKind.BLITZ,
    }
    opened = utc_from_epoch(raw.open_time) if raw.open_time else None
    return OrderSnapshot(
        provider="iqair==1.0.0",
        order_id=str(raw.order_id),
        asset_id=str(raw.asset_id),
        market_kind=kind_map.get(raw.instrument_type, MarketKind.UNKNOWN),
        lifecycle=lifecycle,
        amount=_decimal(raw.amount, field="amount"),
        direction=raw.side,
        opened_at=opened,
        pnl=_decimal(raw.pnl_net if raw.pnl_net is not None else raw.pnl, field="pnl") if raw.pnl_net is not None or raw.pnl is not None else None,
        raw_status=status,
    )


def normalize_iq_core_trade_result(raw: Any, *, asset_id: str, market_kind: MarketKind) -> OrderSnapshot:
    """Normalize iq-core TradeResult, which represents a completed trade."""
    result = str(raw.result.value if hasattr(raw.result, "value") else raw.result).lower()
    lifecycle = {
        "win": OrderLifecycle.WON,
        "loose": OrderLifecycle.LOST,
        "draw": OrderLifecycle.DRAW,
        "equal": OrderLifecycle.DRAW,
    }.get(result, OrderLifecycle.UNKNOWN)
    return OrderSnapshot(
        provider="iq-core==1.0.11",
        order_id=str(raw.id),
        asset_id=str(asset_id),
        market_kind=market_kind,
        lifecycle=lifecycle,
        amount=_decimal(raw.invest, field="invest"),
        opened_at=utc_from_epoch(raw.open_time, unit="milliseconds"),
        closed_at=utc_from_epoch(raw.close_time, unit="milliseconds"),
        pnl=_decimal(raw.pnl, field="pnl"),
        raw_status=str(raw.status.value if hasattr(raw.status, "value") else raw.status),
    )
