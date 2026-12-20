import hashlib
import re
from collections import defaultdict

import pymupdf

from . import bim, config, vision
from .checks import classify, review, tag_key, validate
from .claude import InvalidRegion, Reader
from .store import uid


def inside(box, region):
    x, y, r, b = box
    return region[0] <= (x+r)/2 <= region[2] and region[1] <= (y+b)/2 <= region[3]


def locate(row, local, region):
    x, y, r, b = region
    a, d, c, f = row.bbox
    refs = [local[i]["bbox"] for i in row.sources if 0 <= i < len(local)]
    if refs:
        return [min(i[0] for i in refs), min(i[1] for i in refs),
                max(i[2] for i in refs), max(i[3] for i in refs)], "ocr+claude"
    if 0 <= a < c <= 1 and 0 <= d < f <= 1:
        return [x+a*(r-x), y+d*(b-y), x+c*(r-x), y+f*(b-y)], "claude_estimate"
    return list(region), "region_only"


def valve_region(geometry, readings):
    x, y = geometry["split"]
    grid = geometry["side_grid"]
    def boundary(pattern, default):
        candidates = [o["bbox"][1] for o in readings if o["bbox"][0] >= x and
                      re.search(pattern, o["raw_value"].upper())]
        if not candidates:
            return default
        top = min(candidates)
        return max((v for v in grid if v <= top), default=top)
    start = boundary("LISTA DE V[ÁA]LV", y * .285)
    end = boundary("NOTAS DE SE", y * .62)
    if not .12 < start < end - .05 < y:
        return y * .285, y * .62
    return start, end


def jobs(geometry, doc_type, readings):
    x, y = geometry["split"]
    yield "notes", [0, y-.01, .50, 1], "Solo notes y references, una fila por nota o referencia."
    if doc_type == "PID":
        start, end = valve_region(geometry, readings)
        yield "lines", [x, 0, 1, start], "Solo line_list y tie_ins. Usa cells con line, description, from, to."
        yield "valves", [x, start, 1, end], """Solo valve_list. Una fila por registro de la rejilla,
sin títulos ni totales. Asigna IfcValve como clase candidata. No uses etiquetas del dibujo.
Separa las marcas de revisión de las cantidades. Preserva las líneas múltiples de line.
Transcribe function literalmente, sin añadir tildes ni corregir ortografía.
Usa sources de las celdas de la misma fila y null para cualquier dato dudoso."""
        yield "safety", [x, end, 1, y], "Solo notes de seguridad y anotaciones. Usa cells con description."
        yield "legend", [0, y*.84, x, y], """Solo legend. Una entrada por código de la leyenda.
Según su descripción propón mecanismo, accionamiento y función IFC de cada válvula.
Si no hay evidencia usa UNKNOWN y NOTDEFINED. OTHER solo para mecanismos conocidos sin enumeración."""
        yield "equipment", [0, 0, x, .18], "Solo equipment_header, una ficha por equipo y sus condiciones."
    else:
        for i, (top, bottom) in enumerate([(0, .52), (.48, 1)]):
            yield f"side_{i}", [x, y*top, 1, min(1, y*bottom+.005)], """
Localiza steel, steel_summary, plates, accessories, others y notes. Usa cells con claves
quantity, unit_value, unit, subtotal, subtotal_unit, description y kind (total o data).
Conserva unidades originales de los encabezados. Números sin unidades. En steel usa
unit para longitud unitaria y subtotal_unit para longitud total. Conserva los rótulos
de totales en description. En others transcribe quantity sin inventar subtotales."""
    if doc_type == "structural":
        yield "supports", [0, 0, x, y], "Solo tablas interiores de tipos de soporte (supports)."


