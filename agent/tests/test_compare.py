"""Comparación de versiones sin red ni gasto. No llama a Claude."""
import copy

import pytest
from fastapi.testclient import TestClient

from app import compare, config, store
from app.main import app

MARKS = {"m1": (.10, .20), "m2": (.30, .20), "m3": (.50, .40), "m4": (.70, .60), "m5": (.20, .70)}


def mark(key, x, y):
    box = [x, y, round(x + .02, 4), round(y + .01, 4)]
    return dict(id=key, region="graphics", bbox=box, pdf_bbox=box, method="ocr")


def valve(key, tag, quantity="1", **fields):
    return dict(evidence_id=key, status="ok",
                fields=dict(ifc_class="IfcValve", tag=tag, quantity=quantity, service="AS", **fields))


def sheet(sha="a"*64, page=1):
    return dict(
        page=page, page_id=f"hoja{page}", source_sha256=sha, contract="PL260-IFC/1",
        title=dict(drawing_number="PL-001", revision="B", sheet="1 DE 1", description="DIAGRAMA DE TUBERÍA"),
        tables=dict(
            title=[dict(evidence_id="vineta", status="ok", fields=dict(drawing_number="PL-001", revision="B"))],
            revisions=[dict(evidence_id="revA", status="ok",
                            fields=dict(revision="A", description="EMITIDO PARA REVISIÓN")),
                       dict(evidence_id="revB", status="ok",
                            fields=dict(revision="B", description="EMITIDO PARA CONSTRUCCIÓN"))],
            valve_list=[valve("fila1", "BV-DN25-01", "2"), valve("fila2", "CV-DN25-01"),
                        valve("fila3", "DV-DN25-01"), valve("fila4", "PSV-01")],
            notes=[dict(evidence_id="nota1", status="ok",
                        fields=dict(number="1", text="ATMÓSFERA DEL ÁREA NO EXPLOSIVA.")),
                   dict(evidence_id="nota2", status="ok",
                        fields=dict(description="CSC: CERRADA ASEGURADA CON CANDADO"))],
            equipment_header=[dict(evidence_id="equipo", status="ok",
                                   fields=dict(tag="P-01", frecuencia="60 HZ"))]),
        occurrences={"BV-DN25-01": ["m1", "m2"], "CV-DN25-01": ["m3"], "DV-DN25-01": ["m4"],
                     "PSV-01": ["m5"]},
        evidence=[mark(key, *point) for key, point in MARKS.items()],
        findings=[dict(id="h1", rule="revision", reason="Última revisión y viñeta no coinciden.",
                       evidence_ids=["revB", "vineta"], origin="drawing",
                       requires_confirmation=True, resolution=None),
                  dict(id="h2", rule="unconfirmed_location", reason="Ubicación aproximada",
                       evidence_ids=["nota2"], origin="reading", requires_confirmation=False,
                       resolution="Opus lo leyó en la imagen.")])


def found(result):
    return {(c.section, c.kind, c.key) for c in result.changes}


def test_same_file_is_identical():
    result = compare.run([sheet()], [sheet()])
    assert result.status == "identical" and not result.changes and result.sections == {}
    assert [c.code for c in result.checks] == ["identical_file"]
    assert "idéntico" in result.observation


def test_reading_noise_and_replot_are_not_changes():
    new = sheet("b"*64)
    new["title"]["description"] = "Diagrama de tuberia"
    new["tables"]["valve_list"][0]["fields"].update(quantity="2.0", category="valve")
    new["tables"]["notes"][0]["fields"]["text"] = "ATMOSFERA  DEL AREA NO EXPLOSIVA"
    # Opus nombra distinto la celda y deja el rótulo dentro del valor.
    new["tables"]["equipment_header"][0]["fields"] = dict(tag="P-01", otros="FRECUENCIA: 60 HZ")
    new["evidence"] = [mark(key, x + .03, y - .02) for key, (x, y) in MARKS.items()]
    result = compare.run([sheet()], [new])
    assert result.status == "unchanged" and not result.changes
    assert result.totals == dict(added=0, removed=0, modified=0, uncertain=0)
    assert "Sin cambios firmes" in result.observation and "open_discrepancies" in {c.code for c in result.checks}


