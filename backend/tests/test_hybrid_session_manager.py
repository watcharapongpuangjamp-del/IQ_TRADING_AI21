import pytest

from app.hybrid.contracts import BrokerSessionState
from app.hybrid.session_manager import PracticeSessionManager


class FakeAdapter:
    def __init__(self, name, fail_verification=False):
        self.provider_name = name
        self._state = BrokerSessionState.DISCONNECTED
        self.disconnected = False
        self.fail_verification = fail_verification

    @property
    def state(self):
        return self._state

    async def connect_practice(self, email, password):
        assert email and password
        self._state = BrokerSessionState.READY

    async def verify_practice(self):
        if self.fail_verification:
            raise RuntimeError("PRACTICE verification failed")
        assert self._state == BrokerSessionState.READY
        return {"account_mode": "PRACTICE", "provider": self.provider_name}

    async def disconnect(self):
        self.disconnected = True
        self._state = BrokerSessionState.DISCONNECTED

    async def get_balance(self):
        return 10000.0

    async def get_candles(self, instrument, timeframe, limit):
        return []


@pytest.mark.asyncio
async def test_one_provider_owns_session_at_a_time():
    manager = PracticeSessionManager()
    first, second = FakeAdapter("iqair"), FakeAdapter("iq-core")

    result = await manager.connect(first, "user@example.com", "secret")
    assert result["account_mode"] == "PRACTICE"
    assert manager.active_provider == "iqair"

    with pytest.raises(RuntimeError):
        await manager.connect(second, "user@example.com", "secret")

    await manager.disconnect()
    assert first.disconnected
    assert manager.active_provider is None

    result = await manager.connect(second, "user@example.com", "secret")
    assert result["provider"] == "iq-core"


@pytest.mark.asyncio
async def test_no_active_session_fails_closed():
    manager = PracticeSessionManager()
    with pytest.raises(ConnectionError):
        manager.require_active()


@pytest.mark.asyncio
async def test_failed_practice_verification_cleans_up_partial_session():
    manager = PracticeSessionManager()
    adapter = FakeAdapter("iq-core", fail_verification=True)

    with pytest.raises(RuntimeError, match="verification failed"):
        await manager.connect(adapter, "user@example.com", "secret")

    assert adapter.disconnected
    assert adapter.state == BrokerSessionState.DISCONNECTED
    assert manager.active_provider is None
    with pytest.raises(ConnectionError):
        manager.require_active()
