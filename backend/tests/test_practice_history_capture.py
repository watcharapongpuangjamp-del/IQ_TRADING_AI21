import pytest
from sqlalchemy import create_engine
from sqlalchemy.orm import Session
from sqlalchemy.pool import StaticPool

from app.database import Base
from app.repositories.practice_history_capture import (
    get_practice_history_capture,
    list_practice_history_captures,
    save_practice_history_capture,
)


@pytest.fixture
def db():
    engine = create_engine("sqlite://", connect_args={"check_same_thread": False}, poolclass=StaticPool)
    Base.metadata.create_all(engine)
    with Session(engine) as session:
        yield session
    engine.dispose()


def response(records=None):
    return {
        "connector": "CRIPSY_NATIVE",
        "account_type": "PRACTICE",
        "history_supported": True,
        "records": records if records is not None else [{"opaque": "value"}],
        "schema_profile": {"fields": [{"path": "opaque", "types": {"string": 1}}]},
        "schema_verified": False,
        "expiry_confirmation_available": False,
        "read_only": True,
    }


def test_capture_persists_raw_payload_and_profile_locally(db):
    row, created = save_practice_history_capture(
        db, response=response(), limit=25, offset=0, instrument=None
    )
    assert created is True
    assert row.account_type == "PRACTICE"
    assert row.schema_verified is False
    assert row.expiry_confirmation_available is False
    assert '"opaque":"value"' in row.raw_payload_json
    assert get_practice_history_capture(db, row.capture_id).payload_sha256 == row.payload_sha256


def test_identical_payload_is_idempotent(db):
    first, created1 = save_practice_history_capture(
        db, response=response(), limit=25, offset=0, instrument=None
    )
    second, created2 = save_practice_history_capture(
        db, response=response(), limit=25, offset=0, instrument=None
    )
    assert created1 is True and created2 is False
    assert first.capture_id == second.capture_id
    assert len(list_practice_history_captures(db)) == 1


def test_non_practice_payload_is_rejected(db):
    payload = response()
    payload["account_type"] = "REAL"
    with pytest.raises(PermissionError):
        save_practice_history_capture(db, response=payload, limit=25, offset=0, instrument=None)


def test_unsupported_or_non_readonly_payload_is_rejected(db):
    payload = response()
    payload["read_only"] = False
    with pytest.raises(ValueError):
        save_practice_history_capture(db, response=payload, limit=25, offset=0, instrument=None)


def test_missing_profile_is_rejected(db):
    payload = response()
    payload["schema_profile"] = None
    with pytest.raises(ValueError):
        save_practice_history_capture(db, response=payload, limit=25, offset=0, instrument=None)


def test_invalid_list_limit_is_rejected(db):
    with pytest.raises(ValueError):
        list_practice_history_captures(db, limit=0)


def test_same_payload_on_different_page_is_a_distinct_capture(db):
    first, _ = save_practice_history_capture(
        db, response=response(), limit=25, offset=0, instrument=None
    )
    second, created = save_practice_history_capture(
        db, response=response(), limit=25, offset=25, instrument=None
    )
    assert created is True
    assert first.payload_sha256 == second.payload_sha256
    assert first.capture_id != second.capture_id
    assert second.requested_offset == 25
