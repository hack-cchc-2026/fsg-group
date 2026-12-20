import cv2
import numpy as np
from fastapi import APIRouter, HTTPException
from fastapi.responses import Response

from ... import bim, config, store, vision

router = APIRouter()


@router.get("/documents/{document_id}", tags=["Resultados"])
def document(document_id: str, include_ocr: bool = False):
    """Resultados por hoja, tablas, cantidades, transformaciones y referencias de evidencia.

    En evidence, bbox corresponde a la imagen procesada y pdf_bbox al PDF visible.
    Ambos son [izquierda, arriba, derecha, abajo] en 0..1 desde la esquina superior izquierda.
    El objeto result de cada hoja es lo que POST /api/v1/ifc recibe en extraction.
    """
    doc, rows = store.results(document_id)
    if not doc:
        raise HTTPException(404, "Documento desconocido")
    pages = []
    for row in rows:
        result = row["result"]
        if result:
            if not include_ocr:
                result.pop("ocr", None)
            geometry = result.get("geometry", {})
            if "inverse_deskew" in geometry:
                for item in result["evidence"]:
                    item["pdf_bbox"] = vision.pdf_bbox(item["bbox"], geometry)
        pages.append(dict(page_id=row["page_id"], page=row["number"], status=row["status"], result=result))
    return dict(doc, pages=pages)


@router.get("/documents/{document_id}/bim-preview", tags=["BIM"])
def bim_preview(document_id: str):
    """Propuestas IFC 4.3 del P&ID PL260, sin crear activos ni publicar modelos.

    Cada sighting es una aparición del dibujo. Su evidence_id es el que se confirma en POST /api/v1/ifc.
    No requiere llamadas a Claude.
    """
    return bim.document_preview(document(document_id, include_ocr=False))


@router.get("/documents/{document_id}/findings", tags=["Resultados"])
def findings(document_id: str):
    """Hallazgos de todas las hojas. origin indica si el plano se contradice o si es una duda de lectura."""
    doc, rows = store.results(document_id)
    if not doc:
        raise HTTPException(404, "Documento desconocido")
    return [dict(f, page=r["number"]) for r in rows if r["result"] for f in r["result"]["findings"]]


@router.get("/evidence/{evidence_id}", tags=["Resultados"], response_class=Response,
         responses={200: {"content": {"image/jpeg": {}}}})
def evidence(evidence_id: str):
    """Recorte de la página orientada, con el área de lectura enmarcada."""
    found = store.evidence(evidence_id)
    if not found:
        raise HTTPException(404, "Evidencia desconocida")
    page, box = found
    path = config.DATA / (page + ".jpg")
    if not path.is_file():
        raise HTTPException(404, "Imagen no disponible")
    image = cv2.imdecode(np.frombuffer(path.read_bytes(), np.uint8), cv2.IMREAD_COLOR)
    h, w = image.shape[:2]
    x, y, r, b = (int(n*d) for n, d in zip(box, [w, h, w, h]))
    cv2.rectangle(image, (x-4, y-4), (r+4, b+4), (30, 90, 240), 3)
    part = image[max(0, y-90):b+90, max(0, x-90):r+90]
    return Response(cv2.imencode(".jpg", part)[1].tobytes(), media_type="image/jpeg",
                    headers={"Cache-Control": "private, no-store"})


@router.get("/pages/{page_id}/image", response_class=Response, tags=["Resultados"],
         responses={200: {"content": {"image/jpeg": {}}}})
def page_image(page_id: str):
    """Hoja orientada en el mismo sistema de coordenadas que las evidencias."""
    page = store.page(page_id)
    path = config.DATA / (page_id + ".jpg")
    if not page or page["status"] != "completed" or not path.is_file():
        raise HTTPException(404, "Hoja no disponible")
    return Response(path.read_bytes(), media_type="image/jpeg", headers={"Cache-Control": "private, no-store"})
