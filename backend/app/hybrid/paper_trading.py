"""In-memory paper execution and settlement simulator.

This is deliberately isolated from broker adapters. It simulates binary outcomes from
caller-supplied market observations and never submits or persists real orders.
"""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
from decimal import Decimal
from uuid import uuid4

from .ai_signal_gateway import AISignal, SignalAction


@dataclass(frozen=True, slots=True)
class PaperTrade:
    trade_id: str
    provider: str
    asset_id: str
    timeframe_seconds: int
    direction: SignalAction
    stake: Decimal
    payout_percent: Decimal
    entry_price: Decimal
    opened_at: datetime
    expires_at: datetime
    status: str = "OPEN"
    exit_price: Decimal | None = None
    settled_at: datetime | None = None
    outcome: str | None = None
    pnl: Decimal | None = None


class PaperTradeSimulator:
    """Deterministic in-memory simulator; not a broker or durable ledger."""

    def __init__(self) -> None:
        self._trades: dict[str, PaperTrade] = {}

    def submit(
        self, *, signal: AISignal, entry_price: Decimal, stake: Decimal,
        payout_percent: Decimal, expires_at: datetime,
    ) -> PaperTrade:
        if signal.action not in (SignalAction.CALL, SignalAction.PUT):
            raise ValueError("HOLD signals cannot create paper trades")
        if not all(value.is_finite() and value > 0 for value in (entry_price, stake)):
            raise ValueError("Entry price and stake must be finite and positive")
        if not payout_percent.is_finite() or payout_percent < 0:
            raise ValueError("Payout percent must be finite and nonnegative")
        if signal.generated_at.tzinfo is None or expires_at.tzinfo is None:
            raise ValueError("Paper trade timestamps must be timezone-aware")
        opened = signal.generated_at.astimezone(timezone.utc)
        expiry = expires_at.astimezone(timezone.utc)
        if expiry <= opened or expiry > signal.expires_at.astimezone(timezone.utc):
            raise ValueError("Trade expiry must be after entry and within signal lifetime")
        trade = PaperTrade(
            trade_id=str(uuid4()), provider=signal.provider, asset_id=signal.asset_id,
            timeframe_seconds=signal.timeframe_seconds, direction=signal.action,
            stake=stake, payout_percent=payout_percent, entry_price=entry_price,
            opened_at=opened, expires_at=expiry,
        )
        self._trades[trade.trade_id] = trade
        return trade

    def settle(
        self, trade_id: str, *, exit_price: Decimal, observed_at: datetime,
    ) -> PaperTrade:
        trade = self._trades.get(trade_id)
        if trade is None:
            raise KeyError(trade_id)
        if trade.status != "OPEN":
            raise ValueError("Paper trade is already settled")
        if not exit_price.is_finite() or exit_price <= 0:
            raise ValueError("Exit price must be finite and positive")
        if observed_at.tzinfo is None:
            raise ValueError("Settlement timestamp must be timezone-aware")
        settled = observed_at.astimezone(timezone.utc)
        if settled < trade.expires_at:
            raise ValueError("Cannot settle before expiry")
        if exit_price == trade.entry_price:
            outcome, pnl = "DRAW", Decimal("0")
        elif ((trade.direction is SignalAction.CALL and exit_price > trade.entry_price)
              or (trade.direction is SignalAction.PUT and exit_price < trade.entry_price)):
            outcome = "WIN"
            pnl = trade.stake * trade.payout_percent / Decimal("100")
        else:
            outcome = "LOSS"
            pnl = -trade.stake
        result = PaperTrade(
            **{**trade.__dict__, "status": "SETTLED", "exit_price": exit_price,
               "settled_at": settled, "outcome": outcome, "pnl": pnl}
        )
        self._trades[trade_id] = result
        return result

    def get(self, trade_id: str) -> PaperTrade:
        return self._trades[trade_id]

    def snapshot(self) -> tuple[PaperTrade, ...]:
        return tuple(self._trades.values())
