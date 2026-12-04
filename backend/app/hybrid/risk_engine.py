"""Fail-closed PRACTICE risk sizing and portfolio guardrails.

This module produces a TradeIntent only. It has no broker or execution dependency.
All monetary values are Decimal to avoid binary floating-point sizing drift.
"""
from __future__ import annotations

from dataclasses import dataclass
from decimal import Decimal, InvalidOperation
from enum import Enum


D = Decimal


class RiskDecision(str, Enum):
    APPROVED = "APPROVED"
    BLOCKED = "BLOCKED"


@dataclass(frozen=True, slots=True)
class RiskLimits:
    max_trade_fraction: Decimal = D("0.01")
    max_open_exposure_fraction: Decimal = D("0.05")
    max_daily_loss_fraction: Decimal = D("0.03")
    max_drawdown_fraction: Decimal = D("0.10")
    max_consecutive_losses: int = 5
    minimum_balance: Decimal = D("1")
    minimum_payout_percent: Decimal = D("70")

    def __post_init__(self) -> None:
        fractions = (
            self.max_trade_fraction, self.max_open_exposure_fraction,
            self.max_daily_loss_fraction, self.max_drawdown_fraction,
        )
        if any(not x.is_finite() or x <= 0 or x > 1 for x in fractions):
            raise ValueError("Risk fractions must be finite and in (0, 1].")
        if self.max_trade_fraction > self.max_open_exposure_fraction:
            raise ValueError("Per-trade fraction cannot exceed open-exposure fraction.")
        if self.max_consecutive_losses < 1:
            raise ValueError("max_consecutive_losses must be positive")
        if self.minimum_balance <= 0 or self.minimum_payout_percent < 0:
            raise ValueError("Minimum balance must be positive and payout nonnegative")


@dataclass(frozen=True, slots=True)
class PortfolioRiskState:
    account_mode: str
    balance: Decimal
    equity: Decimal
    open_exposure: Decimal
    daily_realized_loss: Decimal
    consecutive_losses: int
    peak_equity: Decimal


@dataclass(frozen=True, slots=True)
class TradeIntent:
    account_mode: str
    provider: str
    asset_id: str
    timeframe_seconds: int
    direction: str
    stake: Decimal
    confidence: float
    model_id: str


@dataclass(frozen=True, slots=True)
class RiskAssessment:
    decision: RiskDecision
    reasons: tuple[str, ...]
    approved_stake: Decimal
    intent: TradeIntent | None = None


class RiskEngine:
    """Deterministic risk gate; caller must still require explicit execution policy."""

    def __init__(self, limits: RiskLimits | None = None) -> None:
        self.limits = limits or RiskLimits()

    @staticmethod
    def _valid_nonnegative(value: Decimal) -> bool:
        return value.is_finite() and value >= 0

    def assess(
        self, *, portfolio: PortfolioRiskState, provider: str, asset_id: str,
        timeframe_seconds: int, direction: str, confidence: float, model_id: str,
        payout_percent: Decimal, requested_stake: Decimal | None = None,
    ) -> RiskAssessment:
        reasons: list[str] = []
        zero = D("0")

        if portfolio.account_mode != "PRACTICE":
            reasons.append("PRACTICE_ONLY")
        monetary = (
            portfolio.balance, portfolio.equity, portfolio.open_exposure,
            portfolio.daily_realized_loss, portfolio.peak_equity, payout_percent,
        )
        if not all(x.is_finite() for x in monetary):
            reasons.append("NON_FINITE_PORTFOLIO_VALUE")
        if portfolio.balance <= 0 or portfolio.equity <= 0 or portfolio.peak_equity <= 0:
            reasons.append("INVALID_BALANCE_OR_EQUITY")
        if portfolio.open_exposure < 0 or portfolio.daily_realized_loss < 0:
            reasons.append("NEGATIVE_RISK_METRIC")
        if portfolio.consecutive_losses < 0:
            reasons.append("INVALID_LOSS_STREAK")
        if direction not in ("CALL", "PUT"):
            reasons.append("INVALID_DIRECTION")
        if not provider.strip() or not asset_id.strip() or not model_id.strip():
            reasons.append("MISSING_TRADE_CONTEXT")
        if timeframe_seconds <= 0:
            reasons.append("INVALID_TIMEFRAME")
        if not 0 <= confidence <= 1:
            reasons.append("INVALID_CONFIDENCE")
        if payout_percent < self.limits.minimum_payout_percent:
            reasons.append("PAYOUT_BELOW_MINIMUM")

        if reasons:
            return RiskAssessment(RiskDecision.BLOCKED, tuple(dict.fromkeys(reasons)), zero)

        if portfolio.balance < self.limits.minimum_balance:
            reasons.append("BALANCE_BELOW_MINIMUM")
        if portfolio.consecutive_losses >= self.limits.max_consecutive_losses:
            reasons.append("LOSS_STREAK_LIMIT")
        drawdown = max(zero, (portfolio.peak_equity - portfolio.equity) / portfolio.peak_equity)
        if drawdown >= self.limits.max_drawdown_fraction:
            reasons.append("DRAWDOWN_LIMIT")

        daily_cap = portfolio.peak_equity * self.limits.max_daily_loss_fraction
        if portfolio.daily_realized_loss >= daily_cap:
            reasons.append("DAILY_LOSS_LIMIT")

        exposure_cap = portfolio.equity * self.limits.max_open_exposure_fraction
        exposure_room = max(zero, exposure_cap - portfolio.open_exposure)
        daily_room = max(zero, daily_cap - portfolio.daily_realized_loss)
        trade_cap = portfolio.balance * self.limits.max_trade_fraction
        stake = min(trade_cap, exposure_room, daily_room)

        if requested_stake is not None:
            if not requested_stake.is_finite() or requested_stake <= 0:
                reasons.append("INVALID_REQUESTED_STAKE")
            else:
                stake = min(stake, requested_stake)
        if stake <= 0:
            reasons.append("NO_RISK_CAPACITY")
        if reasons:
            return RiskAssessment(RiskDecision.BLOCKED, tuple(dict.fromkeys(reasons)), zero)

        intent = TradeIntent(
            account_mode="PRACTICE", provider=provider, asset_id=asset_id,
            timeframe_seconds=timeframe_seconds, direction=direction,
            stake=stake, confidence=confidence, model_id=model_id,
        )
        return RiskAssessment(RiskDecision.APPROVED, (), stake, intent)
