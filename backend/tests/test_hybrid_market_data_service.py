from datetime import datetime, timezone, timedelta
from decimal import Decimal

import pytest

from app.hybrid.contracts import BrokerSessionState
from app.hybrid.market_data_health import MarketDataState
from app.hybrid.market_data_pipeline import MarketDataPipeline
from app.hybrid.market_data_service import HybridMarketDataService
from app.hybrid.models import Candle
from app.hybrid.session_manager import PracticeSessionManager


NOW = datetime(2026, 12, 4, 12, 0, tzinfo=timezone.utc)


def make_candles(count=25):
    start = NOW - timedelta(minutes=count - 1)
    rows = []
    for i in range(count):
        price = Decimal("1.1000") + Decimal(i) / Decimal("10000")
        rows.append(Candle(
            provider="fake-practice", asset_id="76", timeframe_seconds=60,
            timestamp=start + timedelta(minutes=i), open=price,
            high=price + Decimal("0.0002"), low=price - Decimal("0.0002"),
            close=price + Decimal("0.0001"), volume=Decimal("10"),
        ))
    return rows


class FakeAdapter:
    provider_name = "fake-practice"
    state = BrokerSessionState.DISCONNECTED

    async def connect_practice(self, email, password):
        self.state = BrokerSessionState.READY
    async def verify_practice(self):
        return {"account_mode": "PRACTICE"}
    async def disconnect(self):
        self.state = BrokerSessionState.DISCONNECTED
    async def get_balance(self):
        return 10000
    async def get_assets(self):
        return []
    async def get_candles(self, instrument, timeframe, limit):
        return make_candles()[:limit]


async def active_sessions():
    sessions = PracticeSessionManager()
    adapter = FakeAdapter()
    await sessions.connect(adapter, "test", "test")
    return sessions


@pytest.mark.asyncio
async def test_service_builds_features_only_after_quality_and_freshness_pass():
    sessions = await active_sessions()
    service = HybridMarketDataService(sessions, pipeline=MarketDataPipeline(minimum_candles=20))
    snapshot = await service.fetch("76", "1m", now=NOW)
    assert snapshot.health.state == MarketDataState.DATA_AVAILABLE
    assert snapshot.features is not None
    assert snapshot.strategy_eligible


@pytest.mark.asyncio
async def test_service_blocks_when_market_data_is_stale():
    sessions = await active_sessions()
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
