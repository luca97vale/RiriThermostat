"""FastAPI application: /health and the token-protected /graphql endpoint."""

import logging
import os
import secrets
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

from fastapi import Depends, FastAPI, HTTPException, Request
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from strawberry.fastapi import GraphQLRouter

from riri.api.schema import schema
from riri.config import Settings
from riri.service import RiriService

_bearer = HTTPBearer(auto_error=False)


def _debug_enabled() -> bool:
    return os.environ.get("DEBUG", "").strip().lower() in {"1", "true", "yes", "on"}


def create_app(settings: Settings | None = None, service: RiriService | None = None,
               run_loop: bool = True) -> FastAPI:
    """Build the app. `run_loop=False` leaves the background loop off (tests drive the service)."""
    if service is None:
        settings = settings or Settings()  # type: ignore[call-arg]
        service = RiriService(settings)
    token = service.settings.api_token.encode()

    def require_token(
        creds: HTTPAuthorizationCredentials | None = Depends(_bearer),  # noqa: B008
    ) -> None:
        if creds is None or not secrets.compare_digest(creds.credentials.encode(), token):
            raise HTTPException(status_code=401, detail="invalid or missing token",
                                headers={"WWW-Authenticate": "Bearer"})

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        if run_loop:
            await service.start()
        try:
            yield
        finally:
            if run_loop:
                await service.stop()
            service.storage.close()

    app = FastAPI(title="RiriThermostat", lifespan=lifespan)
    app.state.service = service

    async def context_getter(request: Request) -> dict[str, RiriService]:
        return {"service": request.app.state.service}

    router = GraphQLRouter(schema, context_getter=context_getter,
                           graphql_ide="graphiql" if _debug_enabled() else None)
    app.include_router(router, prefix="/graphql", dependencies=[Depends(require_token)])

    @app.get("/health")
    async def health() -> dict[str, str]:
        return {"status": "ok"}

    logging.getLogger(__name__).debug("app created")
    return app
