from dataclasses import replace
from datetime import datetime, timezone, timedelta
from decimal import Decimal as D

from app.hybrid.ai_signal_gateway import AISignal, FeatureSet, SignalGateway, SignalAction
from app.hybrid.decision_coordinator import DecisionCoordinator
from app.hybrid.risk_engine import PortfolioRiskState, RiskEngine


NOW = datetime(2026, 12, 4, 12, 0, tzinfo=timezone.utc)


def context(action=SignalAction.CALL):
    features = FeatureSet(
        provider="iq-core", asset_id="76", timeframe_seconds=60,
        generated_at=NOW, candle_count=25, data_quality_score=100,
        values={"momentum_5": 0.001},
    )
    signal = AISignal(
        provider="iq-core", asset_id="76", timeframe_seconds=60,
        action=action, confidence=0.8, generated_at=NOW,
        expires_at=NOW + timedelta(seconds=60), model_id="model-v1",
    )
    portfolio = PortfolioRiskState(
        account_mode="PRACTICE", balance=D("10000"), equity=D("10000"),
        open_exposure=D("0"), daily_realized_loss=D("0"),
        consecutive_losses=0, peak_equity=D("10000"),
    )
    return signal, features, portfolio


def test_coordinator_approves_only_valid_signal_and_risk():
    signal, features, portfolio = context()
    coordinator = DecisionCoordinator(SignalGateway(), RiskEngine())
    result = coordinator.evaluate(
        signal=signal, features=features, portfolio=portfolio,
        payout_percent=D("80"), now=NOW,
    )
    assert result.accepted
    assert result.risk.intent.stake == D("100")


def test_coordinator_blocks_hold_and_does_not_create_risk_intent():
    signal, features, portfolio = context(SignalAction.HOLD)
    result = DecisionCoordinator(SignalGateway(), RiskEngine()).evaluate(
        signal=signal, features=features, portfolio=portfolio,
        payout_percent=D("80"), now=NOW,
    )
    assert not result.accepted
    assert result.reasons == ("MODEL_HOLD",)
    assert result.risk is None


def test_coordinator_blocks_signal_when_risk_limit_is_hit():
    signal, features, portfolio = context()
    portfolio = replace(portfolio, consecutive_losses=5)
    result = DecisionCoordinator(SignalGateway(), RiskEngine()).evaluate(
        signal=signal, features=features, portfolio=portfolio,
        payout_percent=D("80"), now=NOW,
    )
    assert not result.accepted
    assert "LOSS_STREAK_LIMIT" in result.reasons
