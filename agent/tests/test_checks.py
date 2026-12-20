from app import config, store
from app.checks import classify, review, tag_key, validate


def row(key, **fields):
    return dict(evidence_id=key, fields=fields)


def proof(key, region, method="ocr+claude", **fields):
    return dict(id=key, region=region, method=method, fields=fields, bbox=[0, 0, 1, 1])


def finding(key, rule, *refs):
    return dict(id=key, rule=rule, reason=rule, evidence_ids=list(refs))


def page():
    return dict(
        evidence=[proof("row", "valve_list"), proof("tag", "graphics"),
                  proof("guess", "graphics", "claude_estimate"),
                  proof("short", "valve_list"), proof("seen", "graphics"),
                  proof("note", "notes", "claude_estimate"),
                  proof("blur", "notes", "claude_estimate", uncertainty="illegible"),
                  proof("valve", "valve_list", "claude_estimate"),
                  proof("mention", "ocr_candidate", "ocr_90"), proof("extra", "ocr_candidate", "ocr")],
        counts=[dict(tag="DV-DN32-01", declared_quantity=3, detected_tags=3, row_ids=[]),
                dict(tag="BV-DN25-01", declared_quantity=9, detected_tags=1, row_ids=["short"])],
        candidates=[dict(evidence_id="mention", tag="DV-DN32-01"),
                    dict(evidence_id="extra", tag="BV-DN25-01")],
        findings=[finding("a", "tag_difference", "row", "tag"),
                  finding("b", "tag_difference", "row", "guess"),
                  finding("c", "tag_presence", "tag"),
                  finding("d", "tag_presence", "row"),
                  finding("e", "tag_count", "short", "seen"),
                  finding("f", "unconfirmed_location", "note"),
                  finding("g", "unconfirmed_location", "blur"),
                  finding("h", "unconfirmed_location", "valve"),
                  finding("i", "ocr_without_symbol", "mention"),
                  finding("j", "ocr_without_symbol", "extra"),
                  finding("k", "reading_uncertain", "row")])


def test_drawing_discrepancies_are_separated_from_reading_issues():
    result = page()
    classify(result)
    kinds = {f["id"]: (f["origin"], f["requires_confirmation"]) for f in result["findings"]}
    assert kinds == {
        "a": ("drawing", True),    # Lista y dibujo difieren con ambas lecturas ancladas en OCR.
        "b": ("reading", True),    # Una de las lecturas no tiene respaldo OCR.
        "c": ("drawing", True),    # Etiqueta dibujada que no está en la lista.
        "d": ("reading", True),    # No se ubicó en el dibujo. Puede ser una omisión de lectura.
        "e": ("reading", True),    # Se observaron menos etiquetas que las declaradas.
        "f": ("reading", False),   # El OCR omitió la nota y Opus la leyó sin dudas.
        "g": ("reading", True),    # Opus declaró la lectura ilegible.
        "h": ("reading", True),    # Una fila de válvulas siempre se revisa.
        "i": ("reading", False),   # Mención de un código que ya concilia con la lista.
        "j": ("reading", True),    # El código no concilia. Puede ser la válvula que falta.
        "k": ("reading", True)}
    assert "3 de 3" in result["findings"][8]["resolution"]


def test_resolved_readings_do_not_wait_for_review(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "DATA", tmp_path)
    store.initialize()
    store.register("batch", [("pdf", "demo.pdf", "hash", 1)])
    key = store.snapshot("batch")["pages"][0]["page_id"]
    result = page()
    store.save(key, result)
    assert store.snapshot("batch")["pending_reviews"] == 11
    classify(result)
    store.save(key, result)
    assert store.snapshot("batch")["pending_reviews"] == 9


def test_review_lists_discrepancies_and_opus_repairs():
    result = page()
    result["evidence"] += [
        dict(id="fixed", region="revisions", method="ocr+claude", raw_value="A | REVISIÓN INTERNA | W.O.",
             fields=dict(observation="La imagen muestra W.O. con letra O."),
             ocr_sources=[dict(raw_value="A"), dict(raw_value="REVISIONINTERNA"), dict(raw_value="W.0.")]),
        dict(id="accents", region="notes", method="ocr+claude", raw_value="1. ATMÓSFERA DEL ÁREA",
             fields={}, ocr_sources=[dict(raw_value="1.ATMOSFERADELAREA")])]
    summary = review(result)
    assert summary["pending"] == 9
    assert [f["id"] for f in summary["discrepancies"]] == ["a", "c"]
    assert [f["id"] for f in summary["resolved_by_opus"]] == ["f", "i"]
    assert len(summary["readings_to_review"]) == 7
    repairs = {r["evidence_id"]: r for r in summary["repairs"]}
    # Solo reponer tildes y espacios no cuenta como reparación.
    assert set(repairs) == {"guess", "note", "blur", "valve", "fixed"}
    assert repairs["fixed"]["kind"] == "corrected" and repairs["fixed"]["changed"] == ["W.O."]
    assert repairs["fixed"]["ocr"][-1] == "W.0." and "letra O" in repairs["fixed"]["note"]
    assert repairs["note"]["kind"] == "omitted_by_ocr" and not repairs["note"]["requires_confirmation"]
    assert repairs["blur"]["requires_confirmation"] and repairs["valve"]["requires_confirmation"]


def test_reconciliation():
    result = dict(document_type="PID", title=dict(drawing_number="D", sheet="1",
                  revision="1", description="Diagrama"), geometry={"layout_uncertain": False},
                  findings=[], counts=[], tables={
                      "revisions": [row("r", revision="1")], "line_list": [row("l")],
                      "valve_list": [row("a", tag="FV-DN25-001", quantity="1"),
                                     row("b", tag="BV-DN32-01", quantity="1"),
                                     row("c", tag="BV-DN25-01", quantity="9")]},
                  occurrences={"FV-DN25-01": ["f"], "BV-DN32-002": ["g"],
                               "BV-DN25": ["drain"], "BV-DN25-01": list("123456789")})
    validate(result, "D_1-1.pdf")
    assert sorted(f["rule"] for f in result["findings"]) == [
        "tag_difference", "tag_difference", "tag_presence"]
    assert result["counts"][2]["detected_tags"] == 9
    assert result["counts"][2]["detected_symbols"] is None
    assert tag_key("PSV\n01") == "PSV-01"
    assert tag_key("FV-DN25-001") != tag_key("FV-DN25-01")
