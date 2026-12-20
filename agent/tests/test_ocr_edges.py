import numpy as np
import pytest

from app import vision

IMAGE = np.zeros((1000, 1000, 3), dtype=np.uint8)
FULL = [0, 0, 1, 1]
LEFT = [0, 0, .5, 1]


def text(value, box, confidence=.9):
    return dict(raw_value=value, bbox=box, confidence=confidence, method="ocr")


def recover(monkeypatch, inputs, extra=()):
    calls = []
    rows = []
    for item, tile in inputs:
        vision._add_reading(rows, item, tile, IMAGE.shape)

    def read(image, box, rotate=False):
        calls.append((box, rotate))
        return extra

    monkeypatch.setattr(vision, "read", read)
    result = vision._recover_edges(IMAGE, rows, lambda *args: None)
    assert all("_edge" not in r for r in result)
    return result, calls


def test_complete_duplicate_wins_without_reading_again(monkeypatch):
    fragment = text("DV-DN", [.42,.2,.498,.23], .999)
    complete = text("DV-DN32-01", [.42,.2,.61,.23])
    rows, calls = recover(monkeypatch, [(fragment, LEFT), (complete, FULL)])
    assert calls == []
    assert len(rows) == 1 and rows[0]["raw_value"] == complete["raw_value"]
    assert rows[0]["edge_fragments"] == [fragment]


def test_two_halves_require_a_real_reading(monkeypatch):
    inputs = [(text("PLANTA LOSA DE", [.21,.2,.499,.23]), LEFT),
              (text("LOSA DE EQUIPOS", [.33,.2,.66,.23]), [.33,0,1,1])]
    rows, _ = recover(monkeypatch, inputs)
    assert len(rows) == 2 and all(r["tile_edge"] for r in rows)
    complete = text("PLANTA LOSA DE EQUIPOS", [.21,.2,.66,.23])
    rows, calls = recover(monkeypatch, inputs, [complete])
    assert len(calls) == 1
    assert len(rows) == 1 and rows[0]["bbox"] == complete["bbox"]
    assert len(rows[0]["edge_fragments"]) == 2


def test_vertical_crop_and_other_row(monkeypatch):
    inputs = [(text("BV-DN2", [.4,.4,.43,.5]), [0,0,1,.5])]
    other = text("BV-DN25-02", [.46,.4,.49,.6])
    correct = text("BV-DN25-01", [.4,.4,.43,.6])
    rows, calls = recover(monkeypatch, inputs, [other, correct])
    assert calls[0][1] is True
    assert [r["raw_value"] for r in rows] == ["BV-DN25-01"]


def test_no_replacement_with_conflicting_alternatives(monkeypatch):
    inputs = [(text("BV-DN", [.42,.2,.499,.23]), LEFT)]
    alternatives = [text(code,[.42,.2,.61,.23]) for code in ("BV-DN25-01","BV-DN25-02")]
    rows, _ = recover(monkeypatch, inputs, alternatives)
    assert rows[0]["raw_value"] == "BV-DN" and rows[0]["tile_edge"]


@pytest.mark.parametrize("value", ["9","19"])
def test_never_complete_a_number_by_prefix(monkeypatch, value):
    rows, calls = recover(monkeypatch, [(text(value,[.45,.4,.499,.43]),LEFT),
                                        (text(value+"0",[.45,.4,.6,.43]),FULL)])
    assert len(rows) == 2 and not calls


def test_interior_observation_and_physical_page_limit(monkeypatch):
    rows, calls = recover(monkeypatch, [(text("LIMITE", [.88,.4,1,.45]),FULL),
                                        (text("PLACA", [.4,.5,.5,.54], .99),LEFT),
                                        (text("PLACA", [.4,.5,.5,.54], .93),FULL)])
    assert not calls
    assert all("tile_edge" not in r for r in rows)
    assert rows[-1]["confidence"] == .93


def test_batch_restores_both_axes_and_ignores_white_gaps(monkeypatch):
    windows = [([.1,.2,.7,.3], False), ([.6,.1,.7,.5], True)]

    def read(sheet, box):
        assert box == FULL and sheet.shape[:2] == (736,600)
        # Primer recorte de 600x100 en y=24. Segundo, girado a 400x100, en y=148.
        for value, x, y, r, b in [("A", 50, 40, 120, 70), ("ruido", 30, 130, 40, 137),
                                  ("B", 40, 170, 120, 205)]:
            yield text(value, [x/600, y/736, r/600, b/736])

    monkeypatch.setattr(vision, "read", read)
    (first, a), (second, b) = vision._read_strips(IMAGE, windows)
    assert a == windows[0][0] and b == windows[1][0]
    assert first["bbox"] == pytest.approx([.15,.216,.22,.246])
    assert second["bbox"] == pytest.approx([.622,.38,.657,.46])
    assert second["method"] == "ocr_90"

