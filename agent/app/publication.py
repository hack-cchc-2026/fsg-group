"""Conversión de los datos extraídos a IFC y BCF. No guarda nada."""
import cv2
import numpy as np
from fastapi import APIRouter, HTTPException, Response
from pydantic import BaseModel, ConfigDict, Field, StrictBool

from . import bim, checks, config, exchange, store, vision

router = APIRouter(tags=["BIM"])


class Confirmation(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    evidence_id: str = Field(min_length=1, max_length=64)
    asset_id: str = Field(pattern=r"^[a-zA-Z0-9][a-zA-Z0-9._/-]{0,99}$")
    reviewer: str = Field(min_length=1, max_length=100)
    confirm_symbol_and_identity: StrictBool


class Conversion(BaseModel):
    model_config = ConfigDict(extra="forbid")
    document_id: str | None = Field(default=None, min_length=1, max_length=64)
    page: int = Field(default=1, ge=1)
    extraction: dict | None = None
    confirmations: list[Confirmation] = Field(min_length=1, max_length=5000)


def profile_report(result, sha256=None):
    report = bim.preview(result, source_sha256=sha256)
    if report["stage"] != "proposal_only" or result.get("contract") != "PL260-IFC/1":
        raise HTTPException(409, "Se requiere una extracción IFC-first del P&ID PL260")
    return report


def confirmed(report, body):
    """Valida una confirmación contra la propuesta de la hoja y arma su registro."""
    if not body.confirm_symbol_and_identity:
        raise HTTPException(422, "Falta confirmar símbolo e identidad")
    matches = [g for g in report["groups"] for s in g["sightings"]
               if s["evidence_id"] == body.evidence_id]
    if len(matches) != 1:
        raise HTTPException(409, "Falta una correspondencia única para la evidencia")
    group = matches[0]
    if group["status"] == "blocked" or group["missing_properties"]:
        raise HTTPException(409, detail=group["reasons"])
    asset = body.asset_id.upper()
    return dict(evidence_id=body.evidence_id, asset_id=asset, reviewer=body.reviewer,
                proposal=group["proposal"], global_id=exchange.global_id("asset/" + asset))


@router.post("/ifc")
def convert(body: Conversion):
    """Convierte a IFC 4.3 las válvulas extraídas y confirmadas y devuelve el archivo en la respuesta.

    Envía document_id y page para usar una hoja que este servicio aún tiene en memoria,
    o extraction con el objeto result de una hoja tal como lo entrega
    GET /api/v1/documents/{document_id}. Cada elemento de confirmations confirma una aparición
    del dibujo y le asigna su código de activo. El evidence_id de cada aparición está en
    sightings de GET /api/v1/documents/{document_id}/bim-preview.

    La respuesta trae el IFC con los valores ya corregidos por Opus, repairs con esas
    correcciones, discrepancies con las contradicciones del plano que una persona debe
    confirmar y not_exported con las válvulas que quedan fuera del archivo por esa causa.
    No guarda nada. El inventario no incluye geometría.
    """
    if (body.document_id is None) == (body.extraction is None):
        raise HTTPException(422, "Envía document_id o extraction, uno de los dos")
    if body.extraction is not None:
        result = body.extraction
        try:
            report = profile_report(result)
            notes = checks.review(result)
        except (AttributeError, IndexError, KeyError, TypeError, ValueError) as exc:
            raise HTTPException(422, "extraction no tiene el formato de result") from exc
        if not all(report["source"].get(k) for k in ("sha256", "page_id", "page")):
            raise HTTPException(422, "extraction necesita source_sha256, page_id y page")
    else:
        doc, rows = store.results(body.document_id)
        row = next((r for r in rows if r["number"] == body.page), None)
        if not row:
            raise HTTPException(404, "Documento u hoja desconocidos")
        if not row["result"]:
            raise HTTPException(409, "La hoja aún no terminó")
        result = row["result"]
        report = profile_report(result, doc["sha256"])
        notes = checks.review(result)
    items, problems, used = [], [], set()
    for entry in body.confirmations:
        try:
            item = confirmed(report, entry)
            if {entry.evidence_id, "asset/" + item["asset_id"]} & used:
                raise HTTPException(409, "Evidencia o activo repetido")
        except HTTPException as error:
            problems.append(dict(evidence_id=entry.evidence_id, asset_id=entry.asset_id,
                                 problem=error.detail))
            continue
        used.update((entry.evidence_id, "asset/" + item["asset_id"]))
        items.append(item)
    if problems:
        raise HTTPException(422, detail=problems)
    source = report["source"]
    try:
        data = exchange.make_ifc(items, source)
    except (KeyError, TypeError, ValueError) as exc:
        raise HTTPException(422, "No se pudo generar el IFC con estos datos") from exc
    return dict(ifc_schema=bim.SCHEMA, profile=bim.PROFILE, source_sha256=source["sha256"],
                drawing_number=source["title"].get("drawing_number"),
                revision=source["title"].get("revision"), sheet=source["title"].get("sheet"),
                valves=[dict(asset_id=a["asset_id"], global_id=a["global_id"],
                             tag=a["proposal"]["PL260_PID"]["SourceTag"],
                             evidence_id=a["evidence_id"], reviewer=a["reviewer"]) for a in items],
                not_exported=[dict(tag=g["tag"], reasons=g["reasons"], finding_ids=g["finding_ids"])
                              for g in report["groups"] if g["status"] == "blocked"],
                discrepancies=notes["discrepancies"], repairs=notes["repairs"],
                ifc=data.decode("ascii"))


@router.get("/documents/{document_id}/issues.bcfzip", response_class=Response)
def issues(document_id: str):
    """Exporta los hallazgos del documento con los recortes disponibles.

    Las decisiones se registran en el sistema que consume este servicio.
    """
    doc, rows = store.results(document_id)
    if not doc:
        raise HTTPException(404, "Documento desconocido")
    done = [r for r in rows if r["result"]]
    found = [dict(f, created=r["updated"], page=r["number"]) for r in done for f in r["result"]["findings"]]
    if not found:
        raise HTTPException(409, "No hay hallazgos para exportar")
    boxes = {e["id"]: (r["page_id"], e["bbox"]) for r in done for e in r["result"]["evidence"]}
    current = image = None

    def snapshot(ref):
        nonlocal image, current
        if ref not in boxes:
            return None
        page, box = boxes[ref]
        path = config.DATA / (page + ".jpg")
        if not path.is_file():
            return None
        if page != current:
            image = cv2.imdecode(np.frombuffer(path.read_bytes(), np.uint8), cv2.IMREAD_COLOR)
            current = page
        if image is None:
            return None
        part = vision.crop(image, box, 65)
        if max(part.shape[:2]) > 1200:
            scale = 1200 / max(part.shape[:2])
            part = cv2.resize(part, None, fx=scale, fy=scale)
        return cv2.imencode(".png", part)[1].tobytes()

    return Response(exchange.make_bcf(found, snapshot), media_type="application/zip",
                    headers={"Content-Disposition": 'attachment; filename="incidencias.bcfzip"',
                             "Cache-Control": "no-store"})
