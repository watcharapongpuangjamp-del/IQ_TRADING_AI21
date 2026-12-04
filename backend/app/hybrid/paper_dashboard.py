"""Read-only dashboard projection over the local paper-trading ledger."""
from __future__ import annotations

from datetime import datetime, timezone
from decimal import Decimal
from typing import Any

from .paper_trading import PaperPerformance, PaperTrade, PaperTradeSimulator


class PaperDashboardService:
    """Build JSON-safe dashboard data; never mutates trades or contacts a broker."""

    DIMENSIONS = ("asset_id", "timeframe_seconds", "model_id", "strategy_id", "provider")

    @staticmethod
    def _decimal(value: Decimal) -> str:
        return format(value, "f")

    @classmethod
    def _performance(cls, metrics: PaperPerformance) -> dict[str, Any]:
        return {
            "trades": metrics.trades,
            "settled": metrics.settled,
            "open_trades": metrics.open_trades,
            "wins": metrics.wins,
            "losses": metrics.losses,
            "draws": metrics.draws,
            "win_rate": metrics.win_rate,
            "net_pnl": cls._decimal(metrics.net_pnl),
            "profit_factor": metrics.profit_factor if metrics.profit_factor != float("inf") else None,
            "profit_factor_unbounded": metrics.profit_factor == float("inf"),
            "max_drawdown": cls._decimal(metrics.max_drawdown),
            "expectancy_per_settled_trade": cls._decimal(metrics.expectancy_per_settled_trade),
        }

    @classmethod
    def _trade(cls, trade: PaperTrade) -> dict[str, Any]:
        return {
            "trade_id": trade.trade_id,
            "provider": trade.provider,
            "asset_id": trade.asset_id,
            "timeframe_seconds": trade.timeframe_seconds,
            "direction": trade.direction.value,
            "model_id": trade.model_id,
            "strategy_id": trade.strategy_id,
            "stake": cls._decimal(trade.stake),
            "payout_percent": cls._decimal(trade.payout_percent),
            "entry_price": cls._decimal(trade.entry_price),
            "opened_at": trade.opened_at.astimezone(timezone.utc).isoformat(),
            "expires_at": trade.expires_at.astimezone(timezone.utc).isoformat(),
            "status": trade.status,
            "exit_price": cls._decimal(trade.exit_price) if trade.exit_price is not None else None,
            "settled_at": trade.settled_at.astimezone(timezone.utc).isoformat() if trade.settled_at else None,
            "outcome": trade.outcome,
            "pnl": cls._decimal(trade.pnl) if trade.pnl is not None else None,
        }

    def build(
        self, simulator: PaperTradeSimulator, *, recent_limit: int = 25,
        dimensions: tuple[str, ...] = DIMENSIONS,
    ) -> dict[str, Any]:
        if not 1 <= recent_limit <= 200:
            raise ValueError("recent_limit must be between 1 and 200")
        if len(set(dimensions)) != len(dimensions) or any(d not in self.DIMENSIONS for d in dimensions):
            raise ValueError("Unsupported or duplicate dashboard breakdown dimension")

        trades = simulator.snapshot()
        grouped = {
            dimension: {
                key: self._performance(metrics)
                for key, metrics in simulator.performance_by(dimension).items()
            }
            for dimension in dimensions
        }
        recent = sorted(trades, key=lambda item: (item.opened_at, item.trade_id), reverse=True)[:recent_limit]
        return {
            "generated_at": datetime.now(timezone.utc).isoformat(),
            "source": "LOCAL_SQLITE_PAPER_LEDGER",
            "is_broker_data": False,
            "summary": self._performance(simulator.performance()),
            "breakdowns": grouped,
            "recent_trades": [self._trade(trade) for trade in recent],
            "limitations": [
                "Outcomes are simulated from caller-supplied exit prices, not broker-confirmed settlements.",
                "Drawdown is absolute realized PnL drawdown from a zero baseline, not percentage account-equity drawdown.",
                "Paper results are not automatically copied into the supervised training dataset.",
            ],
        }
