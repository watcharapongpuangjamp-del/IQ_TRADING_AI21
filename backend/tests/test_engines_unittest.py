import asyncio
import json
import time
import unittest
from typing import Any, Dict, List

from app.connectors.http_broker import HttpBrokerConnector
from app.connectors.simulation import SimulationConnector
from app.domain import (
    AlignmentState,
    DriftStatus,
    ExecutionMode,
    MarketRegime,
    OrderLifecycleState,
    RiskPolicyConfig,
    StrategyConfig,
    TradeDirection,
    TradeStatus,
)
from app.engines.backtest_engine import WalkForwardBacktestEngine
from app.engines.broker_dry_run import run_broker_dry_run_probe, verify_bearer_credentials
from app.engines.iqair_client import IQAirClient
from app.connectors.iqoption_broker import IQOptionBrokerConnector
from app.engines.learning_engine import LearningEvaluationEngine
from app.engines.market_intelligence import MarketIntelligenceEngine
from app.engines.multi_timeframe import MultiTimeframeEngine
from app.engines.replay_engine import SimulatorReplayEngine
from app.engines.risk_engine import RiskManagementEngine
from app.engines.signal_engine import AISignalEngine
from app.engines.strategy_engine import StrategySelectionEngine
from app.engines.technical_analysis import TechnicalAnalysisEngine
from app.ml.backtesting import WalkForwardBacktester
from app.ml.drift import (
    compute_feature_baseline,
    compute_feature_drift,
    dumps_baseline_stats,
    evaluate_model_drift,
    loads_baseline_stats,
)
from app.ml.features import FEATURE_NAMES, FeatureEngineeringEngine
from app.ml.splitting import ChronologicalSplitter


def _build_trending_candles(
    count: int,
    step: float,
    start_price: float = 1.0800,
    start_ts: int = 1_700_000_000_000,
    tf_ms: int = 60_000,
):
    candles = []
    price = start_price
    for i in range(count):
        open_p = price
        close_p = max(0.01, open_p + step)
        high_p = max(open_p, close_p) + abs(step) * 0.25
        low_p = max(0.005, min(open_p, close_p) - abs(step) * 0.25)
        candles.append(
            {
                "timestamp": start_ts + i * tf_ms,
                "open": round(open_p, 6),
                "high": round(high_p, 6),
                "low": round(low_p, 6),
                "close": round(close_p, 6),
                "volume": 150.0 + i,
            }
        )
        price = close_p
    return candles


