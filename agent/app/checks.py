import re
import unicodedata
from collections import defaultdict
from decimal import Decimal, InvalidOperation

from .store import uid


def tag_key(value):
    # Solo se ignoran separadores en globos PSV / PRV, nunca ceros iniciales.
    value = re.sub(r"\s+", "", value.upper()).replace("–", "-")
    value = re.sub(r"""(\d+/\d+)(?:''|["”″“])?(?=-\d+$)""", r'\1"', value)
    return re.sub(r"^(PSV|PRV)-?(\d+)$", r"\1-\2", value)


def numeric(s):
    try:
        number = Decimal(str(s).strip().replace(",", "."))
        if number.is_finite() and abs(number) <= 10**10:
            return number
    except InvalidOperation:
        pass
    return None


def is_total(fields):
    return (str(fields.get("kind", "")).strip().lower() == "total" or
            bool(re.match(r"^(?:PESO |LONGITUD )?TOTAL\b",
                          str(fields.get("description", "")).strip(), re.I)))


# Reglas que comparan dos partes del plano entre sí.
CROSS_CHECKS = {"revision", "filename", "legend_review", "total", "subtotal", "ambiguous_rows",
                "tag_difference", "tag_presence", "tag_count", "tag_pattern"}
ANCHORED = {"ocr+claude", "ocr", "ocr_90"}


def classify(result):
    """Separa las discrepancias del propio plano de las fallas o dudas de lectura.

    drawing: el plano se contradice y ambas lecturas son firmes. Nunca se supone
    el valor correcto. Una persona debe confirmarlo.
    reading: falla o duda de lectura. Si Opus la resolvió con la imagen, queda
    como informativa con requires_confirmation en False.
    """
    evidence = {e["id"]: e for e in result.get("evidence", [])}
    counts = result.get("counts", [])
    by_row = {ref: c for c in counts for ref in c.get("row_ids", [])}
    reconciled = {c["tag"]: c["detected_tags"] for c in counts
                  if c.get("declared_quantity") is not None
                  and c["declared_quantity"] == c.get("detected_tags")}
    mentions = {c["evidence_id"]: c.get("tag") for c in result.get("candidates", [])}

    def doubt(e):
        fields = e.get("fields", {})
        return fields.get("uncertainty") or fields.get("blocking_reason")

    for f in result["findings"]:
        refs = f.get("evidence_ids", [])
        items = [evidence[r] for r in refs if r in evidence]
        origin, confirm, note = "reading", True, None
        rule = f["rule"]
        if rule in CROSS_CHECKS:
            firm = items and len(items) == len(refs) and all(
                e.get("method") in ANCHORED and not doubt(e) for e in items)
            drawn = sum(e.get("region") == "graphics" for e in items)
            # Una etiqueta que no se encontró puede ser una omisión de lectura.
            row = next((by_row[r] for r in refs if r in by_row), None)
            unseen = ((rule == "tag_presence" and not drawn) or
                      (rule == "tag_count" and (not row or drawn < row["declared_quantity"])))
            if firm and not unseen:
                origin = "drawing"
        elif rule == "unconfirmed_location" and len(items) == 1:
            e = items[0]
            if (e.get("method") == "claude_estimate" and not doubt(e)
                    and e.get("region") not in ("graphics", "valve_list")):
                confirm = False
                note = "El OCR no detectó este texto. Opus lo leyó en la imagen y la ubicación es aproximada."
        elif rule == "ocr_without_symbol" and len(refs) == 1 and mentions.get(refs[0]) in reconciled:
            tag = mentions[refs[0]]
            confirm = False
            note = (f"{tag} ya concilia con la lista ({reconciled[tag]} de {reconciled[tag]}). "
                    "El texto es una mención, no otra válvula.")
        f.update(origin=origin, requires_confirmation=confirm, resolution=note)


def plain(text):
    """Mayúsculas sin tildes, espacios ni signos, para comparar el OCR con lo que escribió Opus."""
    return re.sub(r"[^A-Z0-9]", "", unicodedata.normalize("NFKD", str(text)).upper())


