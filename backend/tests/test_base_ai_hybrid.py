import pytest
from base_ai_hybrid.contracts import AccountMode, Provider, SessionSnapshot, TradingDisabledError
from base_ai_hybrid.factory import create_practice_adapter
from base_ai_hybrid.session_registry import SingleProviderSession
from base_ai_hybrid.adapters.base import PracticeAdapter

def test_session_snapshot_rejects_real_account():
    with pytest.raises(RuntimeError):
        SessionSnapshot(Provider.IQAIR, AccountMode.REAL, "real-1", 100.0, "USD", True)

def test_factory_creates_isolated_adapters_without_connecting():
    a = create_practice_adapter(Provider.IQAIR)
    b = create_practice_adapter(Provider.IQ_CORE)
    assert type(a).__name__ == "IqairPracticeAdapter"
    assert type(b).__name__ == "IqCorePracticeAdapter"
    assert not a._connected and not b._connected

def test_order_permission_is_disabled_by_default():
    class DummyAdapter(PracticeAdapter):
        provider = Provider.IQAIR
        async def connect_practice(self, email, password): raise NotImplementedError
        async def close(self): raise NotImplementedError
        async def get_balance(self): raise NotImplementedError
        async def get_candles(self, asset_id, timeframe_seconds, count): raise NotImplementedError
    adapter = DummyAdapter()
    adapter._snapshot = SessionSnapshot(Provider.IQAIR, AccountMode.PRACTICE, "practice-1", 10000, "USD", True)
    adapter._connected = True
    with pytest.raises(TradingDisabledError):
        adapter._require_order_permission()

def test_registry_requires_close_before_provider_switch():
    registry = SingleProviderSession()
    class Fake:
        provider = Provider.IQAIR
    class Other:
        provider = Provider.IQ_CORE
    first, second = Fake(), Other()
    registry.activate(first)
    with pytest.raises(RuntimeError):
        registry.activate(second)
    registry.release(first)
    registry.activate(second)