def process(path, name, page_id, number, progress, mode="pipeline"):
    progress("opening", 2)
    with open(path, "rb") as source:
        source_hash = hashlib.file_digest(source, "sha256").hexdigest()
    with config.PDF_LOCK, pymupdf.open(path) as doc:
        image, geometry = vision.prepare(doc[number-1])
    (config.DATA / f"{page_id}.jpg").write_bytes(vision.jpeg(image, 7000))
    progress("layout", 10)
    readings = vision.ocr_page(image, geometry, progress)
    reader = Reader()
    tables = defaultdict(list)
    evidence = {}
    occurrences = defaultdict(list)
    result = dict(page_id=page_id, page=number, mode=mode, geometry=geometry, tables=tables,
                  source_sha256=source_hash, source_name=name,
                  findings=[], occurrences=occurrences, counts=[], title={}, usage=reader.usage)
    x, y = geometry["split"]

    def add(block, raw, box, method):
        key = uid()
        evidence[key] = dict(id=key, region=block, bbox=box, raw_value=raw, method=method)
        return key

    result["candidates"] = []
    result["model"] = config.EXTRACT
    result["contract"] = "PL260-IFC/1"

    def candidate(ref, state, reason, **values):
        fields = evidence[ref].get("fields", {})
        result["candidates"].append(dict(
            evidence_id=ref, status=state, reason=reason, observation=fields.get("observation"),
            uncertainty=fields.get("uncertainty"), blocking_reason=fields.get("blocking_reason"),
            **values))

    def issue(ref, rule, reason):
        result["findings"].append(dict(id=uid(), rule=rule, reason=reason, value=None,
                                       status="uncertain_reading", evidence_ids=[ref]))

    def record_tag(row, ref, box):
        key = tag_key(row.fields.get("tag", ""))
        symbol = row.fields.get("symbol", "uncertain")
        blocked = row.fields.get("blocking_reason")
        doubt = row.fields.get("uncertainty")
        if not key or symbol != "visible" or blocked or doubt or evidence[ref]["method"] == "region_only":
            candidate(ref, "blocked" if blocked else "uncertain", blocked or doubt or symbol, tag=key)
            if blocked or doubt or symbol not in ("note", "fragment"):
                issue(ref, "symbol_uncertain", "Confirmar etiqueta y símbolo antes de contar.")
            return
        for previous, ids in occurrences.items():
            for old in ids:
                if vision.overlap(box, evidence[old]["bbox"]) <= .45:
                    continue
                if previous == key:
                    candidate(ref, "duplicate", "overlap", duplicate_of=old, tag=key)
                else:
                    candidate(ref, "blocked", "conflicting_label", tag=key)
                    issue(ref, "conflicting_label", f"Dos códigos en la misma posición: {previous} y {key}")
                    result["findings"][-1]["evidence_ids"].append(old)
                return
        occurrences[key].append(ref)
        evidence[ref]["symbol"] = "visible"
        candidate(ref, "extracted", "visual_symbol", tag=key)

    def extract(stage, region, prompt):
        local = [o for o in readings if inside(o["bbox"], region)]
        try:
            extracted = reader.extract(image, region, prompt, local, stage=stage)
        except InvalidRegion:
            ref = add(stage, " ".join(o["raw_value"] for o in local), region, "failed_contract")
            candidate(ref, "blocked", "invalid_contract", block=stage)
            issue(ref, "invalid_contract", f"Revisar {stage}: dos respuestas fuera de contrato.")
            result.setdefault("incomplete_regions", []).append(ref)
            return
        for row in extracted:
            box, method = locate(row, local, region)
            ref = add("graphics" if row.block == "tags" else row.block, row.raw_value, box, method)
            evidence[ref].update(stage=stage, crop=region, fields=row.fields,
                                 model_bbox=list(row.bbox), sources=row.sources,
                                 ocr_sources=[dict(local[i], local_index=i) for i in row.sources
                                              if 0 <= i < len(local)])
            exclusive = {"graphics": "tags", "valves": "valve_list", "legend": "legend"}
            if ((stage in exclusive and exclusive[stage] != row.block)
                    or (row.block in exclusive.values() and exclusive.get(stage) != row.block)):
                candidate(ref, "blocked", "wrong_region")
                issue(ref, "wrong_region", "El bloque no corresponde al recorte.")
                continue
            if row.block == "tags":
                record_tag(row, ref, box)
                continue
            rows = tables[row.block]
            fields = {k: v for k, v in row.fields.items() if k != "observation"}
            duplicate = next((r["evidence_id"] for r in rows if r["fields"] == fields and
                              vision.overlap(evidence[r["evidence_id"]]["bbox"], box) > .4), None)
            if duplicate:
                candidate(ref, "duplicate", "overlap", duplicate_of=duplicate)
                continue
            blocked = fields.get("blocking_reason")
            doubt = fields.get("uncertainty")
            state = "blocked" if blocked else "uncertain" if doubt else "extracted"
            candidate(ref, state, blocked or doubt, block=row.block)
            rows.append(dict(fields=fields, evidence_id=ref, status="uncertain_reading"
                             if blocked or doubt else "ok"))
            if row.block == "title":
                result["title"].update(row.fields)
            if blocked or doubt:
                issue(ref, "reading_blocked" if blocked else "reading_uncertain",
                      "Revisión manual · " + (row.fields.get("tag") or row.block) + " · " +
                      (row.fields.get("observation") or blocked or doubt))

    progress("title", 51)
    extract('title', [.415, y-.018, 1, 1], """Solo title y revisions. La viñeta es un registro title con
fields.drawing_number, revision, sheet, description, project y client. Incluye todos los
registros revisions en orden vertical con fields.revision, date, description y firmas.""")
    title = result["title"]
    code = title.get("drawing_number", "").upper()
    desc = title.get("description", "").upper()
    if "DIAGRAMA" in desc or "P&ID" in desc or "-ER00-" in code:
        doc_type = "PID"
    elif "SOPORTE" in desc or "-EC00-" in code:
        doc_type = "structural"
    else:
        doc_type = "unknown"
    result["document_type"] = doc_type
    for index, (stage, region, instructions) in enumerate(jobs(geometry, doc_type, readings)):
        progress(stage, 55+index*3)
        extract(stage, region, instructions)

    if doc_type == "PID":
        # La lista no se pasa al lector del dibujo para no sesgar el conteo.
        parts = list(vision.tiles([0, 0, x, y*.86], image, 2100, 260))
        for i, region in enumerate(parts):
            progress(f"graphics_{i+1}_of_{len(parts)}", 70+int(15*i/len(parts)))
            extract("graphics", region, """Solo tags de válvulas junto a símbolos del dibujo, incluso
rotados, incompletos o partidos en varias líneas. Para IfcValve usa symbol=visible solo si ves el símbolo asociado. Un registro por aparición, tag
transcrito exactamente. Usa sources solo de la etiqueta correspondiente. Excluye equipos,
notas, leyendas y tuberías. Si un recuadro de accionamiento y un tag de válvula comparten
símbolo, el recuadro es una anotación (symbol=note), no una segunda válvula. Un salto
de línea no implica incertidumbre. No deduzcas numeración ausente.""")
        for o in readings:
            if not inside(o["bbox"], [0, 0, x, y*.86]):
                continue
            raw = o["raw_value"]
            key = tag_key(raw)
            if re.fullmatch(r"(?:[A-Z]{1,3}V-DN\d{1,4}(?:-\d{1,4})?|P[SR]V-\d+)", key):
                ref = add("ocr_candidate", raw, o["bbox"], o["method"])
                match = next((i for label, ids in occurrences.items() for i in ids
                              if (key == label or label.startswith(key + "-"))
                              and vision.overlap(o["bbox"], evidence[i]["bbox"]) > .55), None)
                if match:
                    candidate(ref, "duplicate", "covered_by_symbol", duplicate_of=match, tag=key)
                else:
                    candidate(ref, "uncertain", "ocr_without_symbol", tag=key)
                    issue(ref, "ocr_without_symbol", "OCR sin símbolo confirmado. Revisar nota o fragmento.")

    progress("validation", 86)
    for block, rows in tables.items():
        rows.sort(key=lambda row: evidence[row["evidence_id"]]["bbox"][1])
    validate(result, name)
    # Verificar celdas con contenido OCR que quedaron entre registros de la tabla.
    grid = geometry["side_grid"]
    valves = tables.get("valve_list", [])
    if valves:
        boxes = [evidence[r["evidence_id"]]["bbox"] for r in valves]
        lo, hi = min(b[1] for b in boxes), max(b[3] for b in boxes)
        for a, b in zip(grid, grid[1:]):
            region = [x, a, .97, b]
            if not (lo < a < b < hi) or any(inside(box, region) for box in boxes):
                continue
            items = [o["raw_value"] for o in readings if inside(o["bbox"], region)]
            if items:
                ref = add("valve_list", " ".join(items), region, "ocr_grid")
                candidate(ref, "blocked", "omitted_row")
                result["findings"].append(dict(id=uid(), rule="omitted_row", status="uncertain_reading",
                    reason="Fila con texto OCR sin registro extraído.", evidence_ids=[ref], value=None))
    for item in list(evidence.values()):
        if item["method"] in ("region_only", "claude_estimate"):
            result["findings"].append(dict(id=uid(), rule="unconfirmed_location",
                reason="Ubicación visual sin anclaje OCR.", status="uncertain_reading",
                evidence_ids=[item["id"]], value=None))
    result["evidence"] = list(evidence.values())
    result["ocr"] = readings
    bim.prepare_candidates(result)
    classify(result)
    result["review"] = review(result)
    progress("manual_review", 98)
    return result
