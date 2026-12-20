import asyncio
import hashlib
import json
import logging
from pathlib import Path
from typing import Annotated, Literal

import pymupdf
from fastapi import APIRouter, File, Header, HTTPException, Query, UploadFile
from fastapi.responses import StreamingResponse
from pydantic import BaseModel

from ... import config, store
from . import PREFIX

router = APIRouter(tags=["Lotes"])


class Receipt(BaseModel):
    batch_id: str
    document_ids: list[str]
    total_pages: int
    status_url: str
    events_url: str
    results_url: str


class PageState(BaseModel):
    page_id: str
    document_id: str
    name: str
    number: int
    status: Literal["queued", "running", "completed", "failed"]
    stage: str
    progress: int
    attempts: int
    updated: str
    error: str | None


class BatchState(BaseModel):
    batch_id: str
    status: Literal["queued", "running", "completed", "partial", "failed"]
    progress: int
    total_pages: int
    completed: int
    failed: int
    pending_reviews: int
    pages: list[PageState]


@router.post("/batches", status_code=202)
def upload(files: Annotated[list[UploadFile], File(description="Uno o varios PDF")]) -> Receipt:
    """Registra el lote. Cada hoja se lee con RapidOCR y Opus 5.5, con consumo de API."""
    if not config.CLAUDE_KEY:
        raise HTTPException(503, "Configura ANTHROPIC_API_KEY en .env y reinicia el servicio")
    batch = store.uid()
    documents, paths, seen = [], [], set()
    total = size = 0
    try:
        for file in files:
            doc_id = store.uid()
            name = Path((file.filename or "document.pdf").replace("\\", "/")).name
            path = config.DATA / (doc_id + ".pdf")
            paths.append(path)
            digest = hashlib.sha256()
            with path.open("xb") as stream:
                while data := file.file.read(1024 * 1024):
                    size += len(data)
                    if size > config.MAX_BYTES:
                        raise HTTPException(413, "El lote supera MAX_UPLOAD_MB")
                    digest.update(data)
                    stream.write(data)
            key = digest.hexdigest()
            if key in seen:
                path.unlink()
                continue
            seen.add(key)
            try:
                # Si MuPDF rechaza el documento, Windows no debe retener el archivo.
                with config.PDF_LOCK, pymupdf.open(stream=path.read_bytes(), filetype="pdf") as pdf:
                    if not pdf.is_pdf or pdf.needs_pass or not pdf.page_count:
                        raise ValueError()
                    count = pdf.page_count
            except (RuntimeError, ValueError, pymupdf.FileDataError) as exc:
                raise HTTPException(422, "Se requiere un PDF válido sin contraseña") from exc
            total += count
            if total > config.MAX_PAGES:
                raise HTTPException(413, "El lote supera MAX_PAGES")
            documents.append((doc_id, name, key, count))
        if not documents:
            raise HTTPException(422, "Faltan archivos")
        store.register(batch, documents)
    except Exception:
        for path in paths:
            try:
                path.unlink(missing_ok=True)
            except OSError:
                logging.warning("No se pudo limpiar la carga %s", path.name)
        raise
    url = f"{PREFIX}/batches/{batch}"
    return Receipt(batch_id=batch, document_ids=[d[0] for d in documents], total_pages=total,
                   status_url=url, events_url=url+"/events", results_url=url+"/results")


@router.get("/batches/{batch_id}")
def status(batch_id: str) -> BatchState:
    """Estado global y avance de cada hoja. Se puede consultar cada 2 segundos."""
    state = store.snapshot(batch_id)
    if not state:
        raise HTTPException(404, "Lote desconocido")
    return BatchState(**state)


@router.get("/batches/{batch_id}/results")
def results(batch_id: str):
    """Agrupa versiones ya procesadas. Usa primary_page_id para evitar el doble conteo."""
    state = status(batch_id)
    return {"status": state.status, "groups": store.consolidate(batch_id),
            "document_urls": sorted({f"{PREFIX}/documents/{p.document_id}" for p in state.pages})}


@router.get("/batches/{batch_id}/events", response_class=StreamingResponse,
         responses={200: {"content": {"text/event-stream": {}}}})
def events(batch_id: str, after: int = Query(0, ge=0),
           last_event_id: int | None = Header(None, alias="Last-Event-ID", ge=0)):
    """SSE con historial. Eventos page y done. Reconecta usando Last-Event-ID o ?after=N."""
    status(batch_id)

    async def generate():
        cursor = max(after, last_event_id or 0)
        idle = 0
        while True:
            rows, active = store.events(batch_id, cursor)
            for cursor, payload in rows:
                yield f"id: {cursor}\nevent: page\ndata: {json.dumps(payload)}\n\n"
            if len(rows) == 200:
                continue
            if not active:
                snapshot = store.snapshot(batch_id)
                if snapshot:
                    yield "event: done\ndata: " + json.dumps(snapshot) + "\n\n"
                return
            idle = 0 if rows else idle+1
            if idle >= 25:
                yield ": keepalive\n\n"
                idle = 0
            await asyncio.sleep(.5)

    return StreamingResponse(generate(), media_type="text/event-stream",
                             headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"})


@router.delete("/batches/{batch_id}", status_code=204)
def forget(batch_id: str):
    """Elimina de la memoria un lote terminado, con sus PDF e imágenes. Úsalo al guardar los resultados."""
    removed = store.remove(batch_id)
    if removed is None:
        raise HTTPException(404, "Lote desconocido")
    if not removed:
        raise HTTPException(409, "El lote sigue en proceso")


@router.post("/pages/{page_id}/retry", status_code=202)
def retry(page_id: str):
    """Vuelve a poner en cola únicamente una página fallida."""
    if not config.CLAUDE_KEY:
        raise HTTPException(503, "Falta ANTHROPIC_API_KEY")
    queued = store.requeue(page_id)
    if queued is None:
        raise HTTPException(404, "Página desconocida")
    if not queued:
        raise HTTPException(409, "La página debe estar en estado failed")
    return {"page_id": page_id, "status": "queued"}
