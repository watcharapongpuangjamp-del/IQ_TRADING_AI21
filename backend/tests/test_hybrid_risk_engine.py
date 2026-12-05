from dataclasses import replace
from datetime import datetime, timezone, timedelta
from decimal import Decimal as D

from app.hybrid.risk_engine import (
    PortfolioRiskState, RiskDecision, RiskEngine, RiskLimits,
)


def portfolio(**changes):
    base = PortfolioRiskState(
        account_mode="PRACTICE", balance=D("10000"), equity=D("10000"),
        open_exposure=D("0"), daily_realized_loss=D("0"),
        consecutive_losses=0, peak_equity=D("10000"),
    )
    return replace(base, **changes)


def assess(engine=None, state=None, **kwargs):
    params = {
        "portfolio": state or portfolio(),
        "provider": "iq-core",
        "asset_id": "76",
        "timeframe_seconds": 60,
        "direction": "CALL",
        "confidence": 0.8,
        "model_id": "model-v1",
        "payout_percent": D("80"),
    }
    params.update(kwargs)
    return (engine or RiskEngine()).assess(**params)


def test_approves_stake_within_all_caps():
    result = assess()
    assert result.decision == RiskDecision.APPROVED
    assert result.approved_stake == D("100.00")
    assert result.intent.account_mode == "PRACTICE"


def test_caps_requested_stake_to_policy_limit():
    result = assess(requested_stake=D("500"))
    assert result.approved_stake == D("100.00")


def test_blocks_non_practice_mode():
    result = assess(state=portfolio(account_mode="REAL"))
    assert result.decision == RiskDecision.BLOCKED
    assert "PRACTICE_ONLY" in result.reasons


def test_blocks_daily_loss_limit_and_loss_streak():
    daily = assess(state=portfolio(daily_realized_loss=D("300")))
    streak = assess(state=portfolio(consecutive_losses=5))
    assert "DAILY_LOSS_LIMIT" in daily.reasons
    assert "LOSS_STREAK_LIMIT" in streak.reasons


def test_blocks_drawdown_and_low_payout():
    drawdown = assess(state=portfolio(equity=D("8900")))
    payout = assess(payout_percent=D("50"))
    assert "DRAWDOWN_LIMIT" in drawdown.reasons
    assert "PAYOUT_BELOW_MINIMUM" in payout.reasons


def test_limits_stake_by_remaining_exposure_and_daily_room():
    exposure = assess(state=portfolio(open_exposure=D("450")))
    daily = assess(state=portfolio(daily_realized_loss=D("250")))
    assert exposure.approved_stake == D("50")
    assert daily.approved_stake == D("50")


def test_rejects_invalid_requested_stake():
    result = assess(requested_stake=D("0"))
    assert result.decision == RiskDecision.BLOCKED
    assert "INVALID_REQUESTED_STAKE" in result.reasons


def test_risk_limits_validate_configuration():
    try:
        RiskLimits(max_trade_fraction=D("0.10"), max_open_exposure_fraction=D("0.05"))
    except ValueError:
        pass
    else:
        raise AssertionError("Invalid risk limits should fail closed")
