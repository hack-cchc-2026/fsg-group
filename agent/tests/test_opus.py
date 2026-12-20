import json
from types import SimpleNamespace
from unittest.mock import Mock
from io import BytesIO
from zipfile import ZipFile

import numpy as np
import pymupdf
import pytest
from fastapi import HTTPException
from app import bim, config, pipeline, publication, store
from app.claude import Reader, Row
from app.contracts import schema_for, adapt


def test_visual_request():
    reader = Reader.__new__(Reader)
    reader.client = Mock()
    reader.usage = {}
    reader.client.messages.create.return_value = SimpleNamespace(
        content=[SimpleNamespace(type="text", text='{"rows":[]}')],
        usage=SimpleNamespace(input_tokens=8, output_tokens=4), stop_reason="end_turn")
    reader.extract(np.zeros((200, 200, 3), dtype=np.uint8), [0,0,1,1], "Tabla",
                   [dict(raw_value="19", bbox=[.1,.2,.3,.4], confidence=.92)], stage="valves")
    args = reader.client.messages.create.call_args.kwargs
    assert args["model"] == "claude-opus-5-5" and "tools" not in args
    image, text = args["messages"][0]["content"]
    assert image["type"] == "image"
    assert json.loads(text["text"].splitlines()[-1]) == [[0,"19",.2,.3,.92]]
    assert not hasattr(reader, "verify")


def test_material_review_survives_conversion():
    item = dict(block="steel", cells=[dict(name="quantity",value="5")], sources=[],
                raw_value="P1 5", bbox=[0,0,1,1], uncertainty="illegible",
                observation="Confirmar largo", blocking_reason=None)
    row = adapt(schema_for("side_1").model_validate({"rows":[item]}).rows[0])
    assert row.fields["uncertainty"] == "illegible" and row.fields["quantity"] == "5"


def test_doubt_keeps_row_out_of_ifc_and_in_bcf(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "DATA", tmp_path)
    store.initialize()
    store.register("batch", [("pdf", "demo.pdf", "hash", 1)])
    key = store.snapshot("batch")["pages"][0]["page_id"]
    path = tmp_path / "demo.pdf"
    with pymupdf.open() as doc:
        doc.new_page()
        doc.save(path)
    monkeypatch.setattr(pipeline.vision, "prepare", lambda page: (
        np.zeros((600,800,3), dtype=np.uint8),
        dict(split=[.76,.86], side_grid=[], layout_uncertain=False)))
    monkeypatch.setattr(pipeline.vision, "ocr_page", lambda *_: [
        dict(raw_value="19", bbox=[.80,.30,.84,.31], confidence=.98, method="ocr")])

    class FakeOpus:
        usage = {}

        def extract(self, image, box, prompt, local, *, stage):
            def row(block, fields, refs=None):
                return Row(block=block, fields=fields, sources=refs or [], raw_value="BV-DN25-01",
                           bbox=(.1,.1,.2,.2))
            if stage == "title":
                return [row("title", dict(drawing_number="PL260-ER00-112-001", revision="1", sheet="1",
                                          description="DIAGRAMA"))]
            if stage == "valves":
                return [row("valve_list", dict(tag="BV-DN25-01", uncertainty="ambiguous_value",
                                                observation="Revisar cantidad"), [0])]
            if stage == "graphics":
                return [row("tags", dict(tag="BV-DN25-01", symbol="visible"))]
            return []

    monkeypatch.setattr(pipeline,"Reader",FakeOpus)
    result = pipeline.process(path, path.name, key, 1, lambda *_: None)
    store.save(key,result)
    report = bim.preview(result)
    ref, = report["unmapped_rows"]
    assert any(f["rule"]=="reading_uncertain" and ref in f["evidence_ids"] for f in result["findings"])
    assert next(e for e in result["evidence"] if e["id"]==ref)["ocr_sources"][0]["raw_value"]=="19"
    assert result["review"]["pending"] == len(result["review"]["readings_to_review"]) > 0
    body = publication.Conversion(document_id="pdf", confirmations=[dict(
        evidence_id=ref, asset_id="V-1", reviewer="QA", confirm_symbol_and_identity=True)])
    with pytest.raises(HTTPException) as error:
        publication.convert(body)
    assert error.value.status_code == 422 and error.value.detail[0]["evidence_id"] == ref
    with ZipFile(BytesIO(publication.issues("pdf").body)) as archive:
        assert any(b"Revisar cantidad" in archive.read(n) for n in archive.namelist() if n.endswith(".bcf"))

