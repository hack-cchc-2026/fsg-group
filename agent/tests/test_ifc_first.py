import json
import os
import re
import threading
import time
from io import BytesIO
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock
from xml.etree import ElementTree as ET
from zipfile import ZipFile

import cv2
import numpy as np
import pytest
from pydantic import ValidationError
from fastapi.testclient import TestClient

from app import bim, config, exchange, store, worker
from app.claude import Reader
from app.contracts import schema_for
from app.main import app
from test_bim import sample


def valve():
    return dict(block="valve_list", ifc_class="IfcValve", sources=[1], raw_value="BV-DN25-01",
                bbox=[.1, .2, .7, .3], quantity=9, tag="BV-DN25-01", operation="NA",
                service="AS", line=None, function="ACCESO A INSTRUMENTOS",
                observation=None, uncertainty=None, blocking_reason=None)


def test_contract_accepts_only_one_string_layer():
    contract = schema_for("valves")
    expected = contract.model_validate({"rows": [valve()]})
    encoded = json.dumps([valve()])
    assert contract.model_validate({"rows": encoded}) == expected
    for bad in ("{}", "{", json.dumps(encoded), [dict(valve(), quantity="9")],
                [dict(valve(), block="tags")], [dict(valve(), global_id="fake")]):
        with pytest.raises(ValidationError):
            contract.model_validate({"rows": bad})


@pytest.mark.parametrize("stage", ["title", "valves", "graphics", "legend", "notes"])
def test_closed_schema(stage):
    schema = schema_for(stage).model_json_schema()
    for obj in [schema, *schema["$defs"].values()]:
        assert obj["additionalProperties"] is False
        assert set(obj["required"]) == set(obj["properties"])


def test_invalid_region_retries_only_once():
    reader = Reader.__new__(Reader)
    reader.usage = {}
    reader.client = Mock()
    reply = SimpleNamespace(content=[SimpleNamespace(type="text", text='{"rows":"bad"}')],
                            usage=SimpleNamespace(input_tokens=3, output_tokens=1), stop_reason="end_turn")
    reader.client.messages.create.return_value = reply
    with pytest.raises(ValueError, match="valves"):
        reader.extract(np.zeros((20, 20, 3), np.uint8), [0, 0, 1, 1], "valve_list", [], stage="valves")
    assert reader.client.messages.create.call_count == 2
    assert reader.client.messages.create.call_args.kwargs["output_config"]["format"]["type"] == "json_schema"


def fixture_page(key):
    p = sample()
    p.update(page_id=key, contract="PL260-IFC/1", findings=[], candidates=[])
    p["tables"]["legend"] = [dict(evidence_id="legend", fields=dict(code="BV", category="valve",
        description="Válvula de bola", mechanism="BALL", actuation="UNKNOWN", predefined_type="NOTDEFINED"))]
    p["evidence"].append(dict(id="legend", bbox=[.3,.4,.6,.5], region="legend"))
    for e in p["evidence"]:
        if e["id"].startswith("ev"):
            e.update(region="graphics", symbol="visible")
        elif e["id"] == "row":
            e.update(region="valve_list")
        p["candidates"].append(dict(evidence_id=e["id"], status="extracted"))
    return p


def test_profile_blocks_missing_or_conflicting_data():
    page = fixture_page("p")
    del page["tables"]["valve_list"][0]["fields"]["operation"]
    page["tables"]["legend"][0]["fields"]["mechanism"] = "NEEDLE"
    bim.prepare_candidates(page)
    group, = bim.preview(page)["groups"]
    assert group["status"] == "blocked"
    assert "legend_conflict" in group["reasons"]
    assert group["missing_properties"] == ["OperationCode"]
    assert any(f["rule"] == "ids_missing" for f in page["findings"])


@pytest.fixture
def publication(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "DATA", tmp_path)
    monkeypatch.setattr(config, "CLAUDE_KEY", "")
    monkeypatch.setattr(config, "API_KEY", "test")
    with TestClient(app, headers={"X-API-Key": "test"}) as api:
        store.register("b", [("doc", "sample.pdf", "abcdef", 1)])
        key = store.snapshot("b")["pages"][0]["page_id"]
        page = fixture_page(key)
        page["findings"].append(dict(id="issue", rule="ocr_without_symbol", reason="Revisar <nota>",
                                     evidence_ids=["legend"], status="uncertain_reading"))
        page["geometry"] = dict(vector=1)
        bim.prepare_candidates(page)
        store.save(key, page)
        (tmp_path / (key+".jpg")).write_bytes(cv2.imencode(".jpg", np.zeros((100, 100, 3), np.uint8))[1].tobytes())
        yield api, "/api/v1/pages/" + key


def confirmation(i):
    return dict(evidence_id=f"ev{i}", reviewer="QA sintético", asset_id=f"V-{i}",
                confirm_symbol_and_identity=True)


