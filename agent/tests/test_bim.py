"""Pruebas locales sin paquetes externos ni acceso a Anthropic."""
import unittest
from pathlib import Path
from xml.etree import ElementTree

from app.bim import document_preview, preview, valve_proposal


def sample():
    tag = "BV-DN25-01"
    ids = [f"ev{i}" for i in range(9)]
    return {
        "title": {"drawing_number": "PL260-ER00-112-001", "revision": "1", "sheet": "1"},
        "page_id": "page", "page": 1, "document_type": "PID",
        "tables": {"valve_list": [{"fields": {"tag": tag, "service": "AS", "operation": "NA",
            "function": "ACCESO A INSTRUMENTOS", "line": "DN32-PPR-AS-01"},
            "status": "ok", "evidence_id": "row"}]},
        "counts": [{"tag": tag, "row_ids": ["row"], "declared_quantity": 9}],
        "occurrences": {tag: ids},
        "evidence": [{"id": k, "bbox": [.1, .02*i, .2, .02*i+.01], "raw_value": tag}
                     for i, k in enumerate(["row"] + ids)],
    }


class TestBim(unittest.TestCase):
    def test_repeated_tag(self):
        page = sample()
        row, = preview(page)["groups"]
        self.assertEqual(row["observed_labels"], 9)
        self.assertEqual(row["status"], "needs_symbol_and_identity_review")
        self.assertTrue(all(x["ifc_global_id"] is None for x in row["sightings"]))
        self.assertEqual(row["proposal"]["Pset_ValveTypeCommon"], {"ValveMechanism": "BALL"})
        self.assertEqual(row["proposal"]["PL260_PID"]["NominalSizeCode"], "DN25")
        self.assertEqual(row["proposal"]["PL260_PID"]["OperationCode"], "NA")
        self.assertEqual(row["proposal"]["proposed_type_predefined_type"], "NOTDEFINED")

    def test_unmatched_and_blocked(self):
        p = sample()
        p["occurrences"]["BV-DN25"] = [p["occurrences"]["BV-DN25-01"].pop()]
        p["findings"] = [{"id": "f", "evidence_ids": ["row"]}]
        report = preview(p)
        self.assertEqual(report["groups"][0]["status"], "blocked")
        self.assertEqual(report["groups"][0]["finding_ids"], ["f"])
        self.assertEqual(report["unmatched_tags"][0]["tag"], "BV-DN25")

    def test_duplicate_evidence(self):
        p = sample()
        p["occurrences"]["BV-DN25-01"][1] = "ev0"
        self.assertIn("duplicate_evidence", preview(p)["groups"][0]["reasons"])

    def test_other_profile_and_pending_page(self):
        p = sample()
        p["title"]["drawing_number"] = "X-ABC"
        report = document_preview({"pages": [{"result": p}, {"page_id": "b", "status": "running"}]})
        self.assertEqual([r["stage"] for r in report["pages"]], ["unsupported_profile", "running"])

    def test_mechanism_vs_operation(self):
        for tag, key, value in [("DV-DN25-04", "ValveMechanism", "OTHER"),
                                ("NV-1/4-01", "ValveMechanism", "NEEDLE"),
                                ("SOV-1/2-01", "ValveOperation", "SOLENOID"),
                                ("FV-DN25-01", "ValveOperation", "FLOAT")]:
            self.assertEqual(valve_proposal(tag, {})["Pset_ValveTypeCommon"][key], value)
        self.assertEqual(valve_proposal("CV-DN25-01", {"function": "ANTIRRETORNO"})
                         ["proposed_type_predefined_type"], "CHECK")
        self.assertEqual(valve_proposal("PRV-01", {})["proposed_type_predefined_type"], "NOTDEFINED")

    def test_ids_fields_present_in_example(self):
        xml = ElementTree.parse(Path(__file__).resolve().parents[1] / "bim" / "valvulas.ids")
        props = {e.text for e in xml.findall(".//{*}baseName/{*}simpleValue")}
        self.assertEqual(len(props), 6)
        self.assertTrue(props.issubset(preview(sample())["groups"][0]["proposal"]["PL260_PID"]))
