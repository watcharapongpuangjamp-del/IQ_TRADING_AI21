import hmac

from fastapi import Depends, Header, HTTPException
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer

from app.config import Settings, get_settings
from app.engines.broker_dry_run import verify_bearer_credentials

bearer_scheme = HTTPBearer(auto_error=False)


def verify_bearer_token(
    credentials: HTTPAuthorizationCredentials | None = Depends(bearer_scheme),
    settings: Settings = Depends(get_settings),
) -> None:
    presented = credentials.credentials if credentials is not None else None
    ok, code, detail = verify_bearer_credentials(
        presented_token=presented,
        expected_token=settings.api_bearer_token,
        app_env=settings.app_env,
    )
    if not ok:
        raise HTTPException(status_code=code, detail=detail)


def verify_manual_resolve_admin_token(
    presented_token: str | None = Header(default=None, alias="X-Manual-Resolve-Token"),
    settings: Settings = Depends(get_settings),
) -> None:
    """Require a dedicated operator secret for irreversible manual order resolution."""
    expected = settings.manual_resolve_admin_token
    if not expected:
        raise HTTPException(status_code=503, detail="Manual order resolution is disabled: configure MANUAL_RESOLVE_ADMIN_TOKEN.")
    if not presented_token or not hmac.compare_digest(presented_token, expected):
        raise HTTPException(status_code=403, detail="Manual order resolution requires administrator authorization.")