def test_changes_are_found_and_located():
    new = sheet("b"*64)
    new["title"]["revision"] = "C"
    new["tables"]["revisions"].append(dict(evidence_id="revC", status="ok", fields=dict(
        revision="C", description="SE AGREGA VÁLVULA DE RETORNO")))
    rows = new["tables"]["valve_list"]
    rows[0]["fields"]["quantity"] = "3"
    del rows[2]
    rows.append(valve("fila5", "BV-DN25-02", function="RETORNO"))
    new["tables"]["notes"][0]["fields"]["text"] = "ATMÓSFERA DEL ÁREA CLASIFICADA."
    new["occurrences"] = {"BV-DN25-01": ["m1", "m2", "m6"], "CV-DN25-01": ["m3"], "PSV-01": ["m5"],
                          "BV-DN25-02": ["m7"]}
    new["evidence"] = [mark(k, *p) for k, p in MARKS.items() if k != "m4"] + [
        mark("m6", .85, .15), mark("m7", .40, .85)]
    new["findings"] = [dict(id="h3", rule="tag_presence", reason="BV-DN25-02 aparece solo en el dibujo.",
                            evidence_ids=["m7"], origin="drawing", requires_confirmation=True,
                            resolution=None)]
    result = compare.run([sheet()], [new])
    assert result.status == "changed"
    assert found(result) == {
        ("title", "modified", "revision"), ("revisions", "added", "Revisión C"),
        ("valve_list", "modified", "BV-DN25-01"), ("valve_list", "removed", "DV-DN25-01"),
        ("valve_list", "added", "BV-DN25-02"), ("notes", "modified", "Nota 1"),
        ("drawing", "added", "BV-DN25-01"), ("drawing", "removed", "DV-DN25-01"),
        ("drawing", "added", "BV-DN25-02"), ("discrepancies", "added", "tag_presence"),
        ("discrepancies", "removed", "revision")}
    by = {(c.section, c.kind, c.key): c for c in result.changes}
    assert by["drawing", "added", "BV-DN25-01"].evidence_ids == ["m6"]
    assert by["drawing", "removed", "DV-DN25-01"].previous_evidence_ids == ["m4"]
    row = by["valve_list", "modified", "BV-DN25-01"]
    assert row.before == {"quantity": "2"} and row.after == {"quantity": "3"}
    assert row.evidence_ids == ["fila1"] and row.previous_evidence_ids == ["fila1"]
    assert all(c.origin == "drawing" for c in result.changes)
    assert result.totals == dict(added=5, removed=3, modified=3, uncertain=0)
    assert result.sections == {"title": "Viñeta", "revisions": "Revisiones", "valve_list": "Lista de válvulas",
                               "notes": "Notas", "drawing": "Dibujo", "discrepancies": "Discrepancias del plano"}
    text = result.observation
    for part in ("PL-001 · rev. B → C", "se agrega Revisión C (SE AGREGA VÁLVULA DE RETORNO)",
                 "BV-DN25-01 · Cantidad 2 → 3", "se elimina DV-DN25-01", "se agrega BV-DN25-02",
                 "nueva: BV-DN25-02 aparece solo en el dibujo.", "resuelta: Última revisión",
                 "1 discrepancia del plano por confirmar"):
        assert part in text, part
    assert len(text) <= compare.LIMIT and "revision_unchanged" not in {c.code for c in result.checks}


def test_doubtful_differences_are_not_asserted():
    new = sheet("b"*64)
    # El OCR confunde 0 con O. La fila y su etiqueta quedan en la misma posición.
    new["tables"]["valve_list"][1]["fields"]["tag"] = "CV-DN25-O1"
    new["occurrences"]["CV-DN25-O1"] = new["occurrences"].pop("CV-DN25-01")
    # Una lectura que Opus dejó con duda tampoco se afirma.
    new["tables"]["valve_list"][3]["fields"].update(quantity="4", uncertainty="ambiguous_value")
    result = compare.run([sheet()], [new])
    assert result.status == "uncertain" and result.totals["uncertain"] == 3
    assert {c.origin for c in result.changes} == {"reading"}
    assert ("drawing", "modified", "CV-DN25-O1") in found(result)
    assert "Por verificar en el plano, 3 diferencias" in result.observation
    assert "revision_unchanged" not in {c.code for c in result.checks}


