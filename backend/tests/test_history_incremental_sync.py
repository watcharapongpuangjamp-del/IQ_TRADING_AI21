from types import SimpleNamespace

import pytest

from app.connectors.history_incremental_sync import build_incremental_sync_plan, make_sync_key


def state(**overrides):
    values = dict(
        sync_key="PRACTICE::EURUSD-OTC",
        account_type="PRACTICE",
        instrument_filter="EURUSD-OTC",
        page_limit=50,
        recent_broker_ids_json='["new-1", "new-2"]',
    )
    values.update(overrides)
    return SimpleNamespace(**values)


def test_incremental_plan_overlaps_from_zero_and_supplies_known_ids():
    plan = build_incremental_sync_plan(
        state(), page_limit=50, instrument_filter="EURUSD-OTC", max_pages=4
    )
    assert plan["offsets"] == [0, 50, 100, 150]
    assert plan["refresh_from_offset"] == 0
    assert plan["known_broker_order_ids"] == ["new-1", "new-2"]
    assert plan["stop_when_page_contains_only_known_ids"] is True
    assert plan["broker_calls_made"] is False
    assert plan["learning_eligible"] is False


def test_new_sync_plan_starts_without_known_ids():
    plan = build_incremental_sync_plan(
        None, page_limit=25, instrument_filter=None, max_pages=3
    )
    assert plan["sync_key"] == "PRACTICE::*"
    assert plan["offsets"] == [0, 25, 50]
    assert plan["stop_when_page_contains_only_known_ids"] is False


def test_checkpoint_scope_change_requires_new_scope():
    with pytest.raises(ValueError, match="scope differs"):
        build_incremental_sync_plan(
            state(), page_limit=100, instrument_filter="EURUSD-OTC"
        )


def test_invalid_checkpoint_json_is_rejected():
    with pytest.raises(ValueError, match="invalid"):
        build_incremental_sync_plan(
            state(recent_broker_ids_json='{"bad": true}'),
            page_limit=50,
            instrument_filter="EURUSD-OTC",
        )


def test_sync_key_is_scoped_by_instrument():
    assert make_sync_key(None) == "PRACTICE::*"
    assert make_sync_key("GBPUSD-OTC") == "PRACTICE::GBPUSD-OTC"
