"""Agrupa las operaciones de v1 y declara su seguridad en OpenAPI."""
from fastapi import APIRouter, Security

from ... import chat, compare, config, publication
from ..security import api_header
from . import batches, documents

router = APIRouter(dependencies=[Security(api_header)],
                   responses={401: {"description": "X-API-Key incorrecta o ausente"},
                              503: {"description": "Servicio sin configurar"}})


@router.get("/health", tags=["Servicio"])
def health():
    """Indica si existe clave configurada. No contacta a Anthropic."""
    return {"status": "ok", "claude_configured": bool(config.CLAUDE_KEY)}


router.include_router(batches.router)
router.include_router(documents.router)
router.include_router(publication.router)
router.include_router(compare.router)
router.include_router(chat.router)