def external():
    """Extracción que llega desde otro sistema, con una discrepancia del plano y una reparación."""
    page = dict(fixture_page("externa"), source_sha256="abcdef")
    page["tables"]["valve_list"].append(dict(evidence_id="row2", status="ok", fields=dict(
        tag="BV-DN32-01", service="AS", operation="NA", function="CORTE", line="DN32-PPR-AS-01")))
    page["counts"].append(dict(tag="BV-DN32-01", row_ids=["row2"], declared_quantity=1))
    page["occurrences"]["BV-DN32-01"] = ["other"]
    page["evidence"] += [
        dict(id="row2", bbox=[.5, .5, .6, .6], raw_value="BV-DN32-01", region="valve_list", method="ocr"),
        dict(id="other", bbox=[.7, .7, .8, .8], raw_value="BV-DN32-002", region="graphics",
             method="ocr", symbol="visible"),
        dict(id="nota", bbox=[.2, .8, .4, .9], raw_value="3. TANQUE", region="notes",
             method="claude_estimate", fields=dict(observation="Nota omitida por el OCR."), ocr_sources=[])]
    page["findings"].append(dict(id="plano", rule="tag_difference", reason="Lista y dibujo difieren",
                                 evidence_ids=["row2", "other"], status="uncertain_reading"))
    return page


def test_conversion_and_exports(publication):
    api, page = publication
    reply = api.post("/api/v1/ifc", json=dict(document_id="doc", confirmations=[confirmation(0), confirmation(1)]))
    assert reply.status_code == 200, reply.text
    data = reply.json()
    model = data["ifc"]
    ids = [v["global_id"] for v in data["valves"]]
    assert len(set(ids)) == 2
    assert model.count("=IFCVALVE(") == 2
    assert model.count("=IFCVALVETYPE(") == 1
    assert all(re.fullmatch(r"[0-3][A-Za-z0-9_$]{21}", k) and k in model for k in ids)
    assert "IFC4X3_ADD2" in model and model.endswith("END-ISO-10303-21;\n")
    assert data["drawing_number"] == "PL260-ER00-112-001" and data["source_sha256"] == "abcdef"
    # La conversión no deja nada registrado en el servicio.
    again = api.post("/api/v1/ifc", json=dict(document_id="doc", confirmations=[confirmation(0)]))
    assert again.status_code == 200 and again.json()["valves"][0]["global_id"] == ids[0]
    report = api.get("/api/v1/documents/doc/bim-preview").json()["pages"][0]
    assert all(s["ifc_global_id"] is None for s in report["groups"][0]["sightings"])
    bcf = api.get("/api/v1/documents/doc/issues.bcfzip")
    assert bcf.status_code == 200
    with ZipFile(BytesIO(bcf.content)) as z:
        assert ET.fromstring(z.read("bcf.version")).get("VersionId") == "2.1"
        markup, = [f for f in z.namelist() if f.endswith("markup.bcf")]
        topic = ET.fromstring(z.read(markup))
        assert "Revisar <nota>" in topic.findtext("Topic/Description")
        assert z.read(markup.replace("markup.bcf", topic.findtext("Viewpoints/Snapshot"))).startswith(b"\x89PNG")
    if os.getenv("PLANOS_REPORT_DIR"):
        folder = Path(os.environ["PLANOS_REPORT_DIR"])
        (folder / "ejemplo-sintetico.ifc").write_text(model, "ascii")
        (folder / "ejemplo-sintetico.bcfzip").write_bytes(bcf.content)
    if os.getenv("VALIDAR_IFC") == "1":
        import ifcopenshell
        import ifcopenshell.validate
        from ifctester import ids as requirements
        file = ifcopenshell.file.from_string(model)
        logger = ifcopenshell.validate.json_logger()
        ifcopenshell.validate.validate(file, logger, express_rules=True)
        assert not logger.statements, logger.statements[:3]
        assert len(file.by_type("IfcValve")) == 2
        spec = requirements.open(str(config.ROOT / "bim" / "valvulas.ids"), validate=True)
        spec.validate(file)
        assert all(s.status for s in spec.specifications)


def test_conversion_accepts_extracted_data_and_reports_discrepancies(publication):
    api, _ = publication
    reply = api.post("/api/v1/ifc", json=dict(extraction=external(), confirmations=[confirmation(0), confirmation(1)]))
    assert reply.status_code == 200, reply.text
    data = reply.json()
    assert [v["asset_id"] for v in data["valves"]] == ["V-0", "V-1"]
    assert data["ifc"].count("=IFCVALVE(") == 2 and "BV-DN32" not in data["ifc"]
    # La válvula cuya lista contradice al dibujo queda fuera y se informa por qué.
    left, = data["not_exported"]
    assert left["tag"] == "BV-DN32-01" and left["finding_ids"] == ["plano"]
    found, = data["discrepancies"]
    assert found["id"] == "plano" and found["origin"] == "drawing" and found["requires_confirmation"]
    fixed, = data["repairs"]
    assert fixed["evidence_id"] == "nota" and fixed["kind"] == "omitted_by_ocr"
    blocked = api.post("/api/v1/ifc", json=dict(extraction=external(), confirmations=[
        dict(confirmation(0), evidence_id="other", asset_id="V-9")]))
    assert blocked.status_code == 422 and "source_findings" in blocked.json()["detail"][0]["problem"]