class TestPurePythonEngines(unittest.TestCase):
    def setUp(self) -> None:
        self.connector = SimulationConnector(initial_balance=10000.0)
        self.strategy = StrategyConfig(instrument="EUR/USD", timeframe="1m")

    def test_simulation_connector_candles_and_live_lock(self) -> None:
        self.assertEqual(self.connector.name, "simulation_connector")
        self.assertTrue(self.connector.connected)
        self.assertFalse(self.connector.live_authorized)
        self.assertIn("SIMULATION_STREAM", self.connector.get_capabilities())

        candles = asyncio.run(self.connector.get_candles("EUR/USD", "1m", limit=60))
        self.assertEqual(len(candles), 60)
        valid, reason = MarketIntelligenceEngine.validate_candles(candles)
        self.assertTrue(valid, reason)

    def test_market_intelligence_inspects_corruption_duplicates_and_gaps(self) -> None:
        candles = asyncio.run(self.connector.get_candles("EUR/USD", "1m", limit=30))
        bad = [dict(c) for c in candles]
        bad[-1]["high"] = bad[-1]["low"] - 0.01
        valid, reason = MarketIntelligenceEngine.validate_candles(bad)
        self.assertFalse(valid)
        self.assertIn("Corrupted OHLC", reason)

        dup = [dict(c) for c in candles]
        dup[-1]["timestamp"] = dup[-2]["timestamp"]
        dup_report = MarketIntelligenceEngine.inspect_candles(dup, expected_timeframe_sec=60)
        self.assertFalse(dup_report.valid)
        self.assertEqual(dup_report.duplicate_count, 1)

        gapped = [dict(c) for c in candles]
        gapped[-1]["timestamp"] = gapped[-2]["timestamp"] + 300_000
        gap_report = MarketIntelligenceEngine.inspect_candles(gapped, expected_timeframe_sec=60)
        self.assertTrue(gap_report.valid)
        self.assertGreaterEqual(gap_report.gap_count, 1)

        too_few, _ = MarketIntelligenceEngine.validate_candles(candles[:10])
        self.assertFalse(too_few)

    def test_candle_aggregation_1m_to_5m(self) -> None:
        base_ts = 1_700_000_100_000 - (1_700_000_100_000 % 300_000)
        bars_1m = _build_trending_candles(10, step=0.0001, start_ts=base_ts, tf_ms=60_000)
        bars_5m = MarketIntelligenceEngine.aggregate_candles(bars_1m, target_minutes=5)
        self.assertEqual(len(bars_5m), 2)
        self.assertEqual(bars_5m[0]["open"], bars_1m[0]["open"])
        self.assertEqual(bars_5m[0]["close"], bars_1m[4]["close"])
        self.assertAlmostEqual(
            bars_5m[0]["high"],
            max(b["high"] for b in bars_1m[:5]),
            places=6,
        )

    def test_technical_analysis_sma_and_signal_calibration(self) -> None:
        candles = asyncio.run(self.connector.get_candles("EUR/USD", "1m", limit=80))
        snapshot = TechnicalAnalysisEngine.analyze(candles, self.strategy)
        self.assertGreaterEqual(snapshot.rsi, 0.0)
        self.assertLessEqual(snapshot.rsi, 100.0)
        self.assertGreater(snapshot.sma_fast, 0.0)
        self.assertGreater(snapshot.sma_slow, 0.0)
        self.assertGreaterEqual(snapshot.bb_upper, snapshot.bb_middle)
        self.assertGreaterEqual(snapshot.bb_middle, snapshot.bb_lower)
        self.assertGreater(snapshot.atr, 0.0)

        signal = AISignalEngine.evaluate(candles, snapshot, self.strategy)
        self.assertIn(signal.direction, (TradeDirection.CALL, TradeDirection.PUT, TradeDirection.NO_TRADE))
        self.assertGreaterEqual(signal.calibrated_probability, 0.46)
        self.assertLessEqual(signal.calibrated_probability, 0.70)
        self.assertGreaterEqual(signal.confidence_score, 10)
        self.assertLessEqual(signal.confidence_score, 96)
        self.assertGreater(abs(signal.calibrated_probability - (signal.confidence_score / 100.0)), 1e-3)

    def test_multi_timeframe_alignment_and_conflict_gate(self) -> None:
        bull_1m = _build_trending_candles(45, step=0.00015, tf_ms=60_000)
        bull_5m = _build_trending_candles(45, step=0.00025, tf_ms=300_000)
        bull_15m = _build_trending_candles(45, step=0.00035, tf_ms=900_000)

        aligned_report = MultiTimeframeEngine.evaluate(
            instrument="EUR/USD",
            candles_by_tf={"1m": bull_1m, "5m": bull_5m, "15m": bull_15m},
            strategy=self.strategy,
        )
        self.assertEqual(aligned_report.alignment_state, AlignmentState.ALIGNED_BULLISH)
        self.assertGreaterEqual(aligned_report.alignment_score, 85)
        self.assertEqual(len(aligned_report.timeframe_summaries), 3)

        bear_5m = _build_trending_candles(45, step=-0.00025, start_price=1.2000, tf_ms=300_000)
        bear_15m = _build_trending_candles(45, step=-0.00035, start_price=1.2500, tf_ms=900_000)
        conflict_report = MultiTimeframeEngine.evaluate(
            instrument="EUR/USD",
            candles_by_tf={"1m": bull_1m, "5m": bear_5m, "15m": bear_15m},
            strategy=self.strategy,
        )
        self.assertEqual(conflict_report.alignment_state, AlignmentState.CONFLICTING)
        snap_1m = TechnicalAnalysisEngine.analyze(bull_1m, self.strategy)
        gated_signal = AISignalEngine.evaluate_with_mtf(bull_1m, snap_1m, conflict_report, self.strategy)
        self.assertEqual(gated_signal.direction, TradeDirection.NO_TRADE)

    def test_replay_engine_enforces_zero_look_ahead_bias(self) -> None:
        series_1m = _build_trending_candles(420, step=0.00005, tf_ms=60_000)
        replay = SimulatorReplayEngine()
        start_state = replay.start(instrument="EUR/USD", candles_1m=series_1m, initial_window=375)
        self.assertTrue(start_state.active)
        self.assertEqual(start_state.cursor_index, 374)

        slices = replay.visible_candles()
        self.assertEqual(len(slices["1m"]), 375)
        self.assertTrue(all(int(c["timestamp"]) <= start_state.cursor_timestamp for c in slices["1m"]))

        stepped = replay.step(10)
        self.assertEqual(stepped.cursor_index, 384)
        eval_res = replay.evaluate_current(self.strategy)
        self.assertEqual(len(eval_res.mtf_report.timeframe_summaries), 3)

        reset_state = replay.reset()
        self.assertEqual(reset_state.cursor_index, 374)

    def test_feature_engineering_is_strictly_causal(self) -> None:
        candles = asyncio.run(self.connector.get_candles("EUR/USD", "1m", limit=180))
        ds_orig = FeatureEngineeringEngine.build_dataset(candles, self.strategy, horizon_bars=1, execution_delay_bars=1)

        # Mutate ONLY the last 5 bars — earlier feature rows must remain bit-for-bit identical
        mutated = [dict(c) for c in candles]
        for j in range(-5, 0):
            mutated[j]["close"] = mutated[j]["close"] * 1.12
            mutated[j]["high"] = max(mutated[j]["high"], mutated[j]["close"])
        ds_mut = FeatureEngineeringEngine.build_dataset(mutated, self.strategy, horizon_bars=1, execution_delay_bars=1)

        self.assertEqual(len(ds_orig.features), len(ds_mut.features))
        self.assertEqual(ds_orig.features[:-10], ds_mut.features[:-10])

    def test_chronological_splitter_and_walk_forward_folds(self) -> None:
        timestamps = [1_700_000_000_000 + i * 60_000 for i in range(250)]
        split = ChronologicalSplitter.split_dataset(timestamps)
        self.assertLess(split.train_end_ts, split.val_start_ts)
        self.assertLess(split.val_end_ts, split.test_start_ts)

        folds = ChronologicalSplitter.generate_walk_forward_folds(timestamps, n_splits=3, min_train_size=120)
        self.assertGreaterEqual(len(folds), 2)
        for fold in folds:
            self.assertLess(fold.train_end_ts, fold.val_start_ts)
            self.assertLess(fold.val_end_ts, fold.test_start_ts)

    def test_walk_forward_backtester_metrics_and_no_trade_skips(self) -> None:
        probs = [0.72, 0.51, 0.25, 0.68, 0.49]
        y_true = [1, 1, 0, 0, 0]
        returns = [0.002, 0.001, -0.002, -0.0015, -0.001]
        report = WalkForwardBacktester.evaluate(
            probs=probs,
            y_true=y_true,
            future_returns=returns,
            trade_amount=25.0,
            payout_rate=0.85,
            entry_threshold=0.55,
        )
        self.assertEqual(report.total_predictions, 5)
        self.assertEqual(report.skipped_signals, 2)  # 0.51 and 0.49 skipped as NO_TRADE
        self.assertEqual(report.total_trades, 3)
        self.assertEqual(report.wins, 2)
        self.assertEqual(report.losses, 1)
        self.assertLess(report.brier_score, 0.25)

    def test_signal_returns_no_trade_when_confidence_threshold_high(self) -> None:
        candles = asyncio.run(self.connector.get_candles("EUR/USD", "1m", limit=80))
        snapshot = TechnicalAnalysisEngine.analyze(candles, self.strategy)
        strict_strategy = StrategyConfig(instrument="EUR/USD", timeframe="1m", min_confidence=99)
        signal = AISignalEngine.evaluate(candles, snapshot, strict_strategy)
        self.assertEqual(signal.direction, TradeDirection.NO_TRADE)

    def test_strategy_selection_engine_updates(self) -> None:
        engine = StrategySelectionEngine()
        updated = StrategyConfig(name="Conservative BB", instrument="GBP/USD", timeframe="5m", min_confidence=72)
        saved = engine.update_strategy(updated)
        self.assertEqual(saved.name, "Conservative BB")
        self.assertEqual(engine.get_active_strategy().instrument, "GBP/USD")

    def test_risk_engine_blocks_violations_and_locks_live(self) -> None:
        policy = RiskPolicyConfig(
            max_trade_amount=100.0,
            max_daily_loss=200.0,
            max_consecutive_losses=3,
            max_daily_trades=10,
            max_portfolio_exposure=300.0,
            cooldown_minutes=15,
            emergency_stopped=False,
        )

        ok = RiskManagementEngine.validate_order(
            policy=policy,
            total_trades_today=2,
            net_pnl_today=-20.0,
            consecutive_losses=1,
            open_exposure=0.0,
            requested_amount=25.0,
            direction=TradeDirection.CALL,
            mode=ExecutionMode.SIMULATION,
            live_authorized=False,
            last_loss_epoch_ms=1000,
            now_ms=1000 + 20 * 60_000,
        )
        self.assertTrue(ok.allowed, ok.reason)

        live_blocked = RiskManagementEngine.validate_order(
            policy=policy,
            total_trades_today=0,
            net_pnl_today=0.0,
            consecutive_losses=0,
            open_exposure=0.0,
            requested_amount=25.0,
            direction=TradeDirection.CALL,
            mode=ExecutionMode.LIVE,
            live_authorized=False,
            last_loss_epoch_ms=None,
        )
        self.assertFalse(live_blocked.allowed)
        self.assertIn("LIVE", live_blocked.reason)

        stopped = RiskManagementEngine.validate_order(
            policy=RiskPolicyConfig(emergency_stopped=True),
            total_trades_today=0,
            net_pnl_today=0.0,
            consecutive_losses=0,
            open_exposure=0.0,
            requested_amount=10.0,
            direction=TradeDirection.PUT,
            mode=ExecutionMode.SIMULATION,
            live_authorized=False,
            last_loss_epoch_ms=None,
        )
        self.assertFalse(stopped.allowed)

        daily_loss = RiskManagementEngine.validate_order(
            policy=policy,
            total_trades_today=4,
            net_pnl_today=-205.0,
            consecutive_losses=0,
            open_exposure=0.0,
            requested_amount=10.0,
            direction=TradeDirection.CALL,
            mode=ExecutionMode.SIMULATION,
            live_authorized=False,
            last_loss_epoch_ms=None,
        )
        self.assertFalse(daily_loss.allowed)

        cooldown = RiskManagementEngine.validate_order(
            policy=policy,
            total_trades_today=1,
            net_pnl_today=-25.0,
            consecutive_losses=1,
            open_exposure=0.0,
            requested_amount=25.0,
            direction=TradeDirection.CALL,
            mode=ExecutionMode.SIMULATION,
            live_authorized=False,
            last_loss_epoch_ms=10_000_000,
            now_ms=10_060_000,
        )
        self.assertFalse(cooldown.allowed)
        self.assertIn("cooldown", cooldown.reason.lower())

    def test_simulation_connector_order_lifecycle(self) -> None:
        res = asyncio.run(
            self.connector.submit_order(
                instrument="EUR/USD",
                timeframe="1m",
                direction="CALL",
                amount=25.0,
                expiry_seconds=60,
                correlation_id="corr_test_001",
            )
        )
        self.assertIn(res.status, ("WON", "LOST"))
        self.assertEqual(res.lifecycle_state, "SETTLED")
        self.assertEqual(res.correlation_id, "corr_test_001")
        fetched = asyncio.run(self.connector.get_settlement_result(res.order_id))
        self.assertEqual(fetched.order_id, res.order_id)

    def test_simulation_connector_pending_timeout_and_reconciliation(self) -> None:
        start_balance = asyncio.run(self.connector.get_balance())

        # 1. Deferred PENDING settlement resolves once via reconcile_order
        self.connector.queue_simulation_behavior("PENDING")
        pending_res = asyncio.run(
            self.connector.submit_order(
                instrument="EUR/USD",
                timeframe="1m",
                direction="CALL",
                amount=20.0,
                expiry_seconds=60,
                correlation_id="corr_pending_001",
            )
        )
        self.assertEqual(pending_res.lifecycle_state, "PENDING")
        self.assertEqual(asyncio.run(self.connector.get_balance()), start_balance)

        reconciled = asyncio.run(
            self.connector.reconcile_order(pending_res.order_id, correlation_id="corr_pending_001")
        )
        self.assertEqual(reconciled.lifecycle_state, "SETTLED")
        self.assertIn(reconciled.settlement_outcome, ("WON", "LOST"))
        balance_after_pending = asyncio.run(self.connector.get_balance())
        self.assertAlmostEqual(balance_after_pending, start_balance + reconciled.pnl, places=2)

        # Idempotent second reconcile must NOT double-credit/debit balance
        reconciled_again = asyncio.run(
            self.connector.reconcile_order(pending_res.order_id, correlation_id="corr_pending_001")
        )
        self.assertEqual(reconciled_again.order_id, reconciled.order_id)
        self.assertAlmostEqual(asyncio.run(self.connector.get_balance()), balance_after_pending, places=2)

        # 2. Transport TIMEOUT with persistent_unknown blocks reconciliation until cleared
        self.connector.queue_simulation_behavior("TIMEOUT", persistent_unknown=True)
        with self.assertRaises(TimeoutError):
            asyncio.run(
                self.connector.submit_order(
                    instrument="EUR/USD",
                    timeframe="1m",
                    direction="PUT",
                    amount=15.0,
                    expiry_seconds=60,
                    correlation_id="corr_timeout_002",
                )
            )
        with self.assertRaises(TimeoutError):
            asyncio.run(self.connector.reconcile_order("ord_missing", correlation_id="corr_timeout_002"))

        self.connector.set_persistent_unknown(False)
        settled_timeout = asyncio.run(
            self.connector.reconcile_order("ord_missing", correlation_id="corr_timeout_002")
        )
        self.assertEqual(settled_timeout.lifecycle_state, "SETTLED")
        self.assertEqual(settled_timeout.correlation_id, "corr_timeout_002")

    def test_adx_stochastic_vwap_and_expanded_regimes(self) -> None:
        strong_bull = _build_trending_candles(60, step=0.0012, start_price=1.05, tf_ms=60_000)
        snap = TechnicalAnalysisEngine.analyze(strong_bull, self.strategy)
        self.assertGreater(snap.adx, 20.0)
        self.assertGreater(snap.plus_di, snap.minus_di)
        self.assertGreaterEqual(snap.stochastic_k, 0.0)
        self.assertLessEqual(snap.stochastic_k, 100.0)
        self.assertGreaterEqual(snap.stochastic_d, 0.0)
        self.assertLessEqual(snap.stochastic_d, 100.0)
        self.assertTrue(snap.vwap_reliable)
        self.assertGreater(snap.vwap, 0.0)
        self.assertIn(
            snap.regime,
            (MarketRegime.STRONG_TREND, MarketRegime.WEAK_TREND, MarketRegime.BREAKOUT, MarketRegime.HIGH_VOLATILITY),
        )

        # Zero-volume data must flag vwap_reliable = False safely without division by zero
        zero_vol = [{**c, "volume": 0.0} for c in strong_bull]
        vwap_val, reliable = TechnicalAnalysisEngine.calculate_vwap(zero_vol)
        self.assertFalse(reliable)
        self.assertGreater(vwap_val, 0.0)

    def test_eight_strategy_modules_and_regime_selection(self) -> None:
        candles = asyncio.run(self.connector.get_candles("EUR/USD", "1m", limit=120))
        engine = StrategySelectionEngine()
        report_trend = engine.select_strategy(
            candles=candles,
            current_regime=MarketRegime.STRONG_TREND,
            auto_select=True,
        )
        self.assertEqual(len(report_trend.strategies), 8)
        self.assertTrue(report_trend.auto_selected)
        self.assertEqual(sum(1 for s in report_trend.strategies if s.selected), 1)
        for mod in report_trend.strategies:
            self.assertGreaterEqual(mod.win_rate, 0.0)
            self.assertLessEqual(mod.win_rate, 100.0)
            self.assertGreaterEqual(mod.profit_factor, 0.0)
            self.assertGreaterEqual(mod.max_drawdown, 0.0)
            self.assertGreaterEqual(mod.sample_count, 0)

        pinned = engine.select_strategy(
            candles=candles,
            current_regime=MarketRegime.SIDEWAYS,
            strategy_id="bb_mean_reversion",
            auto_select=False,
        )
        self.assertFalse(pinned.auto_selected)
        self.assertEqual(pinned.selected_strategy_id, "bb_mean_reversion")
        self.assertEqual(engine.get_active_strategy().name, "Bollinger Mean Reversion")

    def test_phase7_17_features_dataset_version_and_drift_detection(self) -> None:
        self.assertEqual(len(FEATURE_NAMES), 17)
        for col in ("adx_norm", "di_spread", "stoch_k_norm", "stoch_d_norm", "vwap_dist_pct"):
            self.assertIn(col, FEATURE_NAMES)

        candles = asyncio.run(self.connector.get_candles("EUR/USD", "1m", limit=180))
        v1 = FeatureEngineeringEngine.compute_dataset_version(candles, FEATURE_NAMES)
        v2 = FeatureEngineeringEngine.compute_dataset_version(candles, FEATURE_NAMES)
        self.assertTrue(v1.startswith("ds_v2_"))
        self.assertEqual(v1, v2)

        ds = FeatureEngineeringEngine.build_dataset(candles, self.strategy, horizon_bars=1, execution_delay_bars=1)
        self.assertEqual(len(ds.feature_names), 17)
        self.assertEqual(len(ds.features[0]), 17)

        baseline = compute_feature_baseline(ds.features[:80], FEATURE_NAMES)
        reloaded = loads_baseline_stats(dumps_baseline_stats(baseline))
        self.assertEqual(set(reloaded.keys()), set(FEATURE_NAMES))

        # In-distribution check should remain low
        low_score, low_drifted = compute_feature_drift(reloaded, ds.features[:30], FEATURE_NAMES)
        self.assertLess(low_score, 0.35)
        self.assertEqual(low_drifted, [])

        # Strongly shifted distribution must trigger feature drift
        shifted = [[val + 4.5 for val in row] for row in ds.features[-20:]]
        high_score, high_drifted = compute_feature_drift(reloaded, shifted, FEATURE_NAMES)
        self.assertGreaterEqual(high_score, 0.65)
        self.assertTrue(len(high_drifted) > 0)

        # Fake order records: 10 settled losses + PENDING/UNKNOWN orders that MUST be ignored
        class FakeOrder:
            def __init__(self, instrument: str, lifecycle_state: str, status: str, settlement_outcome: str | None):
                self.instrument = instrument
                self.lifecycle_state = lifecycle_state
                self.status = status
                self.settlement_outcome = settlement_outcome
                self.created_at = None

        orders = [
            FakeOrder("EUR/USD", OrderLifecycleState.SETTLED.value, TradeStatus.LOST.value, TradeStatus.LOST.value)
            for _ in range(9)
        ] + [
            FakeOrder("EUR/USD", OrderLifecycleState.SETTLED.value, TradeStatus.WON.value, TradeStatus.WON.value),
            FakeOrder("EUR/USD", OrderLifecycleState.PENDING.value, TradeStatus.PENDING.value, None),
            FakeOrder("EUR/USD", OrderLifecycleState.UNKNOWN.value, TradeStatus.UNKNOWN.value, None),
            FakeOrder("EUR/USD", OrderLifecycleState.FAILED.value, TradeStatus.FAILED.value, None),
            FakeOrder("GBP/USD", OrderLifecycleState.SETTLED.value, TradeStatus.WON.value, TradeStatus.WON.value),
        ]

        report = evaluate_model_drift(
            model_id="mdl_test000001",
            instrument="EUR/USD",
            baseline_stats=reloaded,
            baseline_win_rate=0.62,
            recent_features=ds.features[-20:],
            feature_names=FEATURE_NAMES,
            orders=orders,
        )
        # Strictly counts the 10 settled EUR/USD orders (1 win / 10 settled = 0.10)
        self.assertEqual(report.live_settled_trades, 10)
        self.assertAlmostEqual(report.live_win_rate, 0.10, places=4)
        self.assertEqual(report.drift_status, DriftStatus.DRIFT_DETECTED)
        self.assertTrue(report.recommend_rollback)

    def test_phase8_mode_isolated_performance_analytics_and_breakdowns(self) -> None:
        class FakeOrder:
            def __init__(
                self,
                mode: str,
                status: str,
                pnl: float,
                amount: float,
                strategy_name: str,
                market_regime: str,
                instrument: str,
                timeframe: str,
                created_at: int,
                execution_source: str = "MANUAL",
            ):
                self.mode = mode
                self.status = status
                self.pnl = pnl
                self.amount = amount
                self.strategy_name = strategy_name
                self.market_regime = market_regime
                self.instrument = instrument
                self.timeframe = timeframe
                self.created_at = created_at
                self.execution_source = execution_source

        orders = [
            FakeOrder("SIMULATION", "WON", 21.25, 25.0, "EMA Trend Following", "STRONG_TREND", "EUR/USD", "1m", 1, "AUTO_PRACTICE"),
            FakeOrder("SIMULATION", "WON", 21.25, 25.0, "EMA Trend Following", "STRONG_TREND", "EUR/USD", "1m", 2, "AUTO_PRACTICE"),
            FakeOrder("SIMULATION", "LOST", -25.0, 25.0, "RSI Reversal", "SIDEWAYS", "GBP/USD", "5m", 3, "MANUAL"),
            FakeOrder("SIMULATION", "PENDING", 0.0, 25.0, "RSI Reversal", "SIDEWAYS", "GBP/USD", "5m", 4, "AUTO_PRACTICE"),
            FakeOrder("LIVE", "LOST", -10.0, 10.0, "MACD Momentum", "BREAKOUT", "USD/JPY", "15m", 5, "AUTO_PRACTICE"),
        ]

        sim_report = LearningEvaluationEngine.build_performance_report(orders, mode_filter="SIMULATION")
        self.assertEqual(sim_report["mode_filter"], "SIMULATION")
        self.assertEqual(sim_report["simulation_summary"]["total_trades"], 3)
        self.assertEqual(sim_report["live_summary"]["total_trades"], 1)
        self.assertEqual(sim_report["auto_trade_summary"]["total_trades"], 2)
        self.assertAlmostEqual(sim_report["auto_trade_summary"]["net_pnl"], 42.50, places=2)
        self.assertEqual(sim_report["manual_trade_summary"]["total_trades"], 1)
        self.assertEqual(len(sim_report["auto_by_regime"]), 1)
        self.assertEqual(sim_report["auto_by_regime"][0]["label"], "STRONG_TREND")
        self.assertAlmostEqual(sim_report["active_summary"]["net_pnl"], 17.50, places=2)
        self.assertAlmostEqual(sim_report["active_summary"]["gross_profit"], 42.50, places=2)
        self.assertAlmostEqual(sim_report["active_summary"]["gross_loss"], 25.00, places=2)
        self.assertAlmostEqual(sim_report["active_summary"]["profit_factor"], 1.70, places=2)
        self.assertEqual(sim_report["active_summary"]["max_consecutive_wins"], 2)
        self.assertEqual(sim_report["active_summary"]["max_consecutive_losses"], 1)

        strat_labels = [row["label"] for row in sim_report["by_strategy"]]
        self.assertEqual(strat_labels, ["EMA Trend Following", "RSI Reversal"])
        self.assertNotIn("MACD Momentum", strat_labels)  # LIVE trade excluded from SIMULATION filter

        regime_labels = {row["label"]: row for row in sim_report["by_regime"]}
        self.assertIn("STRONG_TREND", regime_labels)
        self.assertEqual(regime_labels["STRONG_TREND"]["wins"], 2)

        auto_filtered = LearningEvaluationEngine.build_performance_report(
            orders, mode_filter="SIMULATION", origin_filter="AUTO_PRACTICE"
        )
        self.assertEqual(auto_filtered["origin_filter"], "AUTO_PRACTICE")
        self.assertEqual(auto_filtered["active_summary"]["total_trades"], 2)
        self.assertAlmostEqual(auto_filtered["active_summary"]["net_pnl"], 42.50, places=2)

        live_report = LearningEvaluationEngine.build_performance_report(orders, mode_filter="LIVE")
        self.assertEqual(live_report["active_summary"]["total_trades"], 1)
        self.assertAlmostEqual(live_report["active_summary"]["net_pnl"], -10.0, places=2)

    def test_phase8_walk_forward_backtest_engine_causal_execution(self) -> None:
        candles = asyncio.run(self.connector.get_candles("EUR/USD", "1m", limit=160))
        res = WalkForwardBacktestEngine.run_backtest(
            candles=candles,
            instrument="EUR/USD",
            timeframe="1m",
            strategy_id="ema_trend_following",
            stake_amount=25.0,
            payout_rate=0.85,
            expiry_bars=1,
        )
        self.assertEqual(res["instrument"], "EUR/USD")
        self.assertEqual(res["strategy_id"], "ema_trend_following")
        self.assertEqual(res["bars_evaluated"], 160)
        self.assertGreaterEqual(len(res["equity_curve"]), 1)
        self.assertEqual(res["wins"] + res["losses"], res["total_trades"])
        for trade in res["simulated_trades"]:
            self.assertIn(trade["direction"], ("CALL", "PUT"))
            self.assertIn(trade["status"], ("WON", "LOST"))

    def test_phase9_http_broker_connector_contract_redaction_and_idempotency(self) -> None:
        # 1. Fail-closed when unconfigured or insecure non-localhost HTTP URL
        unconfigured = HttpBrokerConnector(base_url="", api_token="", allow_live=True)
        self.assertFalse(asyncio.run(unconfigured.connect()))
        self.assertFalse(unconfigured.live_authorized)
        with self.assertRaises(ConnectionError):
            asyncio.run(unconfigured.submit_order("EUR/USD", "1m", "CALL", 25.0, 60))

        insecure = HttpBrokerConnector(base_url="http://remote-broker.example", api_token="secret_tok_999")
        self.assertFalse(asyncio.run(insecure.connect()))

        # 2. Fake transport verifying X-Idempotency-Key, credential redaction, timeout -> UNKNOWN, and reconcile
        calls = []
        secret_token = "super_secret_broker_tok_12345"

        def fake_transport(method, path, payload, headers, timeout):
            calls.append((method, path, payload, headers))
            if path == "/v1/health":
                return 200, {"status": "ok"}
            if path == "/v1/orders":
                corr = payload["correlation_id"]
                if corr == "corr_timeout":
                    return 504, {"detail": f"Upstream timeout using {secret_token}"}
                if corr == "corr_missing_oid":
                    return 200, {"entry_price": 1.0845, "message": "ok without id"}
                if corr == "corr_rejected":
                    return 422, {"detail": f"Margin error for token {secret_token}"}
                return 200, {
                    "broker_order_id": "brk_001",
                    "correlation_id": corr,
                    "status": "WON",
                    "lifecycle_state": "SETTLED",
                    "settlement_outcome": "WON",
                    "entry_price": 1.0845,
                    "exit_price": 1.0852,
                    "pnl": 21.25,
                    "message": "Settled cleanly",
                }
            if path.startswith("/v1/orders/") and "/reconcile" in path:
                return 200, {
                    "broker_order_id": "brk_timeout_resolved",
                    "correlation_id": "corr_timeout",
                    "status": "LOST",
                    "lifecycle_state": "SETTLED",
                    "settlement_outcome": "LOST",
                    "entry_price": 1.0845,
                    "exit_price": 1.0839,
                    "pnl": -25.0,
                    "message": "Reconciled after timeout",
                }
            return 404, {"detail": "Not found"}

        broker = HttpBrokerConnector(
            base_url="https://broker.iqtrading.example",
            api_token=secret_token,
            timeout_seconds=5.0,
            allow_live=True,
            transport=fake_transport,
        )
        self.assertTrue(asyncio.run(broker.connect()))
        self.assertTrue(broker.live_authorized)
        self.assertIn("LIVE_ORDERS", broker.get_capabilities())

        # Normal idempotent order submission
        res1 = asyncio.run(broker.submit_order("EUR/USD", "1m", "CALL", 25.0, 60, correlation_id="corr_ok_1"))
        res2 = asyncio.run(broker.submit_order("EUR/USD", "1m", "CALL", 25.0, 60, correlation_id="corr_ok_1"))
        self.assertEqual(res1.order_id, "brk_001")
        self.assertEqual(res1, res2)
        post_calls = [c for c in calls if c[0] == "POST" and c[2] and c[2].get("correlation_id") == "corr_ok_1"]
        self.assertEqual(len(post_calls), 1)
        self.assertEqual(post_calls[0][3]["X-Idempotency-Key"], "corr_ok_1")

        # Missing broker_order_id -> UNKNOWN (never treated as filled)
        unk_res = asyncio.run(broker.submit_order("EUR/USD", "1m", "CALL", 25.0, 60, correlation_id="corr_missing_oid"))
        self.assertEqual(unk_res.lifecycle_state, "UNKNOWN")
        self.assertEqual(unk_res.status, "UNKNOWN")

        # Secret redaction on 4xx rejection
        rej_res = asyncio.run(broker.submit_order("EUR/USD", "1m", "PUT", 25.0, 60, correlation_id="corr_rejected"))
        self.assertEqual(rej_res.lifecycle_state, "REJECTED")
        self.assertNotIn(secret_token, rej_res.message)
        self.assertIn("[REDACTED]", rej_res.message)

        # 504 timeout -> raises TimeoutError for UNKNOWN tracking, reconciled cleanly afterward
        with self.assertRaises(TimeoutError):
            asyncio.run(broker.submit_order("EUR/USD", "1m", "CALL", 25.0, 60, correlation_id="corr_timeout"))
        reconciled = asyncio.run(broker.reconcile_order("ord_local_t1", correlation_id="corr_timeout"))
        self.assertEqual(reconciled.lifecycle_state, "SETTLED")
        self.assertEqual(reconciled.settlement_outcome, "LOST")
        self.assertEqual(reconciled.pnl, -25.0)

    def test_phase9_failure_scenarios_stale_candles_and_emergency_stop(self) -> None:
        base_candles = _build_trending_candles(30, step=0.0002)

        # Duplicate timestamps rejected
        dup_candles = list(base_candles)
        dup_candles[12] = dict(dup_candles[11])
        dup_report = MarketIntelligenceEngine.inspect_candles(dup_candles, expected_timeframe_sec=60)
        self.assertFalse(dup_report.valid)
        self.assertEqual(dup_report.duplicate_count, 1)

        # Corrupted OHLC bounds rejected
        corrupt = list(base_candles)
        bad_bar = dict(corrupt[15])
        bad_bar["high"] = bad_bar["low"] - 0.001
        corrupt[15] = bad_bar
        corrupt_report = MarketIntelligenceEngine.inspect_candles(corrupt, expected_timeframe_sec=60)
        self.assertFalse(corrupt_report.valid)

        # Gap detection flagged accurately
        gapped = [dict(c) for c in base_candles]
        for i in range(20, len(gapped)):
            gapped[i]["timestamp"] += 600_000  # 10m gap on 1m timeframe
        gap_report = MarketIntelligenceEngine.inspect_candles(gapped, expected_timeframe_sec=60)
        self.assertTrue(gap_report.valid)
        self.assertGreaterEqual(gap_report.gap_count, 1)

        # Insufficient bars -> MarketIntelligence rejects (<25) and <2 bars triggers UNKNOWN + NO_TRADE
        short_dq = MarketIntelligenceEngine.inspect_candles(base_candles[:10], expected_timeframe_sec=60)
        self.assertFalse(short_dq.valid)
        short_snap = TechnicalAnalysisEngine.analyze(base_candles[:1], self.strategy)
        self.assertEqual(short_snap.regime, MarketRegime.UNKNOWN)
        short_signal = AISignalEngine.evaluate(base_candles[:1], short_snap, self.strategy)
        self.assertEqual(short_signal.direction, TradeDirection.NO_TRADE)

        # Emergency stop & unauthorized LIVE fail closed
        stopped = RiskManagementEngine.validate_order(
            policy=RiskPolicyConfig(emergency_stopped=True),
            total_trades_today=0,
            net_pnl_today=0.0,
            consecutive_losses=0,
            open_exposure=0.0,
            requested_amount=25.0,
            direction=TradeDirection.CALL,
            mode=ExecutionMode.SIMULATION,
            live_authorized=False,
            last_loss_epoch_ms=None,
        )
        self.assertFalse(stopped.allowed)

        live_blocked = RiskManagementEngine.validate_order(
            policy=RiskPolicyConfig(emergency_stopped=False),
            total_trades_today=0,
            net_pnl_today=0.0,
            consecutive_losses=0,
            open_exposure=0.0,
            requested_amount=25.0,
            direction=TradeDirection.CALL,
            mode=ExecutionMode.LIVE,
            live_authorized=False,
            last_loss_epoch_ms=None,
        )
        self.assertFalse(live_blocked.allowed)

    def test_phase10_broker_dry_run_probe_and_security_guards(self) -> None:
        # 1. SimulationConnector dry-run keeps SIMULATION locked and succeeds without placing orders
        sim_report = asyncio.run(
            run_broker_dry_run_probe(
                connector=self.connector,
                allow_live_trading=False,
                instrument="EUR/USD",
            )
        )
        self.assertTrue(sim_report["connected"])
        self.assertTrue(sim_report["dry_run_passed"])
        self.assertFalse(sim_report["live_authorized"])
        self.assertTrue(sim_report["simulation_locked"])
        self.assertGreater(sim_report["market_price"], 0.0)
        self.assertGreater(sim_report["balance"], 0.0)

        # 2. Disconnected HttpBrokerConnector fails dry-run safely & stays SIMULATION locked
        disconnected_http = HttpBrokerConnector(base_url="", api_token="", allow_live=False)
        disc_report = asyncio.run(
            run_broker_dry_run_probe(
                connector=disconnected_http,
                allow_live_trading=False,
                instrument="EUR/USD",
            )
        )
        self.assertFalse(disc_report["connected"])
        self.assertFalse(disc_report["dry_run_passed"])
        self.assertTrue(disc_report["simulation_locked"])

        # 3. Connected HttpBrokerConnector dry-run executes ONLY read-only probes (never POST /v1/orders)
        seen_paths = []

        def dry_run_transport(method, path, payload, headers, timeout):
            seen_paths.append((method, path))
            if path == "/v1/health":
                return 200, {"status": "ok"}
            if path.startswith("/v1/market/tick"):
                return 200, {"price": 1.0847, "timestamp": 1700000000000, "payout_rate": 0.85}
            if path == "/v1/account/balance":
                return 200, {"balance": 2500.0}
            raise AssertionError(f"Unexpected mutating path during dry-run: {method} {path}")

        connected_http = HttpBrokerConnector(
            base_url="https://broker.iqtrading.example",
            api_token="broker_secret_123",
            allow_live=False,
            transport=dry_run_transport,
        )
        self.assertTrue(asyncio.run(connected_http.connect()))
        http_report = asyncio.run(
            run_broker_dry_run_probe(
                connector=connected_http,
                allow_live_trading=False,
                instrument="EUR/USD",
            )
        )
        self.assertTrue(http_report["connected"])
        self.assertTrue(http_report["dry_run_passed"])
        self.assertTrue(http_report["simulation_locked"])
        self.assertAlmostEqual(http_report["balance"], 2500.0, places=2)
        self.assertFalse(any(p[0] == "POST" for p in seen_paths))

        # 4. Bearer token security checks: production fail-closed & constant-time verification
        ok_prod, code_prod, _ = verify_bearer_credentials(None, expected_token="", app_env="production")
        self.assertFalse(ok_prod)
        self.assertEqual(code_prod, 500)

        ok_missing, code_missing, _ = verify_bearer_credentials(
            None, expected_token="unit_test_secret_token", app_env="development"
        )
        self.assertFalse(ok_missing)
        self.assertEqual(code_missing, 401)

        ok_wrong, code_wrong, _ = verify_bearer_credentials(
            "wrong_token", expected_token="unit_test_secret_token", app_env="development"
        )
        self.assertFalse(ok_wrong)
        self.assertEqual(code_wrong, 401)

        ok_valid, code_valid, _ = verify_bearer_credentials(
            "unit_test_secret_token", expected_token="unit_test_secret_token", app_env="production"
        )
        self.assertTrue(ok_valid)
        self.assertEqual(code_valid, 200)

    def test_iqair_client(self):
        client = IQAirClient(api_key="")
        res = asyncio.run(client.get_city_air_quality("London", "London", "United Kingdom"))
        self.assertTrue(res["success"])
        self.assertIn("aqi_us", res)
        self.assertIn("macro_impact_score", res)

    def test_iqoption_broker_connector(self):
        from app.connectors.iqoption_broker import (
            IQOptionAuthError,
            TwoFactorRequiredError,
            compute_iq_expiration_timestamp,
            extract_practice_balance,
        )

        # 1. Pure helper verification: expiration cutoff & strict type==4 isolation
        exp1, otype1 = compute_iq_expiration_timestamp(1_700_000_020, 60)  # 40s past minute -> 20s left (<30s) -> +2m
        self.assertEqual(otype1, 3)
        self.assertEqual(exp1 % 60, 0)
        self.assertEqual(exp1, 1_700_000_100)

        exp_ge30, otype_ge30 = compute_iq_expiration_timestamp(1_700_000_000, 60)  # 20s past minute -> 40s left (>=30s) -> +1m
        self.assertEqual(otype_ge30, 3)
        self.assertEqual(exp_ge30, 1_700_000_040)

        exp2, otype2 = compute_iq_expiration_timestamp(1_700_000_010, 600)  # 10m -> Binary (type 1)
        self.assertEqual(otype2, 1)
        self.assertEqual(exp2 % 900, 0)
        self.assertGreaterEqual(exp2 - 1_700_000_010, 300)

        with self.assertRaises(IQOptionAuthError):
            extract_practice_balance([{"id": 1001, "type": 1, "amount": 500.0, "currency": "USD"}])

        bal_id, bal_amt, bal_cur = extract_practice_balance(
            [
                {"id": 1001, "type": 1, "amount": 999999.0, "currency": "USD"},
                {"id": 44444, "type": 4, "amount": 8750.5, "currency": "USD"},
            ]
        )
        self.assertEqual(bal_id, 44444)
        self.assertAlmostEqual(bal_amt, 8750.5, places=2)
        self.assertEqual(bal_cur, "USD")

        # Invalid email fail-closed check
        bad_connector = IQOptionBrokerConnector(email="invalid-email", password="pw", balance_mode="PRACTICE")
        with self.assertRaises(ValueError):
            asyncio.run(bad_connector.connect())

        class _FakeIqWs:
            def __init__(self, reject_primary_candles: bool = False):
                self._queue: asyncio.Queue[str] = asyncio.Queue()
                self._reject_primary = reject_primary_candles
                self.practice_balance = 8750.5
                self.sent_open_bodies: List[Dict[str, Any]] = []
                self.option_closed = False

            async def send(self, raw: str) -> None:
                frame = json.loads(raw)
                name = frame.get("name")
                rid = frame.get("request_id")
                msg = frame.get("msg")
                if name == "ssid":
                    await self._queue.put(json.dumps({"name": "ssid", "request_id": rid, "msg": True}))
                elif name == "sendMessage" and isinstance(msg, dict):
                    mname = msg.get("name")
                    body = msg.get("body", {})
                    if mname == "internal-billing.get-balances":
                        await self._queue.put(
                            json.dumps(
                                {
                                    "name": "balances",
                                    "request_id": rid,
                                    "msg": [
                                        {"id": 11111, "type": 1, "amount": 50.0, "currency": "USD"},
                                        {"id": 44444, "type": 4, "amount": self.practice_balance, "currency": "USD"},
                                    ],
                                }
                            )
                        )
                    elif mname == "get-initialization-data":
                        await self._queue.put(
                            json.dumps(
                                {
                                    "name": "initialization-data",
                                    "request_id": rid,
                                    "msg": {
                                        "turbo": {
                                            "actives": {
                                                "1": {
                                                    "id": 1,
                                                    "name": "front.EURUSD",
                                                    "enabled": True,
                                                    "is_suspended": False,
                                                    "option": {"profit": {"commission": 15}},
                                                },
                                                "76": {
                                                    "id": 76,
                                                    "name": "front.EURUSD-OTC",
                                                    "enabled": True,
                                                    "is_suspended": False,
                                                    "option": {"profit": {"commission": 13}},
                                                },
                                            }
                                        },
                                        "binary": {"actives": {}},
                                    },
                                }
                            )
                        )
                    elif mname == "get-candles":
                        aid = body.get("active_id")
                        if self._reject_primary and aid == 1:
                            candles_payload: List[Dict[str, Any]] = []
                        else:
                            now_s = int(time.time()) - 30 * 60
                            candles_payload = [
                                {
                                    "from": now_s + i * 60,
                                    "open": 1.0840 + i * 0.0001,
                                    "close": 1.0841 + i * 0.0001,
                                    "max": 1.0843 + i * 0.0001,
                                    "min": 1.0839 + i * 0.0001,
                                    "volume": 120.0,
                                }
                                for i in range(30)
                            ]
                        await self._queue.put(
                            json.dumps({"name": "candles", "request_id": rid, "msg": {"candles": candles_payload}})
                        )
                    elif mname == "binary-options.open-option":
                        self.sent_open_bodies.append(body)
                        if int(body.get("active_id", 0)) == 1:
                            await self._queue.put(
                                json.dumps(
                                    {
                                        "name": "option-rejected",
                                        "request_id": rid,
                                        "status": 4101,
                                        "msg": {"message": "Cannot purchase an option (the asset is not available at the moment)."},
                                    }
                                )
                            )
                        else:
                            self.practice_balance = round(self.practice_balance - float(body["price"]), 2)
                            await self._queue.put(
                                json.dumps(
                                    {
                                        "name": "option-opened",
                                        "request_id": rid,
                                        "status": 2000,
                                        "msg": {"id": 987654321, "value": 1.0865, "amount": body["price"]},
                                    }
                                )
                            )
                    elif mname == "binary-options.get-option":
                        self.practice_balance = 8750.5 + 42.5
                        await self._queue.put(
                            json.dumps(
                                {
                                    "name": "option",
                                    "request_id": rid,
                                    "msg": {
                                        "id": 987654321,
                                        "is_closed": True,
                                        "win": "win",
                                        "amount": 50.0,
                                        "win_amount": 92.5,
                                        "value": 1.0865,
                                        "close_value": 1.0872,
                                    },
                                }
                            )
                        )

            async def recv(self) -> str:
                return await self._queue.get()

            async def close(self) -> None:
                await self._queue.put("")

        async def fake_http_success(_method: str, url: str, payload: Dict[str, Any], _timeout: float):
            if "login" in url:
                if payload.get("password") == "wrong_pw":
                    return 401, {"code": "invalid_credentials", "message": f"Bad pass {payload.get('password')}"}, {}
                if payload.get("identifier") == "2fa@iqoption.com":
                    return 200, {"code": "verify_required", "data": {"token": "tf_tok_99", "method": "sms"}}, {}
                return 200, {"code": "success", "data": {"ssid": "real_iq_ssid_abc"}}, {}
            if "verify/2fa" in url:
                if payload.get("code") == "123456" and payload.get("token") == "tf_tok_99":
                    return 200, {"code": "success", "data": {"ssid": "real_iq_ssid_2fa"}}, {}
                return 401, {"code": "invalid_code", "message": "Invalid 2FA code"}, {}
            return 404, {}, {}

        fake_ws = _FakeIqWs(reject_primary_candles=True)

        async def fake_ws_factory(_url: str):
            return fake_ws

        async def run_test():
            # 2a. Fail-closed on bad password + secret redaction
            bad_pw = IQOptionBrokerConnector(
                email="trader.practice@iqoption.com",
                password="wrong_pw",
                balance_mode="PRACTICE",
                http_transport=fake_http_success,
                ws_factory=fake_ws_factory,
            )
            with self.assertRaises(IQOptionAuthError) as ctx:
                await bad_pw.connect()
            self.assertNotIn("wrong_pw", str(ctx.exception))

            # 2b. 2FA challenge -> OTP verification
            twofa_conn = IQOptionBrokerConnector(
                email="2fa@iqoption.com",
                password="secret_pw",
                balance_mode="PRACTICE",
                http_transport=fake_http_success,
                ws_factory=fake_ws_factory,
            )
            with self.assertRaises(TwoFactorRequiredError) as tf_exc:
                await twofa_conn.connect()
            self.assertEqual(tf_exc.exception.token, "tf_tok_99")

            twofa_ok = IQOptionBrokerConnector(
                email="2fa@iqoption.com",
                password="",
                otp_code="123456",
                two_factor_token="tf_tok_99",
                balance_mode="PRACTICE",
                http_transport=fake_http_success,
                ws_factory=fake_ws_factory,
            )
            self.assertTrue(await twofa_ok.connect())
            await twofa_ok.disconnect()

            # 2c. Full Practice workflow: connect -> real balance -> OTC fallback candles -> submit PENDING -> reconcile WON
            connector = IQOptionBrokerConnector(
                email="trader.practice@iqoption.com",
                password="demo_password_secret",
                balance_mode="PRACTICE",
                http_transport=fake_http_success,
                ws_factory=fake_ws_factory,
            )
            self.assertEqual(connector.email_masked, "tr***@iqoption.com")
            self.assertIn("REAL_IQOPTION_PRACTICE", connector.get_capabilities())
            self.assertTrue(await connector.connect())
            self.assertTrue(connector.connected)
            self.assertFalse(connector.live_authorized)
            self.assertEqual(connector.practice_balance_id, 44444)
            self.assertTrue(connector.session_id.startswith("iq_prac_"))

            balance = await connector.get_balance()
            self.assertAlmostEqual(balance, 8750.5, places=2)

            candles = await connector.get_candles("EUR/USD", "1m", limit=30)
            self.assertEqual(len(candles), 30)

            dry_run = await run_broker_dry_run_probe(
                connector=connector,
                allow_live_trading=False,
                instrument="EUR/USD",
            )
            self.assertTrue(dry_run["connected"])
            self.assertTrue(dry_run["dry_run_passed"])
            self.assertTrue(dry_run["simulation_locked"])

            order = await connector.submit_order("EUR/USD", "1m", "CALL", 50.0, 60, "corr_123")
            self.assertEqual(order.status, "PENDING")
            self.assertEqual(order.lifecycle_state, "PENDING")
            self.assertEqual(order.broker_order_id, "987654321")
            self.assertEqual(fake_ws.sent_open_bodies[0]["user_balance_id"], 44444)

            settled = await connector.reconcile_order(order.order_id, correlation_id="corr_123")
            self.assertEqual(settled.status, "WON")
            self.assertEqual(settled.lifecycle_state, "SETTLED")
            self.assertAlmostEqual(settled.pnl, 42.5, places=2)
            self.assertAlmostEqual(await connector.get_balance(), 8793.0, places=2)

            await connector.disconnect()
            self.assertFalse(connector.connected)
            self.assertEqual(connector.session_id, "")

        asyncio.run(run_test())

    def test_practice_auth_endpoints_and_connector_swap(self):
        try:
            from fastapi.testclient import TestClient  # type: ignore
        except ImportError:
            self.skipTest("fastapi is not installed in this Android build container")
            return

        import tempfile
        from pathlib import Path
        from unittest.mock import patch
        from app.config import Settings
        from app.connectors.iqoption_broker import IQOptionBrokerConnector as RealIqCls
        from app.database import Base, create_engine_and_session, get_db
        from app.main import create_app

        class _MockWs:
            def __init__(self):
                self._q: asyncio.Queue[str] = asyncio.Queue()

            async def send(self, raw: str) -> None:
                f = json.loads(raw)
                rid = f.get("request_id")
                if f.get("name") == "ssid":
                    await self._q.put(json.dumps({"name": "ssid", "request_id": rid, "msg": True}))
                else:
                    mname = f["msg"]["name"]
                    if mname == "internal-billing.get-balances":
                        await self._q.put(
                            json.dumps(
                                {
                                    "name": "balances",
                                    "request_id": rid,
                                    "msg": [{"id": 44444, "type": 4, "amount": 12500.0, "currency": "USD"}],
                                }
                            )
                        )
                    elif mname == "get-candles":
                        now_s = int(time.time()) - 1800
                        c_list = [
                            {"from": now_s + i * 60, "open": 1.084, "close": 1.085, "max": 1.086, "min": 1.083, "volume": 100}
                            for i in range(30)
                        ]
                        await self._q.put(json.dumps({"name": "candles", "request_id": rid, "msg": {"candles": c_list}}))
                    elif mname == "binary-options.open-option":
                        await self._q.put(
                            json.dumps({"name": "opened", "request_id": rid, "status": 2000, "msg": {"id": 777, "value": 1.085}})
                        )

            async def recv(self) -> str:
                return await self._q.get()

            async def close(self) -> None:
                await self._q.put("")

        async def _fake_http(_m: str, _url: str, _p: Dict[str, Any], _t: float):
            return 200, {"code": "success", "data": {"ssid": "mock_ssid"}}, {}

        async def _fake_ws(_u: str):
            return _MockWs()

        def _make_patched_connector(**kwargs):
            kwargs["http_transport"] = _fake_http
            kwargs["ws_factory"] = _fake_ws
            return RealIqCls(**kwargs)

        with tempfile.TemporaryDirectory() as tmpdir:
            db_path = Path(tmpdir) / "practice_test.db"
            artifacts_dir = Path(tmpdir) / "artifacts"
            artifacts_dir.mkdir(parents=True, exist_ok=True)
            test_settings = Settings(
                app_env="development",
                database_url=f"sqlite:///{db_path}",
                api_bearer_token="unit_test_bearer_token",
                allow_live_trading=False,
                broker_adapter="simulation",
                model_artifacts_dir=str(artifacts_dir),
            )
            test_engine, test_session_local = create_engine_and_session(test_settings.database_url)
            app = create_app(custom_settings=test_settings)
            Base.metadata.create_all(bind=test_engine)

            def override_db():
                db = test_session_local()
                try:
                    yield db
                finally:
                    db.close()

            app.dependency_overrides[get_db] = override_db
            headers = {"Authorization": "Bearer unit_test_bearer_token"}
            secret_pw = "MySuperSecretPracticePassword99!"

            with patch("app.main.IQOptionBrokerConnector", side_effect=_make_patched_connector):
                with TestClient(app) as client:
                    bad_email = client.post(
                        "/api/v1/auth/practice-login",
                        json={"email": "not-an-email", "password": secret_pw, "account_type": "PRACTICE"},
                        headers=headers,
                    )
                    self.assertEqual(bad_email.status_code, 400)

                    login_res = client.post(
                        "/api/v1/auth/practice-login",
                        json={
                            "email": "alex.quant@iqoption.com",
                            "password": secret_pw,
                            "account_type": "PRACTICE",
                        },
                        headers=headers,
                    )
                    self.assertEqual(login_res.status_code, 200, login_res.text)
                    body = login_res.json()
                    self.assertTrue(body["authenticated"])
                    self.assertTrue(body["connected"])
                    self.assertTrue(body["simulation_locked"])
                    self.assertEqual(body["account_type"], "PRACTICE")
                    self.assertEqual(body["balance_id"], 44444)
                    self.assertEqual(body["email_masked"], "al***@iqoption.com")
                    self.assertAlmostEqual(body["balance"], 12500.0, places=2)
                    self.assertNotIn(secret_pw, login_res.text)

                    logout_res = client.post("/api/v1/auth/practice-logout", headers=headers)
                    self.assertEqual(logout_res.status_code, 200)
                    self.assertFalse(logout_res.json()["authenticated"])
                    self.assertTrue(logout_res.json()["simulation_locked"])

            test_engine.dispose()

    def test_terminal_commands_registry_and_parser(self):
        from app.engines.terminal_commands import (
            COMMAND_CATALOG,
            parse_terminal_command,
            resolve_asset_symbol,
        )

        self.assertGreaterEqual(len(COMMAND_CATALOG), 25)
        self.assertEqual(resolve_asset_symbol("eurusd-otc"), "EUR/USD-OTC")
        self.assertEqual(resolve_asset_symbol("btcusd"), "BTC/USD")
        self.assertIsNone(resolve_asset_symbol("INVALID/ASSET"))

        buy_parsed = parse_terminal_command("/buy 25")
        self.assertTrue(buy_parsed.valid)
        self.assertEqual(buy_parsed.name, "call")
        self.assertEqual(buy_parsed.args, ["25"])

        stop_parsed = parse_terminal_command("kill")
        self.assertTrue(stop_parsed.valid)
        self.assertEqual(stop_parsed.name, "stop")

        invalid_parsed = parse_terminal_command("unknown_cmd arg1")
        self.assertFalse(invalid_parsed.valid)
        self.assertIn("Unknown command", invalid_parsed.error or "")

    def test_order_rejection_fixes_blitz30_schedule_and_profit_retry(self):
        from app.connectors.iqoption_broker import (
            compute_iq_expiration_timestamp,
            is_within_iq_schedule,
            normalize_iq_ticker,
        )

        # 1. "(OTC)" normalization & schedule window enforcement
        self.assertEqual(normalize_iq_ticker("EUR/USD (OTC)"), "EURUSD-OTC")
        self.assertEqual(normalize_iq_ticker("front.GBPUSD OTC"), "GBPUSD-OTC")
        self.assertFalse(is_within_iq_schedule([[1699990000, 1699995000]], 1700000000))
        self.assertTrue(is_within_iq_schedule([[1699990000, 1700010000]], 1700000000))

        # 2. 35s expiration cutoff avoids in-flight expiry rejection at 32s left
        exp_32s, otype_32s = compute_iq_expiration_timestamp(1_700_000_028, 30)
        self.assertEqual(otype_32s, 3)
        self.assertEqual(exp_32s, 1_700_000_100)

        # 3. SimulationConnector accepts 30s Blitz expiry and schemas allow >= 30s
        from app.connectors.simulation import SimulationConnector

        sim_conn = SimulationConnector()
        asyncio.run(sim_conn.connect())
        sim_res = asyncio.run(
            sim_conn.submit_order("EUR/USD-OTC", "1m", "CALL", 25.0, 30, "corr_sim_blitz_30")
        )
        self.assertIn(sim_res.lifecycle_state, ("SETTLED", "PENDING"))

        try:
            from app.schemas import OrderSubmitRequest  # type: ignore
            req = OrderSubmitRequest(
                instrument="EUR/USD-OTC",
                timeframe="1m",
                direction="CALL",
                amount=25.0,
                expiry_seconds=30,
                mode="SIMULATION",
            )
            self.assertEqual(req.expiry_seconds, 30)
        except ImportError:
            pass

        # 4. Connector refreshes init snapshot & retries when profit_percent changes on rejection
        class _ProfitRefreshWs:
            def __init__(self) -> None:
                self._queue: asyncio.Queue[str] = asyncio.Queue()
                self.init_calls = 0
                self.open_attempts: List[Dict[str, Any]] = []

            async def send(self, raw: str) -> None:
                frame = json.loads(raw)
                name = frame.get("name")
                rid = frame.get("request_id")
                msg = frame.get("msg")
                if name == "ssid":
                    await self._queue.put(json.dumps({"name": "ssid", "request_id": rid, "msg": True}))
                    return
                mname = msg.get("name")
                if mname == "internal-billing.get-balances":
                    await self._queue.put(
                        json.dumps(
                            {
                                "name": "balances",
                                "request_id": rid,
                                "msg": [{"id": 44444, "type": 4, "amount": 9000.0, "currency": "USD"}],
                            }
                        )
                    )
                elif mname == "get-initialization-data":
                    self.init_calls += 1
                    commission = 15 if self.init_calls == 1 else 20  # 85% -> 80% on refresh
                    await self._queue.put(
                        json.dumps(
                            {
                                "name": "initialization-data",
                                "request_id": rid,
                                "msg": {
                                    "turbo": {
                                        "actives": {
                                            "76": {
                                                "id": 76,
                                                "name": "front.EURUSD-OTC",
                                                "enabled": True,
                                                "is_suspended": False,
                                                "option": {"profit": {"commission": commission}},
                                            }
                                        }
                                    },
                                    "binary": {"actives": {}},
                                },
                            }
                        )
                    )
                elif mname == "get-candles":
                    now_s = int(time.time()) - 1800
                    c_list = [
                        {"from": now_s + i * 60, "open": 1.084, "close": 1.085, "max": 1.086, "min": 1.083, "volume": 100}
                        for i in range(30)
                    ]
                    await self._queue.put(json.dumps({"name": "candles", "request_id": rid, "msg": {"candles": c_list}}))
                elif mname == "binary-options.open-option":
                    body = msg.get("body", {})
                    self.open_attempts.append(body)
                    if int(body.get("profit_percent", 0)) == 85:
                        await self._queue.put(
                            json.dumps(
                                {
                                    "name": "option-rejected",
                                    "request_id": rid,
                                    "status": 4001,
                                    "msg": {"error": "Incorrect profit percent"},
                                }
                            )
                        )
                    else:
                        await self._queue.put(
                            json.dumps(
                                {
                                    "name": "option-opened",
                                    "request_id": rid,
                                    "status": 2000,
                                    "msg": {"id": 555666, "value": 1.085},
                                }
                            )
                        )

            async def recv(self) -> str:
                return await self._queue.get()

            async def close(self) -> None:
                await self._queue.put("")

        fake_ws = _ProfitRefreshWs()

        async def _http_ok(_m: str, _u: str, _p: Dict[str, Any], _t: float):
            return 200, {"code": "success", "data": {"ssid": "ssid_profit_retry"}}, {}

        async def _ws_ok(_u: str):
            return fake_ws

        async def run_retry_test() -> None:
            conn = IQOptionBrokerConnector(
                email="retry.test@iqoption.com",
                password="pw_secret",
                balance_mode="PRACTICE",
                http_transport=_http_ok,
                ws_factory=_ws_ok,
            )
            self.assertTrue(await conn.connect())
            res = await conn.submit_order("EUR/USD-OTC", "1m", "CALL", 25.0, 30, "corr_blitz_30")
            self.assertEqual(res.status, "PENDING")
            self.assertEqual(res.broker_order_id, "555666")
            self.assertGreaterEqual(len(fake_ws.open_attempts), 2)
            self.assertEqual(fake_ws.open_attempts[0]["profit_percent"], 85)
            self.assertEqual(fake_ws.open_attempts[-1]["profit_percent"], 80)
            await conn.disconnect()

        asyncio.run(run_retry_test())

    def test_adaptive_strategy_bayesian_shrinkage_and_degradation_rotation(self) -> None:
        candles = _build_trending_candles(90, step=0.00025, tf_ms=60_000)

        class _FakeSettledOrder:
            def __init__(self, status: str, pnl: float, amount: float, strategy_name: str, market_regime: str) -> None:
                self.status = status
                self.pnl = pnl
                self.amount = amount
                self.strategy_name = strategy_name
                self.market_regime = market_regime
                self.message = strategy_name

        losses = [
            _FakeSettledOrder("LOST", -25.0, 25.0, "EMA Trend Following", "STRONG_TREND")
            for _ in range(8)
        ]
        engine = StrategySelectionEngine()
        report = engine.select_strategy(
            candles=candles,
            current_regime=MarketRegime.STRONG_TREND,
            auto_select=True,
            orders=losses,
        )
        ema_mod = next(m for m in report.strategies if m.strategy_id == "ema_trend_following")
        self.assertEqual(ema_mod.health_status, "DEGRADED")
        self.assertEqual(ema_mod.empirical_settled_trades, 8)
        self.assertEqual(ema_mod.regime_empirical_trades, 8)
        self.assertLess(ema_mod.bayesian_expected_value, 0.0)
        self.assertFalse(ema_mod.selected)
        chosen = next(m for m in report.strategies if m.selected)
        self.assertNotEqual(chosen.health_status, "DEGRADED")

    def test_risk_engine_enforces_max_drawdown(self) -> None:
        policy = RiskPolicyConfig(
            max_trade_amount=50.0,
            max_daily_loss=250.0,
            max_drawdown=120.0,
            max_consecutive_losses=5,
            max_daily_trades=20,
            max_portfolio_exposure=300.0,
            cooldown_minutes=0,
            emergency_stopped=False,
        )
        ok_decision = RiskManagementEngine.validate_order(
            policy=policy,
            total_trades_today=4,
            net_pnl_today=-35.0,
            consecutive_losses=1,
            open_exposure=0.0,
            requested_amount=25.0,
            direction=TradeDirection.CALL,
            mode=ExecutionMode.SIMULATION,
            live_authorized=False,
            last_loss_epoch_ms=None,
            peak_drawdown=90.0,
        )
        self.assertTrue(ok_decision.allowed)

        blocked_decision = RiskManagementEngine.validate_order(
            policy=policy,
            total_trades_today=6,
            net_pnl_today=-35.0,
            consecutive_losses=1,
            open_exposure=0.0,
            requested_amount=25.0,
            direction=TradeDirection.CALL,
            mode=ExecutionMode.SIMULATION,
            live_authorized=False,
            last_loss_epoch_ms=None,
            peak_drawdown=125.0,
        )
        self.assertFalse(blocked_decision.allowed)
        self.assertIn("Max drawdown limit reached", blocked_decision.reason)
        self.assertEqual(blocked_decision.remaining_loss_budget, 0.0)


if __name__ == "__main__":
    unittest.main()
