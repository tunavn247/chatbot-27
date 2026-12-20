import hmac
from typing import Annotated

from fastapi import Header, HTTPException, Request, status


async def require_service_token(
    request: Request,
    x_service_token: Annotated[str | None, Header(alias="X-Service-Token")] = None,
) -> None:
    """Guard for `/internal/**`: constant-time comparison against the shared service token."""

    expected: str = request.app.state.deps.settings.service_token
    if not x_service_token or not hmac.compare_digest(x_service_token.encode(), expected.encode()):
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="invalid service token")
