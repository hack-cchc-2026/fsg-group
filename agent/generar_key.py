"""Genera la credencial que el backend consumidor envía en X-API-Key."""
import argparse
import os
import secrets
from pathlib import Path

from dotenv import dotenv_values, set_key

ENV_FILE = Path(__file__).resolve().with_name(".env")
NAME = "BACKEND_API_KEY"


def generate(path: Path, rotate: bool = False) -> bool:
    if path.is_symlink():
        raise ValueError("El archivo .env no puede ser un enlace simbólico.")
    current = dotenv_values(path, interpolate=False).get(NAME)
    if (current or "").strip() and not rotate:
        return False
    set_key(path, NAME, secrets.token_urlsafe(32), quote_mode="never")
    return True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rotar", action="store_true", help="Sustituye la clave actual del archivo .env.")
    args = parser.parse_args()
    if generate(ENV_FILE, args.rotar):
        print("BACKEND_API_KEY guardada en .env. Actualiza el cliente y reinicia la API.")
    else:
        print("BACKEND_API_KEY ya existe en .env. Usa --rotar para cambiarla.")
    if NAME in os.environ:
        print("Atención. La variable de entorno BACKEND_API_KEY tiene prioridad sobre .env.")


if __name__ == "__main__":
    main()
