from datetime import datetime, timezone, timedelta
from decimal import Decimal as D

from app.hybrid.ai_signal_gateway import AISignal, FeatureSet, SignalAction
from app.hybrid.decision_dataset import DecisionDataset
from app.hybrid.ensemble_engine import EnsembleEngine
from app.hybrid.strategy_engine import MomentumTrendStrategy, StrategyRegistry, StrategyVote


NOW = datetime(2026, 12, 4, 12, 0, tzinfo=timezone.utc)


def features(spread=0.002, momentum=0.003):
    return FeatureSet(
        provider="iq-core", asset_id="76", timeframe_seconds=60,
        generated_at=NOW, candle_count=30, data_quality_score=100,
        values={"sma_spread_pct": spread, "momentum_5": momentum},
    )


def signal():
    return AISignal(
        provider="iq-core", asset_id="76", timeframe_seconds=60,
        action=SignalAction.CALL, confidence=0.8, generated_at=NOW,
        expires_at=NOW + timedelta(seconds=60), model_id="model-v1",
    )


def test_registry_and_baseline_strategy():
    registry = StrategyRegistry()
    strategy = MomentumTrendStrategy()
    registry.register(strategy)
    vote = registry.evaluate_all(features())[0]
    assert vote.action == SignalAction.CALL
    assert vote.strategy_id == strategy.strategy_id


def test_registry_rejects_duplicate_strategy():
    registry = StrategyRegistry()
    registry.register(MomentumTrendStrategy())
    try:
        registry.register(MomentumTrendStrategy())
    except ValueError:
        pass
    else:
        raise AssertionError("Duplicate strategy must fail")


def test_ensemble_requires_directional_agreement():
    engine = EnsembleEngine(minimum_agreement=0.6)
    result = engine.combine((
        StrategyVote("a", SignalAction.CALL, 0.9, "up"),
        StrategyVote("b", SignalAction.PUT, 0.2, "down"),
    ))
    assert result.action == SignalAction.CALL
    assert result.agreement > 0.6

    tied = engine.combine((
        StrategyVote("a", SignalAction.CALL, 0.8, "up"),
        StrategyVote("b", SignalAction.PUT, 0.8, "down"),
    ))
    assert tied.action == SignalAction.HOLD


def test_ensemble_holds_when_agreement_is_too_low():
    result = EnsembleEngine(minimum_agreement=0.8).combine((
        StrategyVote("a", SignalAction.CALL, 0.7, "up"),
        StrategyVote("b", SignalAction.PUT, 0.3, "down"),
    ))
    assert result.action == SignalAction.HOLD


def test_local_dataset_records_and_labels_outcome(tmp_path):
    store = DecisionDataset(tmp_path / "decisions.sqlite3")
    decision_id = store.record(signal=signal(), features=features())
    assert store.count() == 1
    assert store.unlabeled_count() == 1
    store.label_outcome(decision_id, outcome="WIN", pnl="8.5")
    assert store.unlabeled_count() == 0


def test_dataset_rejects_mismatched_context_and_duplicate_label(tmp_path):
    store = DecisionDataset(tmp_path / "decisions.sqlite3")
    wrong = FeatureSet(
        provider="other", asset_id="76", timeframe_seconds=60,
        generated_at=NOW, candle_count=30, data_quality_score=100, values={},
    )
    try:
        store.record(signal=signal(), features=wrong)
    except ValueError:
        pass
    else:
        raise AssertionError("Mismatched context must fail")

    key = store.record(signal=signal(), features=features())
    store.label_outcome(key, outcome="LOSS", pnl="-10")
    try:
        store.label_outcome(key, outcome="WIN")
    except KeyError:
        pass
    else:
        raise AssertionError("Outcome must be immutable after first label")



def test_ensemble_applies_adaptive_strategy_weights():
    result = EnsembleEngine(minimum_agreement=0.6).combine((
        StrategyVote("strong", SignalAction.CALL, 0.7, "up"),
        StrategyVote("weak", SignalAction.PUT, 0.8, "down"),
    ), strategy_weights={"strong": 2.0, "weak": 0.5})
    assert result.action == SignalAction.CALL
    assert result.agreement > 0.7


def test_ensemble_rejects_invalid_adaptive_weights():
    try:
        EnsembleEngine().combine((
            StrategyVote("a", SignalAction.CALL, 0.8, "up"),
        ), strategy_weights={"a": 0.0})
    except ValueError:
        pass
    else:
        raise AssertionError("Zero strategy weight must fail")