def review(result):
    """Deja a la vista qué debe confirmar una persona y qué reparó Opus sobre el OCR.

    Una reparación es un texto que el OCR no detectó o que leyó con otros caracteres.
    No se listan los cambios que solo reponen tildes, espacios o signos.
    """
    findings = result.get("findings", [])
    if any("origin" not in f for f in findings):
        classify(result)
    confirm = [f for f in findings if f["requires_confirmation"]]
    waiting = {ref for f in confirm for ref in f.get("evidence_ids", [])}
    repairs = []
    for e in result.get("evidence", []):
        read = [s["raw_value"] for s in e.get("ocr_sources", [])]
        omitted = e.get("method") == "claude_estimate"
        changed = []
        if e.get("method") == "ocr+claude" and read:
            seen = "".join(map(plain, read))
            changed = [w for w in re.split(r"[\s|]+", str(e.get("raw_value") or ""))
                       if plain(w) not in seen]
        if not omitted and not changed:
            continue
        repairs.append(dict(
            evidence_id=e["id"], region=e.get("region"),
            kind="omitted_by_ocr" if omitted else "corrected", value=e.get("raw_value"),
            ocr=read, changed=changed, note=(e.get("fields") or {}).get("observation"),
            requires_confirmation=e["id"] in waiting))
    return dict(
        pending=len(confirm),
        discrepancies=[f for f in confirm if f["origin"] == "drawing"],
        readings_to_review=[f for f in confirm if f["origin"] != "drawing"],
        resolved_by_opus=[f for f in findings if not f["requires_confirmation"]],
        repairs=repairs)


