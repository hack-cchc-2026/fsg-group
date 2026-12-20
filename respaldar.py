"""Respalda un lote terminado del agente local usando exclusivamente GET."""
import io
import json
import re
import sys
import zipfile
from pathlib import Path
from urllib.request import Request, build_opener, ProxyHandler, HTTPRedirectHandler
from dotenv import dotenv_values

ROOT = Path(__file__).resolve().parent
DATA = ROOT / "back" / "data"


class LocalOnly(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def backup(batch):
    if not re.fullmatch(r"[0-9a-f]{32}", batch):
        raise ValueError("Identificador de lote inválido")
    key = dotenv_values(ROOT / "agent" / ".env")["BACKEND_API_KEY"]
    client = build_opener(ProxyHandler({}), LocalOnly())

    def get(path):
        req = Request("http://127.0.0.1:8020/api/v1" + path, headers={"X-API-Key": key})
        with client.open(req, timeout=45) as result:
            return result.read()

    progress = get("/batches/" + batch)
    status = json.loads(progress)
    if status["batch_id"] != batch or status["status"] not in ("completed", "partial"):
        raise ValueError("El lote aún no tiene un resultado final")
    doc_id, = {row["document_id"] for row in status["pages"]}
    if not re.fullmatch(r"[0-9a-f]{32}", doc_id):
        raise ValueError("Documento inválido")
    path = "/documents/" + doc_id
    document = get(path)
    preview = get(path + "/bim-preview")
    bcf = get(path + "/issues.bcfzip")
    doc = json.loads(document)
    if doc["id"] != doc_id or doc["batch_id"] != batch or json.loads(preview)["document_id"] != doc_id:
        raise ValueError("Las respuestas no corresponden al lote")
    with zipfile.ZipFile(io.BytesIO(bcf)) as z:
        if z.testzip() is not None or "bcf.version" not in z.namelist():
            raise ValueError("Archivo BCF incompleto")
    folder = DATA / "recuperacion" / batch
    folder.mkdir(exist_ok=True, parents=True)
    for name, content in (("estado.json",progress), ("documento.json",document),
                          ("bim.json",preview), ("hallazgos.bcfzip",bcf)):
        (folder / name).write_bytes(content)
        if (folder / name).read_bytes() != content:
            raise OSError("No se pudo verificar el respaldo")
    (folder / "listo.txt").write_text(doc_id, encoding="ascii")
    print("RESPALDO VERIFICADO", folder)
    print("Hojas", len(doc["pages"]), "· Pendientes", status["pending_reviews"], "· Bytes BCF", len(bcf))


if __name__ == "__main__":
    try:
        if len(sys.argv) == 2:
            batch = sys.argv[1]
        else:
            log = (DATA / "agent.log").read_text(encoding="utf-8", errors="replace")
            batch = re.findall(r"GET /api/v1/batches/([0-9a-f]{32}) ", log)[-1]
        backup(batch)
    except Exception as exc:
        print("No se verificó el respaldo. Mantén el servidor abierto.", type(exc).__name__, str(exc))
        raise SystemExit(1)
