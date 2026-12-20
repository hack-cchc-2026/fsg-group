import re

import pymupdf
import pytest
from dotenv import dotenv_values
from fastapi.testclient import TestClient

import generar_key
from app import config, store, vision
from app.main import app

AUTH = {"X-API-Key": "clave-prueba"}


@pytest.fixture
def client(tmp_path, monkeypatch):
    monkeypatch.setattr(config, "DATA", tmp_path / "api")
    monkeypatch.setattr(config, "CLAUDE_KEY", "fake")
    monkeypatch.setattr(config, "API_KEY", AUTH["X-API-Key"])
    monkeypatch.setattr("app.worker.run", lambda stop: None)
    with TestClient(app) as api:
        yield api


def test_only_v1_in_openapi_and_no_anonymous_operations(client):
    schema = client.get("/openapi.json").json()
    assert client.get("/docs").status_code == 200
    scheme = schema["components"]["securitySchemes"]["BackendApiKey"]
    assert scheme["in"] == "header" and scheme["name"] == "X-API-Key"
    assert {"/api/v1/chat", "/api/v1/ifc", "/api/v1/batches"} <= set(schema["paths"])
    for path, methods in schema["paths"].items():
        assert path.startswith("/api/v1/")
        for method, spec in methods.items():
            assert {"BackendApiKey": []} in spec["security"]
            target = re.sub(r"{[^}]+}", "id", path)
            for url in (target, target.removeprefix("/api/v1")):
                response = client.request(method, url)
                assert response.status_code == 401
                assert response.headers["WWW-Authenticate"] == "APIKey"


def test_key_must_be_unique_and_in_header(client, monkeypatch):
    url = "/api/v1/health"
    assert client.get(url, headers=AUTH).status_code == 200
    assert client.get("/health", headers=AUTH).json() == client.get(url, headers=AUTH).json()
    assert client.get(url, params=AUTH).status_code == 401
    assert client.get(url, headers={"X-API-Key": "otra"}).status_code == 401
    assert client.get(url, headers=list(AUTH.items()) * 2).status_code == 401
    assert client.post("/api/v1/chat", content="{", headers={"Content-Type": "application/json"}).status_code == 401
    monkeypatch.setattr(config, "API_KEY", "")
    assert client.get(url, headers=AUTH).status_code == 503
    assert client.get("/health").status_code == 503


@pytest.mark.parametrize("path", ["/batches", "/api/v1/batches"])
def test_receipt_links_are_versioned_and_work(client, path):
    with pymupdf.open() as doc:
        doc.new_page()
        pdf = doc.tobytes()
    response = client.post(path, files={"files": ("plano.pdf", pdf, "application/pdf")}, headers=AUTH)
    assert response.status_code == 202
    body = response.json()
    for key in ("status_url", "results_url", "events_url"):
        assert body[key].startswith("/api/v1/batches/")
    page = client.get(body["status_url"], headers=AUTH).json()["pages"][0]
    store.update(page["page_id"], "failed", "ocr", 100)
    assert "event: done" in client.get(body["events_url"], headers=AUTH).text
    links = client.get(body["results_url"], headers=AUTH).json()["document_urls"]
    assert links == ["/api/v1/documents/" + body["document_ids"][0]]
    assert client.get(links[0], headers=AUTH).status_code == 200


def test_key_creation_and_explicit_rotation(tmp_path):
    env = tmp_path / ".env"
    env.write_text("ANTHROPIC_API_KEY=prueba\nBACKEND_API_KEY=\nMAX_PAGES=42\n", encoding="utf-8")
    assert generar_key.generate(env)
    first = dotenv_values(env)["BACKEND_API_KEY"]
    assert re.fullmatch(r"[a-zA-Z0-9_-]{43}", first)
    assert not generar_key.generate(env)
    assert dotenv_values(env)["BACKEND_API_KEY"] == first
    assert generar_key.generate(env, rotate=True)
    values = dotenv_values(env)
    assert values.pop("BACKEND_API_KEY") != first
    assert values == {"ANTHROPIC_API_KEY": "prueba", "MAX_PAGES": "42"}


def test_pdf_coordinates_match_visible_page(client):
    store.register("lot", [("doc", "plano.pdf", "abc", 1)])
    key = store.document_page("doc", 1)["page_id"]
    geometry = dict(width=1000, height=500, scale=2, page_points=[500, 250], rotation=90,
                    inverse_deskew=[[1, -.1, 20], [.1, 1, -10]])
    bbox = [.2, .1, .4, .5]
    store.save(key, dict(geometry=geometry, evidence=[dict(id="e", bbox=bbox)],
                         findings=[dict(evidence_ids=["e"])]))
    result = client.get("/api/v1/documents/doc", headers=AUTH).json()["pages"][0]["result"]
    item, = result["evidence"]
    assert item["id"] == result["findings"][0]["evidence_ids"][0]
    assert item["bbox"] == bbox
    assert item["pdf_bbox"] == pytest.approx([.195, .12, .415, .56])
    assert vision.pdf_bbox([0, 0, 1, 1], geometry) == [0, 0, 1, 1]