def test_revision_checks():
    new = sheet("b"*64)
    new["tables"]["valve_list"][0]["fields"]["quantity"] = "5"
    assert "revision_unchanged" in {c.code for c in compare.run([sheet()], [new]).checks}
    new["title"]["revision"] = "A"
    result = compare.run([sheet()], [new])
    assert "revision_older" in {c.code for c in result.checks}
    assert "anterior a la revisión B" in result.observation
    new["title"]["drawing_number"] = "PL-002"
    assert "different_drawing" in {c.code for c in compare.run([sheet()], [new]).checks}


def test_sheets_added_removed_and_unread():
    result = compare.run([sheet(page=1), sheet(page=2)],
                         [sheet("b"*64, 1), dict(page=2), sheet("b"*64, 3)])
    assert found(result) == {("sheets", "added", None)} and result.changes[0].page == 3
    assert result.partial and {"unread_sheet", "partial_reading"} <= {c.code for c in result.checks}
    gone = compare.run([sheet(page=1), sheet(page=2)], [sheet("b"*64, 1)])
    assert [(c.kind, c.text) for c in gone.changes] == [("removed", "Hoja 2 eliminada")]
    assert "• Hojas: Hoja 2 eliminada" in gone.observation
    with pytest.raises(ValueError):
        compare.run([sheet(), sheet()], [sheet("b"*64)])


def test_without_reliable_positions_only_counts_are_compared():
    new = sheet("b"*64)
    scattered = dict(m1=(.9, .9), m2=(.1, .8), m3=(.2, .1), m4=(.45, .9), m5=(.8, .2), m6=(.6, .6))
    new["evidence"] = [mark(key, *point) for key, point in scattered.items()]
    new["occurrences"]["BV-DN25-01"] = ["m1", "m2", "m6"]
    change, = compare.run([sheet()], [new]).changes
    assert (change.section, change.kind, change.key) == ("drawing", "added", "BV-DN25-01")
    assert change.evidence_ids == ["m1", "m2", "m6"] and "1 etiqueta nueva" in change.text


@pytest.fixture
def api(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "DATA", tmp_path / "compare")
    monkeypatch.setattr(config, "API_KEY", "test")
    # La comparación no necesita la clave de Anthropic.
    monkeypatch.setattr(config, "CLAUDE_KEY", "")
    monkeypatch.setattr("app.worker.run", lambda stop: None)
    with TestClient(app, headers={"X-API-Key": "test"}) as client:
        yield client


def test_http_contract(api):
    new = sheet("b"*64)
    new["tables"]["valve_list"][0]["fields"]["quantity"] = "3"
    body = dict(previous=[sheet()], current=[new])
    response = api.post("/api/v1/compare", json=body)
    assert response.status_code == 200, response.text
    data = response.json()
    assert data["status"] == "changed" and data["current"]["source_sha256"] == "b"*64
    assert data["changes"][0]["text"] == "BV-DN25-01 · Cantidad 2 → 3" and data["scope"]
    assert "/api/v1/compare" in api.get("/openapi.json").json()["paths"]
    assert api.post("/api/v1/compare", json=body, headers={"X-API-Key": "otra"}).status_code == 401
    for bad, status in ((dict(previous=[sheet()]), 422), (body | dict(current_document_id="doc"), 422),
                        (body | dict(extra=1), 422), (body | dict(current=[]), 422),
                        (body | dict(current=[dict(tables={})]), 422),
                        (dict(previous=[sheet()], current_document_id="otro"), 404)):
        assert api.post("/api/v1/compare", json=bad).status_code == status, bad.keys()


def test_documents_still_in_memory(api):
    store.register("lote", [("antes", "a.pdf", "a"*64, 1), ("ahora", "b.pdf", "b"*64, 2)])
    new = sheet("b"*64)
    new["title"]["revision"] = "C"
    store.save(store.document_page("antes", 1)["page_id"], sheet())
    store.save(store.document_page("ahora", 1)["page_id"], copy.deepcopy(new))
    data = api.post("/api/v1/compare", json=dict(previous_document_id="antes",
                                                 current_document_id="ahora")).json()
    assert data["status"] == "changed" and data["previous"]["sheets"] == 1
    kinds = {(c["section"], c["kind"]) for c in data["changes"]}
    # La segunda hoja de la versión nueva aún no tiene lectura.
    assert kinds == {("title", "modified"), ("sheets", "added")} and data["partial"] is True
