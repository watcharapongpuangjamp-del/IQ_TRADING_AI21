import pytest

from app.connectors.cripsy_native import CripsyPracticeConnector


class FakePracticeClient:
    def __init__(self, records=None, account_type="practice", with_history=True):
        self.records = records if records is not None else [
            {"id": "broker-1", "symbol": "EURUSD-OTC", "open_time": 1000}
        ]
        self.account_type = account_type
        self.history_calls = []
        if not with_history:
            self.history = None

    def is_connected(self):
        return True

    def session(self):
        return {"account_type": self.account_type}

    def balance(self):
        return {
            "account_type": self.account_type,
            "amount": 10000.0,
            "balance_id": 7,
            "currency": "USD",
        }

    def history(self, limit, offset, symbol):
        self.history_calls.append((limit, offset, symbol))
        return {"positions": self.records, "offset": offset, "total": 123}

    def close(self):
        pass


def make_connector(client):
    connector = CripsyPracticeConnector("practice@example.test", "not-used")
    connector._client = client
    connector._connected = True
    return connector


@pytest.mark.asyncio
async def test_history_returns_raw_practice_records_and_schema_profile():
    client = FakePracticeClient()
    connector = make_connector(client)

    result = await connector.get_closed_position_history(25, 50, None)

    assert result["account_type"] == "PRACTICE"
    assert result["records"] == client.records
    assert result["schema_profile"]["record_count"] == len(client.records)
    assert result["page_metadata"] == {"broker_offset": 50, "broker_total": 123}
    assert result["instrument"] is None
    assert result["schema_verified"] is False
    assert result["expiry_confirmation_available"] is False
    assert result["read_only"] is True
    assert client.history_calls == [(25, 50, None)]


@pytest.mark.asyncio
async def test_history_fails_closed_when_instrument_filter_is_requested():
    client = FakePracticeClient()
    connector = make_connector(client)

    result = await connector.get_closed_position_history(25, 50, "EURUSD-OTC")

    assert result["history_supported"] is False
    assert result["history_method_available"] is True
    assert result["instrument_filter_supported"] is False
    assert result["requested_instrument"] == "EURUSD-OTC"
    assert result["reason"] == "INSTRUMENT_FILTER_NOT_SUPPORTED_BY_CRIPSY_0_3_1"
    assert result["records"] is None
    assert result["read_only"] is True
    assert client.history_calls == []


@pytest.mark.asyncio
async def test_history_rejects_malformed_position_history_envelope():
    client = FakePracticeClient()
    client.history = lambda limit, offset, symbol: {"items": client.records}
    connector = make_connector(client)

    with pytest.raises(ValueError, match="positions array"):
        await connector.get_closed_position_history()


@pytest.mark.asyncio
async def test_history_rejects_non_practice_active_balance():
    connector = make_connector(FakePracticeClient(account_type="real"))

    with pytest.raises(PermissionError):
        await connector.get_closed_position_history()


@pytest.mark.asyncio
async def test_history_reports_unsupported_when_binding_has_no_history_method():
    connector = make_connector(FakePracticeClient(with_history=False))

    result = await connector.get_closed_position_history()

    assert result["history_supported"] is False
    assert result["records"] is None
    assert result["read_only"] is True


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "limit,offset,instrument",
    [
        (0, 0, None),
        (101, 0, None),
        (10, -1, None),
        (10, 10001, None),
        (10, 0, "bad symbol"),
    ],
)
async def test_history_rejects_invalid_query_parameters(limit, offset, instrument):
    connector = make_connector(FakePracticeClient())

    with pytest.raises(ValueError):
        await connector.get_closed_position_history(limit, offset, instrument)