def validate(result, name):
    tables = result["tables"]
    title = result["title"]
    findings = result["findings"]
    occurrences = result["occurrences"]
    is_pid = result["document_type"] == "PID"

    def flag(rule, reason, rows=(), ids=()):
        refs = list(dict.fromkeys([row["evidence_id"] for row in rows] + list(ids)))
        findings.append(dict(id=uid(), rule=rule, reason=reason, status="uncertain_reading",
                             evidence_ids=refs, value=None))
        for row in rows:
            row["status"] = "uncertain_reading"

    for field in ("drawing_number", "sheet", "revision", "description"):
        if not title.get(field):
            flag("missing_title", f"Falta {field} en la viñeta", tables.get("title", []))
    if result["geometry"]["layout_uncertain"]:
        flag("layout", "No se confirmaron todos los separadores de la plantilla.")
    if result["document_type"] == "unknown":
        flag("classification", "Disciplina sin identificar", tables.get("title", []))
    revisions = tables.get("revisions", [])
    if not revisions:
        flag("missing_table", "Falta la tabla de revisiones.")
    else:
        latest = revisions[-1]["fields"].get("revision")
        if not latest or latest != title.get("revision"):
            flag("revision", "Última revisión y viñeta no coinciden.",
                 revisions[-1:] + tables.get("title", []))
    match = re.search(r"_([A-Za-z0-9]+)-(\d+)\.pdf$", name, re.I)
    if match and match[1].upper() != (title.get("revision") or "").upper():
        flag("filename", "La revisión del nombre es distinta de la viñeta.", tables.get("title", []))

    for block in (["valve_list", "line_list"] if is_pid else
                  ["steel", "plates", "accessories"] if result["document_type"] == "structural" else []):
        if not tables.get(block):
            flag("missing_table", f"No se encontró {block}.")
    for row in tables.get("legend", []):
        text = row["fields"].get("description", "")
        if re.search(r"\bALARMA\b.*\bREGULADOR\b", text, re.I):
            flag("legend_review", "Posible combinación de alarma y regulador en una sola entrada.", [row])
    # La tabla OTROS del perfil PL260 no tiene columna de subtotal.
    for row in tables.get("others", []):
        if numeric(row["fields"].get("quantity")) is None:
            flag("quantity_review", "Confirmar cantidad en otros materiales.", [row])
    for block in ("steel", "plates", "accessories", "steel_summary"):
        amounts = []
        missing_units = []
        for row in tables.get(block, []):
            f = row["fields"]
            subtotal = numeric(f.get("subtotal"))
            if subtotal is None:
                flag("arithmetic", "Subtotal ilegible en " + block, [row])
                continue
            if is_total(f):
                if amounts and abs(sum(amounts)-subtotal) > Decimal(".005")*(len(amounts)+1):
                    flag("total", "Suma fuera de tolerancia en " + block, [row])
                amounts.clear()
                continue
            n, price = numeric(f.get("quantity")), numeric(f.get("unit_value"))
            if (amounts and row is tables[block][-1] and n is None and price is None
                    and not f.get("description") and not f.get("kind")):
                flag("total_review", "Última fila sin identificar. Confirmar si corresponde al total.", [row])
                continue
            amounts.append(subtotal)
            if n is not None and price is not None:
                unit, target = (str(f.get(k) or "").strip().lower() for k in ("unit", "subtotal_unit"))
                if block == "steel" and (unit, target) not in {("mm", "m"), ("mm", "mm"), ("m", "m"), ("m", "mm")}:
                    missing_units.append(row)
                    continue
                factor = {("mm", "m"): 1000, ("m", "mm"): Decimal(".001")}.get((unit, target), 1)
                if abs(n*price/factor-subtotal) > Decimal(".01"):
                    flag("subtotal", "Revisar cantidad, unidad y subtotal en " + block, [row])
        if missing_units:
            flag("units_review", "Verificar las unidades de longitud antes de multiplicar.", missing_units)
    if not is_pid:
        return
    grouped = defaultdict(list)
    invalid_tags = set()
    for row in tables.get("valve_list", []):
        if row["fields"].get("kind") == "total":
            continue
        tag = tag_key(row["fields"].get("tag", ""))
        v = numeric(row["fields"].get("quantity"))
        if not tag or v is None or v <= 0 or v != int(v):
            flag("invalid_row", "Código o cantidad ilegible", [row])
            invalid_tags.add(tag)
            continue
        grouped[tag].append(row)
    missing = set(occurrences) - set(grouped)
    for tag, rows in grouped.items():
        values = [numeric(r["fields"].get("quantity")) for r in rows]
        if len(rows) > 1:
            flag("ambiguous_rows", f"Varias filas para {tag}. Revisar antes de sumar.", rows)
            continue
        n = int(sum(values))
        ids = occurrences.get(tag, [])
        check = dict(tag=tag, declared_quantity=n, detected_tags=len(ids),
                     detected_symbols=None, occurrence_ids=ids,
                     row_ids=[row["evidence_id"] for row in rows])
        result["counts"].append(check)
        if not ids:
            # Una coincidencia de prefijo es candidata, nunca sustituye al original.
            prefix = tag.rsplit("-", 1)[0] + "-"
            alternatives = sorted(k for k in missing if k.startswith(prefix))
            if len(alternatives) == 1:
                other = alternatives[0]
                check["candidate_tag"] = other
                check["candidate_occurrence_ids"] = occurrences[other]
                flag("tag_difference", f"Lista {tag}, posible correspondencia gráfica {other}.",
                     rows, occurrences[other])
                missing.remove(other)
            else:
                flag("tag_presence", f"No se ubicó {tag} en el dibujo.", rows)
        elif n != len(ids):
            flag("tag_count", f"{tag}: lista {n}, etiquetas observadas {len(ids)}.", rows, ids)
        elif re.fullmatch(r"[A-Z]+-DN\d+-\d+", tag) and len(tag.rsplit("-", 1)[1]) != 2:
            flag("tag_pattern", f"Numeración inesperada en {tag}.", rows, ids)
    for tag in sorted(missing - invalid_tags):
        flag("tag_presence", f"{tag} aparece solo en el dibujo.", ids=occurrences[tag])
        result["counts"].append(dict(tag=tag, declared_quantity=None, detected_tags=len(occurrences[tag]),
                                     detected_symbols=None, occurrence_ids=occurrences[tag], row_ids=[]))
