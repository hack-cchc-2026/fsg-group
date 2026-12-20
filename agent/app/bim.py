"""Proyección de solo lectura del JSON de extracción hacia conceptos IFC 4.3."""
import json
import re
from functools import lru_cache
from xml.etree import ElementTree
from uuid import uuid4
from pathlib import Path

SCHEMA = "IFC4X3_ADD2"
PROFILE = "PL260-PID/1.1"


def valve_code(value):
    """Acepta un prefijo de leyenda o un tag completo, incluso partido en dos líneas."""
    match = re.match(r"^\s*([A-Z]+)(?=$|[:\s\d–—-])", value.strip().upper())
    return match[1] if match else ""


def valve_proposal(tag, fields):
    """Sugerencias según la leyenda PL260. El código no demuestra la función de una BV."""
    clean = tag.strip().upper()
    prefix = valve_code(clean)
    common = {}
    if prefix == "BV":
        common["ValveMechanism"] = "BALL"
    if prefix == "DV":
        common["ValveMechanism"] = "OTHER"
    if prefix == "NV":
        common["ValveMechanism"] = "NEEDLE"
    if prefix in ("FV", "SOV"):
        common["ValveOperation"] = {"FV": "FLOAT", "SOV": "SOLENOID"}[prefix]
    data = {"SourceTag": tag}
    for key, target in (("service", "ServiceCode"), ("function", "SourceFunction"),
                        ("operation", "OperationCode"), ("line", "SourceLine")):
        if fields.get(key):
            data[target] = fields[key]
    size = re.search(r"-DN([1-9]\d*)(?:-|$)", clean)
    if size:
        data["NominalSizeCode"] = "DN" + size[1]
    if prefix == "DV":
        data["SourceMechanism"] = "Diafragma"
    return {
        "type_class": "IfcValveType",
        "occurrence_class": "IfcValve",
        "proposed_type_predefined_type": (
            "CHECK" if prefix == "CV" and "ANTIRRETORNO" in fields.get("function", "").upper()
            else "NOTDEFINED"
        ),
        "Pset_ValveTypeCommon": common,
        "PL260_PID": data,
    }


@lru_cache(maxsize=1)
def required_properties():
    """Perfil local de presencia y tipos. La validación del modelo completo usa IfcTester."""
    ids = ElementTree.parse(Path(__file__).resolve().parents[1] / "bim" / "valvulas.ids")
    spec, = ids.findall(".//{*}specification")
    if spec.get("ifcVersion") != SCHEMA:
        raise ValueError("Versión IDS incompatible")
    requirements = {}
    for prop in spec.findall("./{*}requirements/{*}property"):
        if prop.get("cardinality") != "required":
            continue
        if prop.findtext("./{*}propertySet/{*}simpleValue") != "PL260_PID":
            raise ValueError("Conjunto IDS no soportado")
        name = prop.findtext("./{*}baseName/{*}simpleValue")
        requirements[name] = prop.attrib["dataType"]
    if not requirements:
        raise ValueError("Perfil IDS sin propiedades obligatorias")
    return requirements


def prepare_candidates(page):
    """Completa el historial antes de persistir. Cada lectura conserva su evidencia."""
    if page["document_type"] != "PID":
        return
    ledger = {c["evidence_id"]: c for c in page["candidates"]}
    groups = preview(page)["groups"]
    used = set()
    for group in groups:
        refs = group["row_evidence_ids"] + [s["evidence_id"] for s in group["sightings"]]
        used.update(refs)
        for ref in refs:
            entry = ledger[ref]
            entry.update(status=group["status"], reasons=group["reasons"])
            if ref in group["row_evidence_ids"]:
                entry["ifc"] = group["proposal"]
        if group["missing_properties"]:
            page["findings"].append(dict(id=uuid4().hex, rule="ids_missing", value=None,
                status="uncertain_reading", evidence_ids=refs,
                reason="Faltan propiedades IDS: " + ", ".join(group["missing_properties"])))
        for reason in set(group["reasons"]) & {"ambiguous_legend", "missing_legend", "legend_conflict"}:
            page["findings"].append(dict(id=uuid4().hex, rule=reason, value=None,
                status="uncertain_reading", evidence_ids=refs,
                reason=f"Revisar la leyenda de {group['tag']} antes de proponer su tipo IFC."))
    for e in page["evidence"]:
        if e["region"] in ("graphics", "valve_list") and e["id"] not in used:
            c = ledger.get(e["id"])
            if c and c["status"] == "extracted":
                c.update(status="blocked", reason="no_unique_match")


