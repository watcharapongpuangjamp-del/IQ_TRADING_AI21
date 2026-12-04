import sys
from enum import Enum
from types import ModuleType, SimpleNamespace
from datetime import datetime, timezone

import pytest

from app.hybrid.adapters.iq_core_adapter import IQCoreAdapter
from app.hybrid.contracts import BrokerSessionState


class FakeAccountType(Enum):
    PRACTICE = 4
    REAL = 1


class FakeWebSocket:
    def __init__(self):
        self.closed = False
    async def close(self):
        self.closed = True


class FakeAuth:
    instance = None
    async def login(self, email, password):
        self.credentials = (email, password)
        return self.ws, self.profile
    async def logout(self):
        self.logged_out = True
    def __init__(self):
        FakeAuth.instance = self
        self.ws = FakeWebSocket()
        self.account = SimpleNamespace(
            type=FakeAccountType.REAL, amount=10000.0
        )
        self.profile = SimpleNamespace(
            account=SimpleNamespace(
                switch_active_account=self.switch,
                active_account=lambda: self.account,
            ),
            balance_id="practice-balance-id",
        )
        self.logged_out = False
    async def switch(self, account_type):
        self.account.type = account_type


class FakeCandleService:
    rows = []
    last_call = None
    def __init__(self, websocket):
        self.websocket = websocket
    async def get_candles(self, **kwargs):
        FakeCandleService.last_call = kwargs
        return FakeCandleService.rows


class FakeInstrumentService:
    rows = []
    def __init__(self, websocket):
        self.websocket = websocket
    async def fetch(self, **kwargs):
        return FakeInstrumentService.rows


def install_fake_iq_core(monkeypatch):
    root = ModuleType("iq_core")
    root.AuthService = FakeAuth
    entities = ModuleType("iq_core.entities")
    entities.AccountType = FakeAccountType
    services = ModuleType("iq_core.services")
    services.CandleService = FakeCandleService
    services.InstrumentService = FakeInstrumentService
    monkeypatch.setitem(sys.modules, "iq_core", root)
    monkeypatch.setitem(sys.modules, "iq_core.entities", entities)
    monkeypatch.setitem(sys.modules, "iq_core.services", services)


@pytest.mark.asyncio
async def test_connect_selects_and_verifies_practice(monkeypatch):
    install_fake_iq_core(monkeypatch)
    adapter = IQCoreAdapter()
    await adapter.connect_practice("practice-user", "not-a-real-password")
    result = await adapter.verify_practice()
    assert result["account_mode"] == "PRACTICE"
    assert result["balance"] == 10000.0
    assert adapter.state == BrokerSessionState.READY
    await adapter.disconnect()
    assert adapter.state == BrokerSessionState.DISCONNECTED
    assert FakeAuth.instance.ws.closed
    assert FakeAuth.instance.logged_out


@pytest.mark.asyncio
async def test_adapter_refuses_if_account_is_changed_after_login(monkeypatch):
    install_fake_iq_core(monkeypatch)
    adapter = IQCoreAdapter()
    await adapter.connect_practice("practice-user", "not-a-real-password")
    FakeAuth.instance.account.type = FakeAccountType.REAL
    with pytest.raises(PermissionError, match="Active account changed"):
        await adapter.get_balance()
    assert adapter.state == BrokerSessionState.DEGRADED


@pytest.mark.asyncio
async def test_get_assets_normalizes_provider_entities(monkeypatch):
    install_fake_iq_core(monkeypatch)
    FakeInstrumentService.rows = [SimpleNamespace(
        id=7, symbol="EURUSD", name="EUR/USD",
        type=[SimpleNamespace(value="binary-option")],
        is_open=True, is_enabled=True,
    )]
    adapter = IQCoreAdapter()
    await adapter.connect_practice("practice-user", "not-a-real-password")
    assets = await adapter.get_assets()
    assert len(assets) == 1
    assert assets[0].provider_id == "7"
    assert assets[0].symbol == "EURUSD"
    await adapter.disconnect()


@pytest.mark.asyncio
async def test_get_candles_maps_timeframe_and_normalizes(monkeypatch):
    install_fake_iq_core(monkeypatch)
    FakeCandleService.rows = [SimpleNamespace(
        from_time=datetime(2026, 1, 1, tzinfo=timezone.utc),
        open=1, high=2, low=0.5, close=1.5,
        volume=10, bid=1.4, ask=1.6,
    )]
    adapter = IQCoreAdapter()
    await adapter.connect_practice("practice-user", "not-a-real-password")
    candles = await adapter.get_candles("76", "1m", 20)
    assert len(candles) == 1
    assert candles[0].timeframe_seconds == 60
    assert FakeCandleService.last_call == {"active_id": 76, "quantity": 20, "size": 60}
    await adapter.disconnect()


@pytest.mark.asyncio
async def test_get_candles_rejects_bad_timeframe_and_limit(monkeypatch):
    install_fake_iq_core(monkeypatch)
    adapter = IQCoreAdapter()
    await adapter.connect_practice("practice-user", "not-a-real-password")
    with pytest.raises(ValueError, match="Unsupported timeframe"):
        await adapter.get_candles("76", "3m", 20)
    with pytest.raises(ValueError, match="between 1 and 1000"):
        await adapter.get_candles("76", "1m", 0)
    await adapter.disconnect()
