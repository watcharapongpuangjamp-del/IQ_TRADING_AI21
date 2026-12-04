from datetime import datetime, timezone, timedelta

import pytest

from app.hybrid.contracts import BrokerSessionState
from app.hybrid.market_data_pipeline import MarketDataPipeline
from app.hybrid.market_data_service import HybridMarketDataService
from app.hybrid.session_manager import PracticeSessionManager
from test_hybrid_market_data_pipeline import make_candles, NOW
from app.hybrid.market_data_health import MarketDataState


class FakeAdapter:
    provider_name = "fake-practice"
    state = BrokerSessionState.READY

    async def connect_practice(self, email, password): pass
    async def verify_practice(self): return {"account_mode": "PRACTICE"}
    async def disconnect(self): self.state = BrokerSessionState.DISCONNECTED
    async def get_balance(self): return 10000
    async def get_assets(self): return []
    async def get_candles(self, instrument, timeframe, limit):
        return make_candles()[:limit]


@pytest.mark.asyncio
async def test_service_fetches_and_builds_features_only_after_quality_gate():
    sessions = PracticeSessionManager()
    adapter = FakeAdapter()
    await sessions.connect(adapter, "test", "test")
    service = HybridMarketDataService(sessions, pipeline=MarketDataPipeline(minimum_candles=20))
    snapshot = await service.fetch("76", "1m", now=NOW)
    assert snapshot.health.state == MarketDataState.DATA_AVAILABLE
    assert snapshot.features is not None
    assert snapshot.strategy_eligible


@pytest.mark.asyncio
async def test_service_blocks_when_market_data_is_stale():
    sessions = PracticeSessionManager()
    adapter = FakeAdapter()
    await sessions.connect(adapter, "test", "test")
    service = HybridMarketDataService(sessions, pipeline=MarketDataPipeline(minimum_candles=20))
    snapshot = await service.fetch("76", "1m", now=NOW + timedelta(minutes=10))
    assert snapshot.health.state == MarketDataState.STALE_DATA
    assert snapshot.features is None
    assert not snapshot.strategy_eligible


@pytest.mark.asyncio
async def test_service_requires_verified_active_session():
    service = HybridMarketDataService(PracticeSessionManager())
    with pytest.raises(ConnectionError):
        await service.fetch("76", "1m", now=NOW)
