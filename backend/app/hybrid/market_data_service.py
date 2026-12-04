"""Orchestrates broker read-only market data into health, quality and features."""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Optional

from .ai_signal_gateway import FeatureBuilder, FeatureSet
from .market_data_health import MarketDataHealth, MarketDataHealthMonitor, MarketDataState
from .market_data_pipeline import MarketDataBatch, MarketDataPipeline
from .session_manager import PracticeSessionManager


@dataclass(frozen=True, slots=True)
class MarketDataSnapshot:
    provider: str
    asset_id: str
    timeframe: str
    batch: MarketDataBatch
    health: MarketDataHealth
    features: Optional[FeatureSet]
    error: Optional[str] = None

    @property
    def strategy_eligible(self) -> bool:
        return self.batch.strategy_eligible and self.health.state == MarketDataState.DATA_AVAILABLE and self.features is not None


class HybridMarketDataService:
    """Read-only path: active verified Practice session -> pipeline -> features."""

    def __init__(
        self,
        sessions: PracticeSessionManager,
        *,
        pipeline: Optional[MarketDataPipeline] = None,
        health_monitor: Optional[MarketDataHealthMonitor] = None,
        feature_builder: Optional[FeatureBuilder] = None,
    ) -> None:
        self.sessions = sessions
        self.pipeline = pipeline or MarketDataPipeline()
        self.health_monitor = health_monitor or MarketDataHealthMonitor()
        self.feature_builder = feature_builder or FeatureBuilder(
            minimum_candles=self.pipeline.minimum_candles
        )

    async def fetch(
        self, asset_id: str, timeframe: str, *, limit: int = 80,
        now: Optional[datetime] = None,
    ) -> MarketDataSnapshot:
        observed = now or datetime.now(timezone.utc)
        if observed.tzinfo is None:
            raise ValueError("now must be timezone-aware")
        adapter = self.sessions.require_active()
        try:
            candles = await adapter.get_candles(asset_id, timeframe, limit)
        except ConnectionError as exc:
            empty = self.pipeline.ingest([], now=observed)
            health = self.health_monitor.evaluate(
                connected=False, candles=[], now=observed, api_error=str(exc)
            )
            return MarketDataSnapshot(adapter.provider_name, asset_id, timeframe, empty, health, None, str(exc))
        except Exception as exc:
            empty = self.pipeline.ingest([], now=observed)
            health = self.health_monitor.evaluate(
                connected=True, candles=[], now=observed, api_error=f"{type(exc).__name__}: {exc}"
            )
            return MarketDataSnapshot(adapter.provider_name, asset_id, timeframe, empty, health, None, str(exc))

        batch = self.pipeline.ingest(candles, now=observed)
        health = self.health_monitor.evaluate(
            connected=adapter.state.value == "READY",
            candles=batch.candles, now=observed,
        )
        features = None
        if batch.strategy_eligible and health.state == MarketDataState.DATA_AVAILABLE:
            try:
                features = self.feature_builder.build(batch)
            except Exception as exc:
                health = MarketDataHealth(
                    MarketDataState.API_ERROR, observed.astimezone(timezone.utc),
                    detail=f"Feature construction failed: {type(exc).__name__}: {exc}",
                )
        return MarketDataSnapshot(
            adapter.provider_name, asset_id, timeframe, batch, health, features
        )