def apply_legend(projection, tag, rows):
    code = valve_code(tag)
    matches = [r for r in rows if code and r["fields"].get("category") == "valve"
               and valve_code(r["fields"].get("code", "")) == code]
    if len(matches) != 1:
        return "ambiguous_legend" if matches else "missing_legend"
    entry = matches[0]
    f = entry["fields"]
    if f.get("uncertainty") or f.get("blocking_reason"):
        return "ambiguous_legend"
    projection["legend_evidence_id"] = entry["evidence_id"]
    common = {}
    if f.get("mechanism") not in (None, "UNKNOWN"):
        common["ValveMechanism"] = f["mechanism"]
    if f.get("actuation") not in (None, "UNKNOWN"):
        common["ValveOperation"] = f["actuation"]
    preset = projection["Pset_ValveTypeCommon"]
    if any(k in preset and preset[k] != v for k, v in common.items()):
        return "legend_conflict"
    projection["Pset_ValveTypeCommon"] = common
    projection["PL260_PID"]["SourceMechanism"] = f.get("description", "")
    # La sugerencia del lector queda en la evidencia. Un mecanismo por sí solo
    # no demuestra la función. Solo aceptar funciones explícitas del perfil.
    description = " ".join(f.get("description", "").upper().split())
    for pattern, kind in (
        (r"V[ÁA]LVULA DE (?:RETENCI[ÓO]N|ANTIR?RETORNO)", "CHECK"),
        (r"V[ÁA]LVULA DE AL[ÍI]VIO(?: DE PRESI[ÓO]N)?", "PRESSURERELIEF"),
        (r"V[ÁA]LVULA DE AISLAMIENTO", "ISOLATING"),
    ):
        if re.fullmatch(pattern, description):
            projection["proposed_type_predefined_type"] = kind
            break
    return None


