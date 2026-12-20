"""Publica una instancia aislada de Planos 2 mientras esta consola siga abierta."""
import json
import os
import shutil
import socket
import subprocess
import tempfile
import threading
import time
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import ProxyHandler, build_opener

import uvicorn

from app import config
from app.api.v1 import PREFIX
from app.main import app


def public_url(tunnels, upstream):
    for tunnel in tunnels:
        address = tunnel.get("config", {}).get("addr", "")
        url = tunnel.get("public_url", "")
        if address.rstrip("/") not in (upstream, upstream.removeprefix("http://")):
            continue
        parsed = urlsplit(url)
        if parsed.scheme == "https" and parsed.hostname and not parsed.username:
            return url.rstrip("/")
    return None


def wait_url(agent, upstream):
    local = build_opener(ProxyHandler({}))
    for _ in range(80):
        if agent.poll() is not None:
            raise SystemExit("ngrok terminó antes de abrir el túnel. Revisa la autenticación con ngrok config check.")
        try:
            with local.open("http://127.0.0.1:4040/api/tunnels", timeout=1) as response:
                url = public_url(json.load(response)["tunnels"], upstream)
            if url:
                return url
        except (OSError, ValueError, KeyError):
            pass
        time.sleep(.25)
    raise SystemExit("Sin URL verificada. Comprueba si ya hay otro ngrok en el puerto 4040.")


def main():
    if not config.API_KEY:
        raise SystemExit("Falta BACKEND_API_KEY. Ejecuta generar_key.py antes de publicar.")
    exe = shutil.which("ngrok")
    if not exe:
        raise SystemExit("No se encontró ngrok en esta consola.")
    # El servidor anterior y sus lotes siguen intactos, incluso si ngrok falla.
    with tempfile.TemporaryDirectory(prefix="planos-publico-") as temp, socket.socket() as listener:
        config.DATA = Path(temp) / "lotes"
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
        upstream = f"http://127.0.0.1:{port}"
        server = uvicorn.Server(uvicorn.Config(app, host="127.0.0.1", port=port,
                                               workers=1, access_log=False))
        thread = threading.Thread(target=server.run, kwargs={"sockets": [listener]}, daemon=True)
        thread.start()
        agent = None
        link = config.ROOT / "data" / "ngrok-url.txt"
        url = None
        try:
            while not server.started:
                if not thread.is_alive():
                    raise SystemExit("La instancia protegida no pudo iniciarse.")
                time.sleep(.1)
            agent = subprocess.Popen([exe, "http", upstream, "--inspect=false"],
                                     creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                                     env={k: v for k, v in os.environ.items()
                                          if k.upper() not in {"ANTHROPIC_API_KEY", "BACKEND_API_KEY"}})
            url = wait_url(agent, upstream)
            link.parent.mkdir(exist_ok=True)
            link.write_text(url, encoding="utf-8")
            print(f"\nAPI          {url}{PREFIX}\nSwagger      {url}/docs\nChat         POST {url}{PREFIX}/chat")
            print("Usa BACKEND_API_KEY del .env como X-API-Key.")
            print("En Swagger usa Authorize. Ctrl+C cierra el túnel y descarta estos lotes.", flush=True)
            while thread.is_alive() and agent.poll() is None:
                time.sleep(.5)
        finally:
            if agent and agent.poll() is None:
                agent.terminate()
                agent.wait(timeout=5)
            server.should_exit = True
            thread.join(6)
            if url and link.exists() and link.read_text(encoding="utf-8") == url:
                link.unlink()


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
