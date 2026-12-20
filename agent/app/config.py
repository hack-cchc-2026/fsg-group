import os
import tempfile
import threading
from pathlib import Path

from dotenv import load_dotenv

ROOT = Path(__file__).resolve().parents[1]
PDF_LOCK = threading.Lock()
load_dotenv(ROOT / ".env")
# Archivos de trabajo de los lotes en curso. La carpeta se vacía al iniciar y al cerrar.
DATA = Path(tempfile.gettempdir()) / f"planhub-agent-{os.getpid()}"
CLAUDE_KEY = os.getenv("ANTHROPIC_API_KEY", "").strip()
API_KEY = os.getenv("BACKEND_API_KEY", "").strip()
EXTRACT = "claude-opus-5-5"
MAX_BYTES = int(os.getenv("MAX_UPLOAD_MB", "100")) * 1024 * 1024
MAX_PAGES = int(os.getenv("MAX_PAGES", "100"))
