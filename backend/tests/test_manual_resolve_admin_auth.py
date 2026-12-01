import pytest
from fastapi import HTTPException

from app.config import Settings
from app.security import verify_manual_resolve_admin_token


def test_manual_resolve_admin_auth_disabled_without_configured_secret():
    settings = Settings(app_env="test", manual_resolve_admin_token="")
    with pytest.raises(HTTPException) as exc:
        verify_manual_resolve_admin_token("any-token", settings)
    assert exc.value.status_code == 503


def test_manual_resolve_admin_auth_rejects_wrong_secret():
    settings = Settings(app_env="test", manual_resolve_admin_token="admin-secret-long-enough")
    with pytest.raises(HTTPException) as exc:
        verify_manual_resolve_admin_token("wrong-secret", settings)
    assert exc.value.status_code == 403


def test_manual_resolve_admin_auth_accepts_matching_secret():
    settings = Settings(app_env="test", manual_resolve_admin_token="admin-secret-long-enough")
    assert verify_manual_resolve_admin_token("admin-secret-long-enough", settings) is None
