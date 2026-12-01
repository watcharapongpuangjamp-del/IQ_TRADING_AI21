import pytest
from sqlalchemy import create_engine
from sqlalchemy.orm import Session
from sqlalchemy.pool import StaticPool

from app.connectors.history_reconciliation import ReconciliationResult
from app.database import Base
from app.repositories.history_reconciliation_audit import (
    list_reconciliation_results,
    save_reconciliation_results,
)


@pytest.fixture
def db():
    engine = create_engine("sqlite://", connect_args={"check_same_thread": False}, poolclass=StaticPool)
    Base.metadata.create_all(engine)
    with Session(engine) as session:
        yield session
    engine.dispose()


def result(status="IDENTITY_MATCHED_EXPIRY_PENDING", eligible=False):
    return ReconciliationResult(
        local_order_id="local-1",
        broker_order_id="broker-1",
        status=status,
        identity_matched=True,
        instrument_matched=True,
        expiry_matched=None,
        learning_eligible=eligible,
        reason="expiry evidence pending",
    )


def test_reconciliation_results_are_persisted_with_learning_disabled(db):
    rows = save_reconciliation_results(db, batch_id="batch-1", results=[result()], evidence_id="hme-1")
    assert len(rows) == 1
    assert rows[0].status == "IDENTITY_MATCHED_EXPIRY_PENDING"
    assert rows[0].learning_eligible is False
    assert rows[0].evidence_id == "hme-1"


def test_identical_result_is_idempotent(db):
    first = save_reconciliation_results(db, batch_id="batch-1", results=[result()])
    second = save_reconciliation_results(db, batch_id="batch-1", results=[result()])
    assert first[0].audit_id == second[0].audit_id
    assert len(list_reconciliation_results(db, batch_id="batch-1")) == 1


def test_changed_batch_creates_distinct_audit(db):
    first = save_reconciliation_results(db, batch_id="batch-1", results=[result()])
    second = save_reconciliation_results(db, batch_id="batch-2", results=[result()])
    assert first[0].audit_id != second[0].audit_id


def test_repository_rejects_learning_eligible_result(db):
    with pytest.raises(ValueError, match="cannot authorize learning"):
        save_reconciliation_results(db, batch_id="batch-1", results=[result(eligible=True)])


def test_batch_query_is_scoped(db):
    save_reconciliation_results(db, batch_id="batch-1", results=[result()])
    assert list_reconciliation_results(db, batch_id="other") == []


def test_invalid_limits_are_rejected(db):
    with pytest.raises(ValueError):
        list_reconciliation_results(db, batch_id="batch-1", limit=0)
