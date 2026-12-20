"""Registro de trabajos en memoria. Este servicio no guarda datos.

Los resultados viven mientras el proceso está en marcha para que el sistema que
los consume pueda consultarlos. Se pierden al reiniciar o al eliminar el lote.
"""
import json
import shutil
import threading
from datetime import datetime, timezone
from uuid import uuid4

from . import config

LOCK = threading.RLock()
BATCHES = {}    # lote -> ids de sus documentos
DOCUMENTS = {}  # documento -> id, batch_id, name, sha256 y pages
PAGES = {}      # hoja -> estado, resultado en JSON y hallazgos pendientes
EVENTS = {}     # lote -> historial para SSE


def uid():
    return uuid4().hex


def now():
    return datetime.now(timezone.utc).isoformat()


def clear():
    """Olvida todos los trabajos y borra sus archivos temporales."""
    with LOCK:
        for table in (BATCHES, DOCUMENTS, PAGES, EVENTS):
            table.clear()
    shutil.rmtree(config.DATA, ignore_errors=True)


def initialize():
    clear()
    config.DATA.mkdir(parents=True, exist_ok=True)


def register(batch, documents):
    with LOCK:
        BATCHES[batch] = [doc for doc, *_ in documents]
        EVENTS[batch] = []
        for doc, name, digest, count in documents:
            pages = [uid() for _ in range(count)]
            DOCUMENTS[doc] = dict(id=doc, batch_id=batch, name=name, sha256=digest, pages=pages)
            for number, page in enumerate(pages, 1):
                PAGES[page] = dict(page_id=page, document_id=doc, name=name, number=number,
                                   status="queued", stage="received", progress=0, updated=now(),
                                   error=None, attempts=0, result=None, pending=0, boxes={})
                update(page, "queued", "received", 0)


def update(page, status, stage, progress, error=None):
    with LOCK:
        row = PAGES[page]
        if row["status"] == "queued" and status == "running":
            row["attempts"] += 1
        row.update(status=status, stage=stage, progress=progress, updated=now(), error=error)
        batch = DOCUMENTS[row["document_id"]]["batch_id"]
        EVENTS[batch].append(dict(batch_id=batch, document_id=row["document_id"],
                                  number=row["number"], page_id=page, status=status, stage=stage,
                                  progress=progress, updated=row["updated"], error=error))


def claim():
    """Entrega la siguiente hoja en cola y la marca en proceso."""
    with LOCK:
        row = next((r for r in PAGES.values() if r["status"] == "queued"), None)
        if row:
            update(row["page_id"], "running", "starting", 1)
        return row and dict(row)


def page(key):
    with LOCK:
        row = PAGES.get(key)
        return row and dict(row)


def document_page(document, number):
    """Obtiene una hoja sin decodificar todas las demás."""
    with LOCK:
        doc = DOCUMENTS.get(document)
        if doc and 1 <= number <= len(doc["pages"]):
            return page(doc["pages"][number - 1])


def requeue(key):
    """Reencola una hoja fallida. Devuelve None si no existe y False si no falló."""
    with LOCK:
        row = PAGES.get(key)
        if not row:
            return None
        if row["status"] != "failed":
            return False
        update(key, "queued", "retry", 0)
        return True


def save(key, result):
    with LOCK:
        row = PAGES[key]
        row["result"] = json.dumps(result, ensure_ascii=False)
        row["boxes"] = {e["id"]: e["bbox"] for e in result["evidence"]}
        # Las lecturas que Opus ya resolvió son informativas y no esperan confirmación.
        row["pending"] = sum(f.get("requires_confirmation", True) for f in result["findings"])
        update(key, "completed", "saved", 100)


def results(document):
    """Hojas de un documento con su resultado ya decodificado."""
    with LOCK:
        doc = DOCUMENTS.get(document)
        rows = [dict(PAGES[key]) for key in doc["pages"]] if doc else None
        doc = doc and dict(doc)
    if not doc:
        return None, []
    for row in rows:
        row["result"] = json.loads(row["result"]) if row["result"] else None
    return doc, rows


def evidence(key):
    """Hoja y recuadro de una evidencia."""
    with LOCK:
        return next(((r["page_id"], r["boxes"][key]) for r in PAGES.values() if key in r["boxes"]), None)


def events(batch, cursor):
    """Eventos posteriores al cursor y si quedan hojas por procesar."""
    with LOCK:
        if batch not in BATCHES:
            return [], False
        rows = list(enumerate(EVENTS[batch][cursor:cursor+200], cursor+1))
        active = any(PAGES[p]["status"] in ("queued", "running")
                     for doc in BATCHES[batch] for p in DOCUMENTS[doc]["pages"])
    return rows, active


def snapshot(batch):
    with LOCK:
        if batch not in BATCHES:
            return None
        rows = [dict(PAGES[p]) for doc in BATCHES[batch] for p in DOCUMENTS[doc]["pages"]]
    done = sum(r["status"] == "completed" for r in rows)
    failed = sum(r["status"] == "failed" for r in rows)
    if done + failed == len(rows):
        status = "completed" if not failed else ("partial" if done else "failed")
    else:
        status = "queued" if all(r["status"] == "queued" for r in rows) else "running"
    return dict(batch_id=batch, status=status, total_pages=len(rows), completed=done,
                failed=failed, pending_reviews=sum(r["pending"] for r in rows),
                progress=sum(r["progress"] for r in rows) // len(rows),
                pages=[{k: v for k, v in r.items() if k not in ("result", "pending", "boxes")}
                       for r in rows])


def consolidate(batch):
    # Solo se agrupan identidades completas. Un escaneo no suma al original.
    with LOCK:
        rows = [(dict(PAGES[p]), DOCUMENTS[doc]["sha256"])
                for doc in BATCHES.get(batch, []) for p in DOCUMENTS[doc]["pages"]]
    groups = {}
    for row, digest in rows:
        if not row["result"]:
            continue
        result = json.loads(row["result"])
        fields = result["title"]
        identity = tuple(str(fields.get(k) or "").strip().upper()
                         for k in ("drawing_number", "revision", "sheet"))
        key = identity if all(identity) else (digest, row["number"])
        groups.setdefault(key, []).append(dict(
            page_id=row["page_id"], document_id=row["document_id"], page=row["number"],
            sha256=digest, vector=result["geometry"]["vector"],
            title=fields, references=result["tables"].get("references", [])))
    return [dict(primary_page_id=max(group, key=lambda v: v["vector"])["page_id"],
                 versions=group) for group in groups.values()]


def remove(batch):
    """Olvida un lote terminado y borra sus archivos. None si no existe y False si sigue en curso."""
    with LOCK:
        if batch not in BATCHES:
            return None
        if any(PAGES[p]["status"] in ("queued", "running")
               for doc in BATCHES[batch] for p in DOCUMENTS[doc]["pages"]):
            return False
        names = []
        for doc in BATCHES.pop(batch):
            names.append(doc + ".pdf")
            for key in DOCUMENTS.pop(doc)["pages"]:
                names.append(key + ".jpg")
                del PAGES[key]
        del EVENTS[batch]
    for name in names:
        (config.DATA / name).unlink(missing_ok=True)
    return True
