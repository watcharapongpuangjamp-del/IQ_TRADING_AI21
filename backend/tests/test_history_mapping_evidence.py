import pytest
from sqlalchemy import create_engine
from sqlalchemy.orm import Session
from sqlalchemy.pool import StaticPool

from app.database import Base
from app.models import HistoryMappingEvidenceModel
from app.repositories.history_mapping_evidence import list_mapping_evidence, save_mapping_evidence


@pytest.fixture
def db():
    engine = create_engine(
        "sqlite://",
        connect_args={"check_same_thread": False},
        poolclass=StaticPool,
    )
    Base.metadata.create_all(engine)
    with Session(engine) as session:
        yield session
    engine.dispose()


def sample():
    return {
        "schema_profile": {"fields": [{"path": "id"}], "schema_verified": False},
        "mapping": {"order_id": "id", "instrument": "symbol"},
        "evidence": [{"field_path": "id", "source_reference": "official-doc#1"}],
    }


def test_save_mapping_evidence_persists_append_only_record(db):
    data = sample()
    row = save_mapping_evidence(
        db,
        schema_profile=data["schema_profile"],
        mapping=data["mapping"],
        evidence=data["evidence"],
        reviewer="operator",
        approved=True,
        source_version="cripsy-doc-v1",
    )
    assert row.evidence_id.startswith("hme_")
    assert len(row.evidence_sha256) == 64
    assert row.approved is True
    assert len(list_mapping_evidence(db)) == 1


def test_identical_evidence_is_idempotent(db):
    data = sample()
    args = dict(
        db=db,
        schema_profile=data["schema_profile"],
        mapping=data["mapping"],
        evidence=data["evidence"],
        reviewer="operator",
        approved=True,
        source_version="cripsy-doc-v1",
    )
    first = save_mapping_evidence(**args)
    second = save_mapping_evidence(**args)
    assert first.evidence_id == second.evidence_id
    assert len(list_mapping_evidence(db)) == 1


def test_changed_review_creates_new_history_record(db):
    data = sample()
    common = dict(
        db=db,
        schema_profile=data["schema_profile"],
        mapping=data["mapping"],
        evidence=data["evidence"],
        reviewer="operator",
        source_version="cripsy-doc-v1",
    )
    first = save_mapping_evidence(**common, approved=False)
    second = save_mapping_evidence(**common, approved=True)
    assert first.evidence_id != second.evidence_id
    assert len(list_mapping_evidence(db)) == 2


@pytest.mark.parametrize("reviewer,version", [("", "v1"), ("operator", "")])
def test_required_audit_metadata_cannot_be_blank(db, reviewer, version):
    data = sample()
    with pytest.raises(ValueError):
        save_mapping_evidence(
            db,
            schema_profile=data["schema_profile"],
            mapping=data["mapping"],
            evidence=data["evidence"],
            reviewer=reviewer,
            approved=True,
            source_version=version,
        )


def test_list_limit_is_bounded(db):
    with pytest.raises(ValueError):
        list_mapping_evidence(db, 0)
