import logging

from . import config, store
from .connection import error_code
from .pipeline import process


def run(stop):
    while not stop.is_set():
        job = store.claim() if config.CLAUDE_KEY else None
        if not job:
            stop.wait(.5)
            continue
        page = job["page_id"]

        def progress(stage, percent):
            store.update(page, "running", stage, percent)

        try:
            path = config.DATA / (job["document_id"] + ".pdf")
            store.save(page, process(path, job["name"], page, job["number"], progress))
        except Exception as exc:
            # No incluir cuerpos de respuestas, secretos ni texto de planos en los logs.
            code = error_code(exc)
            logging.error("Falló la página %s (%s)", page, code)
            store.update(page, "failed", store.page(page)["stage"], 100, code)