def test_conversion_rejects_unconfirmed_or_unknown_data(publication):
    api, _ = publication
    extraction = dict(fixture_page("externa"), source_sha256="abcdef")
    bad = [confirmation(0), dict(confirmation(1), asset_id="v-0"), dict(confirmation(2), evidence_id="row"),
           dict(confirmation(3), confirm_symbol_and_identity=False)]
    reply = api.post("/api/v1/ifc", json=dict(extraction=extraction, confirmations=bad))
    assert reply.status_code == 422
    assert [p["evidence_id"] for p in reply.json()["detail"]] == ["ev1", "row", "ev3"]
    for body in (dict(confirmations=[confirmation(0)]), dict(extraction=extraction), dict(document_id="doc"),
                 dict(document_id="doc", extraction=extraction, confirmations=[confirmation(0)]),
                 dict(extraction=dict(extraction, tables={"valve_list": [{}]}), confirmations=[confirmation(0)]),
                 dict(extraction=dict(fixture_page("x")), confirmations=[confirmation(0)])):
        assert api.post("/api/v1/ifc", json=body).status_code == 422
    assert api.post("/api/v1/ifc", json=dict(document_id="otro", confirmations=[confirmation(0)])).status_code == 404
    other = dict(extraction, title=dict(extraction["title"], drawing_number="X-1"))
    for unsupported in (other, {"tables": []}):
        reply = api.post("/api/v1/ifc", json=dict(extraction=unsupported, confirmations=[confirmation(0)]))
        assert reply.status_code == 409


def test_results_live_in_memory_until_deleted(publication, tmp_path):
    api, page = publication
    key = page.rsplit("/", 1)[1]
    state = api.get("/api/v1/batches/b").json()
    assert state["status"] == "completed" and state["pending_reviews"] == 1
    assert api.get("/api/v1/batches/b/results").json()["document_urls"] == ["/api/v1/documents/doc"]
    stream = api.get("/api/v1/batches/b/events").text
    assert stream.count("event: page") == 2 and "event: done" in stream
    document = api.get("/api/v1/documents/doc").json()
    assert document["sha256"] == "abcdef" and document["pages"][0]["result"]["page_id"] == key
    assert [f["id"] for f in api.get("/api/v1/documents/doc/findings").json()] == ["issue"]
    assert api.get("/api/v1/evidence/ev0").headers["content-type"] == "image/jpeg"
    assert api.get(page + "/image").status_code == 200
    assert api.post(page + "/retry").status_code == 503
    for gone in ("/", page + "/approvals", page + "/model.ifc", "/findings/issue/decision"):
        assert api.post(gone, json={}).status_code in (404, 405)
    assert not list(tmp_path.glob("*.db"))
    assert api.delete("/api/v1/batches/b").status_code == 204
    assert not (tmp_path / (key + ".jpg")).exists()
    for url in ("/api/v1/batches/b", "/api/v1/documents/doc", "/api/v1/evidence/ev0", page + "/image"):
        assert api.get(url).status_code == 404
    assert api.delete("/api/v1/batches/b").status_code == 404


def test_worker_processes_the_queue_without_a_database(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "DATA", tmp_path)
    monkeypatch.setattr(config, "CLAUDE_KEY", "clave-de-prueba")
    store.initialize()
    store.register("lote", [("bien", "a.pdf", "h1", 1), ("mal", "b.pdf", "h2", 1)])

    def fake(path, name, page, number, progress):
        progress("ocr", 40)
        if name == "b.pdf":
            raise ValueError("fallo simulado")
        return dict(findings=[], evidence=[], title={}, geometry=dict(vector=1), tables={})

    monkeypatch.setattr(worker, "process", fake)
    stop = threading.Event()
    thread = threading.Thread(target=worker.run, args=(stop,), daemon=True)
    thread.start()
    try:
        for _ in range(200):
            if store.snapshot("lote")["status"] == "partial":
                break
            time.sleep(.05)
        state = store.snapshot("lote")
        assert state["status"] == "partial" and (state["completed"], state["failed"]) == (1, 1)
        bad = next(p for p in state["pages"] if p["status"] == "failed")
        good = next(p for p in state["pages"] if p["status"] == "completed")
        assert bad["stage"] == "ocr" and bad["attempts"] == 1 and bad["error"]
        assert store.requeue(good["page_id"]) is False and store.requeue("nada") is None
        assert store.remove("lote") is True and store.remove("lote") is None
    finally:
        stop.set()
        thread.join(2)


def test_guid_and_step_escaping():
    assert exchange.global_id("valve") == exchange.global_id("valve")
    assert exchange.quoted("a'b") == "'a''b'"
    assert exchange.quoted("línea\n").startswith("'\\X2\\")
