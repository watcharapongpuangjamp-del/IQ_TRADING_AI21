"""SQLite-backed paper execution and settlement simulator.

This is isolated from broker adapters. It uses only caller-supplied market observations,
persists simulated lifecycle state locally, and never submits real orders.
"""
from __future__ import annotations

import sqlite3
from dataclasses import dataclass, replace
from datetime import datetime, timezone
from decimal import Decimal
from pathlib import Path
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
    model_id: str | None = None
    strategy_id: str | None = None


@dataclass(frozen=True, slots=True)
class PaperPerformance:
    trades: int
    settled: int
    open_trades: int
    wins: int
    losses: int
    draws: int
    win_rate: float
    net_pnl: Decimal
    profit_factor: float
    max_drawdown: Decimal
    expectancy_per_settled_trade: Decimal


class PaperTradeSimulator:
    """Persistent local SQLite paper ledger; no broker, network or cloud access."""

    _GROUP_FIELDS = {"provider", "asset_id", "timeframe_seconds", "model_id", "strategy_id"}

    def __init__(self, database_path: str | Path = ":memory:") -> None:
        requested_path = str(database_path)
        self._uri = requested_path == ":memory:"
        self.database_path = (f"file:paper_trades_{uuid4().hex}?mode=memory&cache=shared"
                              if self._uri else requested_path)
        self._anchor = (sqlite3.connect(self.database_path, uri=True, timeout=10)
                        if self._uri else None)
        if not self._uri:
            Path(self.database_path).expanduser().parent.mkdir(parents=True, exist_ok=True)
        with self._connect() as db:
            db.execute("""
                CREATE TABLE IF NOT EXISTS paper_trades (
                    trade_id TEXT PRIMARY KEY,
                    provider TEXT NOT NULL,
                    asset_id TEXT NOT NULL,
                    timeframe_seconds INTEGER NOT NULL,
                    direction TEXT NOT NULL,
                    stake TEXT NOT NULL,
                    payout_percent TEXT NOT NULL,
                    entry_price TEXT NOT NULL,
                    opened_at TEXT NOT NULL,
                    expires_at TEXT NOT NULL,
                    status TEXT NOT NULL,
                    exit_price TEXT,
                    settled_at TEXT,
                    outcome TEXT,
                    pnl TEXT,
                    model_id TEXT,
                    strategy_id TEXT
                )
            """)
            columns = {row["name"] for row in db.execute("PRAGMA table_info(paper_trades)")}
            if "model_id" not in columns:
                db.execute("ALTER TABLE paper_trades ADD COLUMN model_id TEXT")
            if "strategy_id" not in columns:
                db.execute("ALTER TABLE paper_trades ADD COLUMN strategy_id TEXT")
            db.execute("CREATE INDEX IF NOT EXISTS idx_paper_status_expiry ON paper_trades(status, expires_at)")
            db.execute("CREATE INDEX IF NOT EXISTS idx_paper_asset_time ON paper_trades(asset_id, timeframe_seconds)")
            db.execute("CREATE INDEX IF NOT EXISTS idx_paper_model_strategy ON paper_trades(model_id, strategy_id)")

    def _connect(self) -> sqlite3.Connection:
        db = sqlite3.connect(self.database_path, timeout=10, uri=self._uri)
        db.row_factory = sqlite3.Row
        return db

    @staticmethod
    def _to_trade(row: sqlite3.Row) -> PaperTrade:
        return PaperTrade(
            trade_id=row["trade_id"], provider=row["provider"], asset_id=row["asset_id"],
            timeframe_seconds=row["timeframe_seconds"], direction=SignalAction(row["direction"]),
            stake=Decimal(row["stake"]), payout_percent=Decimal(row["payout_percent"]),
            entry_price=Decimal(row["entry_price"]),
            opened_at=datetime.fromisoformat(row["opened_at"]),
            expires_at=datetime.fromisoformat(row["expires_at"]), status=row["status"],
            exit_price=Decimal(row["exit_price"]) if row["exit_price"] is not None else None,
            settled_at=datetime.fromisoformat(row["settled_at"]) if row["settled_at"] else None,
            outcome=row["outcome"], pnl=Decimal(row["pnl"]) if row["pnl"] is not None else None,
            model_id=row["model_id"], strategy_id=row["strategy_id"],
        )

    def submit(
        self, *, signal: AISignal, entry_price: Decimal, stake: Decimal,
        payout_percent: Decimal, expires_at: datetime, strategy_id: str | None = None,
    ) -> PaperTrade:
        if signal.action not in (SignalAction.CALL, SignalAction.PUT):
            raise ValueError("HOLD signals cannot create paper trades")
        if not all(value.is_finite() and value > 0 for value in (entry_price, stake)):
            raise ValueError("Entry price and stake must be finite and positive")
        if not payout_percent.is_finite() or payout_percent < 0:
            raise ValueError("Payout percent must be finite and nonnegative")
        if signal.generated_at.tzinfo is None or signal.expires_at.tzinfo is None or expires_at.tzinfo is None:
            raise ValueError("Paper trade timestamps must be timezone-aware")
        opened = signal.generated_at.astimezone(timezone.utc)
        expiry = expires_at.astimezone(timezone.utc)
        if expiry <= opened or expiry > signal.expires_at.astimezone(timezone.utc):
            raise ValueError("Trade expiry must be after entry and within signal lifetime")
        trade = PaperTrade(
            trade_id=str(uuid4()), provider=signal.provider, asset_id=signal.asset_id,
            timeframe_seconds=signal.timeframe_seconds, direction=signal.action,
            stake=stake, payout_percent=payout_percent, entry_price=entry_price,
            opened_at=opened, expires_at=expiry, model_id=signal.model_id,
            strategy_id=strategy_id,
        )
        with self._connect() as db:
            db.execute("""INSERT INTO paper_trades (
                trade_id, provider, asset_id, timeframe_seconds, direction, stake,
                payout_percent, entry_price, opened_at, expires_at, status, exit_price,
                settled_at, outcome, pnl, model_id, strategy_id
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", (
                trade.trade_id, trade.provider, trade.asset_id, trade.timeframe_seconds,
                trade.direction.value, str(trade.stake), str(trade.payout_percent),
                str(trade.entry_price), trade.opened_at.isoformat(), trade.expires_at.isoformat(),
                trade.status, None, None, None, None, trade.model_id, trade.strategy_id,
            ))
        return trade

    def settle(
        self, trade_id: str, *, exit_price: Decimal, observed_at: datetime,
    ) -> PaperTrade:
        if not exit_price.is_finite() or exit_price <= 0:
            raise ValueError("Exit price must be finite and positive")
        if observed_at.tzinfo is None:
            raise ValueError("Settlement timestamp must be timezone-aware")
        settled = observed_at.astimezone(timezone.utc)
        with self._connect() as db:
            db.execute("BEGIN IMMEDIATE")
            row = db.execute("SELECT * FROM paper_trades WHERE trade_id=?", (trade_id,)).fetchone()
            if row is None:
                raise KeyError(trade_id)
            trade = self._to_trade(row)
            if trade.status != "OPEN":
                raise ValueError("Paper trade is already settled")
            if settled < trade.expires_at:
                raise ValueError("Cannot settle before expiry")
            if exit_price == trade.entry_price:
                outcome, pnl = "DRAW", Decimal("0")
            elif ((trade.direction is SignalAction.CALL and exit_price > trade.entry_price)
                  or (trade.direction is SignalAction.PUT and exit_price < trade.entry_price)):
                outcome = "WIN"
                pnl = trade.stake * trade.payout_percent / Decimal("100")
            else:
                outcome, pnl = "LOSS", -trade.stake
            cursor = db.execute("""
                UPDATE paper_trades SET status='SETTLED', exit_price=?, settled_at=?,
                    outcome=?, pnl=? WHERE trade_id=? AND status='OPEN'
            """, (str(exit_price), settled.isoformat(), outcome, str(pnl), trade_id))
            if cursor.rowcount != 1:
                raise ValueError("Paper trade was concurrently settled")
            return replace(trade, status="SETTLED", exit_price=exit_price,
                           settled_at=settled, outcome=outcome, pnl=pnl)

    def get(self, trade_id: str) -> PaperTrade:
        with self._connect() as db:
            row = db.execute("SELECT * FROM paper_trades WHERE trade_id=?", (trade_id,)).fetchone()
        if row is None:
            raise KeyError(trade_id)
        return self._to_trade(row)

    def snapshot(self) -> tuple[PaperTrade, ...]:
        with self._connect() as db:
            rows = db.execute("SELECT * FROM paper_trades ORDER BY opened_at, trade_id").fetchall()
        return tuple(self._to_trade(row) for row in rows)

    def open_trades(self) -> tuple[PaperTrade, ...]:
        with self._connect() as db:
            rows = db.execute("SELECT * FROM paper_trades WHERE status='OPEN' ORDER BY expires_at").fetchall()
        return tuple(self._to_trade(row) for row in rows)

    @staticmethod
    def _summarize(trades: tuple[PaperTrade, ...]) -> PaperPerformance:
        settled = tuple(trade for trade in trades if trade.status == "SETTLED")
        wins = sum(trade.outcome == "WIN" for trade in settled)
        losses = sum(trade.outcome == "LOSS" for trade in settled)
        draws = sum(trade.outcome == "DRAW" for trade in settled)
        gross_profit = sum((trade.pnl for trade in settled if trade.pnl and trade.pnl > 0), Decimal("0"))
        gross_loss = -sum((trade.pnl for trade in settled if trade.pnl and trade.pnl < 0), Decimal("0"))
        equity = peak = max_drawdown = Decimal("0")
        for trade in settled:
            equity += trade.pnl or Decimal("0")
            peak = max(peak, equity)
            max_drawdown = max(max_drawdown, peak - equity)
        count = len(settled)
        return PaperPerformance(
            trades=len(trades), settled=count, open_trades=len(trades) - count,
            wins=wins, losses=losses, draws=draws,
            win_rate=(wins / (wins + losses)) if wins + losses else 0.0,
            net_pnl=sum((trade.pnl or Decimal("0") for trade in settled), Decimal("0")),
            profit_factor=(float(gross_profit / gross_loss) if gross_loss else
                           (float("inf") if gross_profit else 0.0)),
            max_drawdown=max_drawdown,
            expectancy_per_settled_trade=(sum((trade.pnl or Decimal("0") for trade in settled),
                                               Decimal("0")) / count if count else Decimal("0")),
        )

    def performance(self) -> PaperPerformance:
        return self._summarize(self.snapshot())

    def performance_by(self, dimension: str) -> dict[str, PaperPerformance]:
        """Aggregate the ledger by one allow-listed dimension; missing IDs group as UNASSIGNED."""
        if dimension not in self._GROUP_FIELDS:
            raise ValueError(f"Unsupported performance dimension: {dimension}")
        grouped: dict[str, list[PaperTrade]] = {}
        for trade in self.snapshot():
            value = getattr(trade, dimension)
            key = "UNASSIGNED" if value is None else str(value)
            grouped.setdefault(key, []).append(trade)
        return {key: self._summarize(tuple(items)) for key, items in sorted(grouped.items())}
