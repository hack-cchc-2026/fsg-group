"""Valida la credencial antes de recibir un archivo o deserializar un cuerpo JSON."""
import secrets

from fastapi.security import APIKeyHeader
from starlette.datastructures import Headers
from starlette.responses import JSONResponse
from starlette.types import ASGIApp, Receive, Scope, Send

from .. import config

HEADER = "X-API-Key"
api_header = APIKeyHeader(name=HEADER, scheme_name="BackendApiKey",
                          description="Valor de BACKEND_API_KEY del servicio de planos.")
DOCS = {"/docs", "/docs/oauth2-redirect", "/redoc", "/openapi.json"}


class APIKeyMiddleware:
    def __init__(self, app: ASGIApp):
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send):
        if scope["type"] != "http" or (scope["method"] in {"GET", "HEAD"} and scope["path"] in DOCS):
            return await self.app(scope, receive, send)
        keys = Headers(scope=scope).getlist(HEADER)
        if not config.API_KEY:
            error = JSONResponse({"detail": "Falta configurar BACKEND_API_KEY"}, status_code=503)
        elif len(keys) != 1 or not secrets.compare_digest(keys[0].encode(), config.API_KEY.encode()):
            error = JSONResponse({"detail": "X-API-Key incorrecta o ausente"}, status_code=401,
                                 headers={"WWW-Authenticate": "APIKey"})
        else:
            return await self.app(scope, receive, send)
        await error(scope, receive, send)