def preview(page, *, source_sha256=None):
    """No crea activos, GlobalIds, geometría ni vínculos a partir de texto repetido."""
    title = page.get("title", {})
    result = {
        "profile": PROFILE, "target_schema": SCHEMA, "stage": "proposal_only",
        "source": {"sha256": source_sha256 or page.get("source_sha256"),
                   "page_id": page.get("page_id"), "file": page.get("source_name"),
                   "page": page.get("page"), "title": title, "geometry": page.get("geometry")},
        "evidence": page.get("evidence", []),
        "incomplete_regions": page.get("incomplete_regions", []),
        "groups": [], "unmapped_rows": [], "unmatched_tags": [],
        "findings": page.get("findings", []), "candidates": page.get("candidates", []),
    }
    if page.get("document_type") != "PID" or not re.match(
            r"^PL260-", title.get("drawing_number") or "", re.I):
        result["stage"] = "unsupported_profile"
        return result
    evidence = {e["id"]: e for e in page.get("evidence", [])}
    rows = {r["evidence_id"]: r for r in page.get("tables", {}).get("valve_list", [])
            if r["fields"].get("kind") != "total"}
    usage = {}
    for label, ids in page.get("occurrences", {}).items():
        for ref in ids:
            usage.setdefault(ref, []).append(label)

    def sightings(tag):
        return [{"evidence_id": ref, "bbox": evidence.get(ref, {}).get("bbox"),
                 "method": evidence.get(ref, {}).get("method"),
                 "raw_value": evidence.get(ref, {}).get("raw_value"),
                 "symbol_proposed": evidence.get(ref, {}).get("symbol") == "visible",
                 "symbol_verified": False, "ifc_global_id": None}
                for ref in page.get("occurrences", {}).get(tag, [])]

    used_rows = set()
    matched_tags = set()
    for count in page.get("counts", []):
        tag = count["tag"]
        if count.get("declared_quantity") is None:
            continue
        matched_tags.add(tag)
        refs = count["row_ids"]
        used_rows.update(refs)
        found = sightings(tag)
        ids = [e["evidence_id"] for e in found]
        related = set(refs + ids + count.get("candidate_occurrence_ids", []))
        flags = [f["id"] for f in result["findings"]
                 if not f.get("evidence_ids") or related.intersection(f["evidence_ids"])]
        issues = []
        if title.get("uncertainty") or title.get("blocking_reason"):
            issues.append("incomplete_source")
        if page.get("incomplete_regions"):
            issues.append("incomplete_regions")
        if flags:
            issues.append("source_findings")
        if len(refs) != 1 or any(ref not in rows for ref in refs):
            issues.append("ambiguous_rows")
        if len(found) != count["declared_quantity"] or not found:
            issues.append("count_mismatch")
        if any(len(usage[ref]) != 1 for ref in ids):
            issues.append("duplicate_evidence")
        if any(not evidence.get(ref, {}).get("bbox") for ref in refs + ids):
            issues.append("missing_evidence")
        if any(rows[ref].get("status") != "ok" for ref in refs if ref in rows):
            issues.append("unverified_row")
        if not all(title.get(k) for k in ("drawing_number", "revision", "sheet")):
            issues.append("incomplete_source")
        fields = rows[refs[0]]["fields"] if len(refs) == 1 and refs[0] in rows else None
        projection = None
        if fields:
            projection = valve_proposal(fields["tag"], fields)
            for key, target in (("drawing_number", "SourceDrawing"), ("revision", "SourceRevision"),
                                ("sheet", "SourceSheet")):
                if title.get(key):
                    projection["PL260_PID"][target] = title[key]
        missing = [key for key in required_properties()
                   if not projection or not str(projection["PL260_PID"].get(key, "")).strip()]
        # Mantener consultables las extracciones antiguas, pero no permitir su publicación.
        if page.get("contract"):
            if missing:
                issues.append("ids_missing")
            if projection:
                problem = apply_legend(projection, tag, page["tables"].get("legend", []))
                if problem:
                    issues.append(problem)
            if not all(s["symbol_proposed"] for s in found):
                issues.append("symbol_unverified")
            if projection and any(len(str(projection["PL260_PID"].get(k, ""))) > 255
                                  for k in required_properties()):
                issues.append("ids_length")
        result["groups"].append(dict(missing_properties=missing,
            tag=tag, declared_quantity=count["declared_quantity"], observed_labels=len(found),
            status="blocked" if issues else "needs_symbol_and_identity_review",
            reasons=issues, finding_ids=flags, row_evidence_ids=refs, sightings=found,
            candidate_tag=count.get("candidate_tag"), proposal=projection))
    result["unmapped_rows"] = sorted(set(rows) - used_rows)
    result["unmatched_tags"] = [dict(tag=k, sightings=sightings(k))
                                for k in page.get("occurrences", {}) if k not in matched_tags]
    result["coverage"] = {
        "source_rows": len(rows),
        "unmapped_rows": len(result["unmapped_rows"]),
        "unmatched_labels": sum(len(t["sightings"]) for t in result["unmatched_tags"]),
        "grouped_quantity": sum(g["declared_quantity"] for g in result["groups"]),
        "blocked_quantity": sum(g["declared_quantity"] for g in result["groups"]
                                if g["status"] == "blocked"),
        "pending_identity": sum(len(g["sightings"]) for g in result["groups"]
                                if g["status"] != "blocked"),
        "observed_labels": sum(map(len, page.get("occurrences", {}).values())),
    }
    return result


def document_preview(document):
    return {"document_id": document.get("id"), "pages": [
        preview(p["result"], source_sha256=document.get("sha256")) if p.get("result")
        else {"page_id": p["page_id"], "stage": p["status"]}
        for p in document["pages"]]}


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser(description="Previsualizar datos de GET /api/v1/documents/{id}")
    parser.add_argument("document", type=Path)
    args = parser.parse_args()
    print(json.dumps(document_preview(json.loads(args.document.read_text(encoding="utf-8-sig"))),
                     indent=2, ensure_ascii=True))
