"""Inicio local del servicio. OpenCV, RapidOCR y Opus 5.5."""
import uvicorn

from app import config
from app.api.v1 import PREFIX
from app.main import app

if __name__ == "__main__":
    if not config.API_KEY:
        raise SystemExit("Falta BACKEND_API_KEY. Ejecuta generar_key.py antes de iniciar.")
    print(f"API protegida en http://127.0.0.1:8020{PREFIX}")
    print("Documentación de la API: http://127.0.0.1:8020/docs")
    uvicorn.run(app, host="127.0.0.1", port=8020)
