import pytest

from app.connectors.iqoption_broker import (
    IQOptionBrokerConnector,
    IQOptionAuthError,
    extract_practice_balance,
)


def test_practice_connector_rejects_real_mode() -> None:
    with pytest.raises(PermissionError, match="strictly locked to PRACTICE"):
        IQOptionBrokerConnector(balance_mode="REAL")


def test_practice_connector_never_authorizes_live_execution() -> None:
    connector = IQOptionBrokerConnector(balance_mode="PRACTICE")

    assert connector.live_authorized is False
    assert connector.connected is False
    assert "REAL_IQOPTION_PRACTICE" in connector.get_capabilities()


def test_practice_balance_selection_ignores_real_balance() -> None:
    balance_id, amount, currency = extract_practice_balance(
        [
            {"id": 101, "type": 1, "amount": 9999.0, "currency": "USD"},
            {"id": 404, "type": 4, "amount": 10000.0, "currency": "USD"},
        ]
    )

    assert (balance_id, amount, currency) == (404, 10000.0, "USD")


def test_practice_balance_selection_fails_closed_without_type_four() -> None:
    with pytest.raises(IQOptionAuthError, match="No IQ Option Practice"):
        extract_practice_balance(
            [{"id": 101, "type": 1, "amount": 9999.0, "currency": "USD"}]
        )
