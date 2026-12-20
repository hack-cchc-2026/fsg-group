"""Pruebas locales del agente, con temporales e informes independientes por ejecución."""
import os
import sys
from contextlib import redirect_stderr, redirect_stdout
from datetime import datetime
from pathlib import Path


def main():
    root = Path(__file__).resolve().parent
    os.chdir(root)
    folder = root / "data" / datetime.now().strftime("validacion-%Y%m%d-%H%M%S%f")
    folder.mkdir(parents=True)
    log = folder / "resultado.log"
    os.environ.update(TEMP=str(folder), TMP=str(folder), TMPDIR=str(folder),
                      VALIDAR_IFC="1", PLANOS_REPORT_DIR=str(folder))
    print(f"Pruebas del agente. Informe en {log}", flush=True)
    with log.open("w", encoding="utf-8") as output, redirect_stdout(output), redirect_stderr(output):
        import pytest
        code = pytest.main(["tests", "-q", "-ra", "-p", "no:cacheprovider",
                            "--basetemp", str(folder / "tmp"),
                            "--junitxml", str(folder / "pruebas.xml")])
    print(log.read_text(encoding="utf-8").rstrip())
    if code:
        print(f"pytest termino con codigo {int(code)}. Revisa {log}", flush=True)
    return int(code)


if __name__ == "__main__":
    raise SystemExit(main())
