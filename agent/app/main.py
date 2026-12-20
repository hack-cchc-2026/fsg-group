import asyncio
import threading
from contextlib import asynccontextmanager

from fastapi import FastAPI

from . import store, worker
from .api.security import APIKeyMiddleware
from .api.v1 import PREFIX
from .api.v1.router import router


@asynccontextmanager
async def lifespan(app):
    store.initialize()
    stop = threading.Event()
    thread = threading.Thread(target=worker.run, args=(stop,), daemon=True)
    thread.start()
    try:
        yield
    finally:
        stop.set()
        await asyncio.to_thread(thread.join, 2)
        store.clear()


app = FastAPI(
    title="Planos 2 | OCR y Opus 5.5", version="1.0.0", lifespan=lifespan,
    description="""Usa Authorize con BACKEND_API_KEY. La clave de Anthropic solo se usa en el servidor.

Sube PDF en POST /api/v1/batches y consulta el avance con status_url o events_url.
Los estados terminales son completed, partial y failed. pending_reviews cuenta los
hallazgos que una persona debe confirmar.

Guarda en tu sistema los resultados, las imágenes y las decisiones antes de eliminar
el lote o reiniciar. POST /api/v1/ifc convierte a IFC los activos confirmados.""",
)
app.add_middleware(APIKeyMiddleware)
app.include_router(router, prefix=PREFIX)
# Clientes anteriores mantienen las mismas operaciones y la misma autenticación.
app.include_router(router, include_in_schema=False)
