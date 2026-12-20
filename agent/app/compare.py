"""Compara dos versiones de un plano a partir de sus extracciones. No usa Claude ni guarda nada."""
import re
from difflib import SequenceMatcher
from statistics import median
from typing import Literal

from fastapi import APIRouter, HTTPException
from pydantic import BaseModel, ConfigDict, Field

from . import checks, store
from .chat import LABELS, TAG
from .checks import numeric, plain, tag_key

router = APIRouter(tags=["Versiones"])

SECTIONS = {"sheets": "Hojas", "title": "Viñeta", "revisions": "Revisiones",
            "valve_list": "Lista de válvulas", "drawing": "Dibujo", "legend": "Leyenda",
            "notes": "Notas", "line_list": "Listado de líneas", "tie_ins": "Puntos de conexión",
            "equipment_header": "Equipos", "references": "Planos de referencia", "steel": "Acero",
            "steel_summary": "Resumen de acero", "plates": "Placas", "accessories": "Accesorios",
            "others": "Otros materiales", "supports": "Soportes",
            "discrepancies": "Discrepancias del plano"}
NAMES = LABELS | {"prepared_by": "Elaboró", "reviewed_by": "Revisó", "approved_by": "Aprobó",
                  "from": "Desde", "to": "Hasta", "text": "Texto", "number": "Número"}
TITLE = ("drawing_number", "revision", "sheet", "description", "project", "client", "date",
         "prepared_by", "reviewed_by", "approved_by")
# Campo que identifica una fila entre versiones. Las demás tablas prueban GENERIC.
KEYS = {"revisions": ("revision",), "valve_list": ("tag",), "legend": ("code",),
        "line_list": ("line",), "tie_ins": ("line",), "notes": ("number",),
        "equipment_header": ("tag",)}
GENERIC = ("tag", "code", "mark", "item", "number", "line")
# Clasificaciones de Opus y notas de lectura. No son contenido del plano.
SKIPPED = {"ifc_class", "observation", "uncertainty", "blocking_reason", "category", "mechanism",
           "actuation", "predefined_type"}
# Caracteres que el OCR confunde. Una diferencia solo en ellos no se afirma como cambio.
LOOKALIKE = str.maketrans("OQDILSBZG", "001115826")
SCOPE = ("Compara viñeta, tablas, etiquetas del dibujo y discrepancias. "
         "No detecta cambios gráficos sin texto.")
LIMIT = 1500


class Versions(BaseModel):
    model_config = ConfigDict(extra="forbid")
    previous: list[dict] | None = Field(default=None, min_length=1, max_length=500)
    current: list[dict] | None = Field(default=None, min_length=1, max_length=500)
    previous_document_id: str | None = Field(default=None, min_length=1, max_length=64)
    current_document_id: str | None = Field(default=None, min_length=1, max_length=64)


class Change(BaseModel):
    page: int
    section: str
    kind: Literal["added", "removed", "modified"]
    key: str | None = None
    text: str
    before: dict[str, str] | None = None
    after: dict[str, str] | None = None
    evidence_ids: list[str] = Field(default_factory=list)
    previous_evidence_ids: list[str] = Field(default_factory=list)
    origin: Literal["drawing", "reading"] = "drawing"


class Check(BaseModel):
    code: str
    text: str
    page: int | None = None
    evidence_ids: list[str] = Field(default_factory=list)


class Side(BaseModel):
    source_sha256: str | None
    drawing_number: str | None
    revision: str | None
    sheets: int


class Comparison(BaseModel):
    status: Literal["identical", "unchanged", "uncertain", "changed"]
    previous: Side
    current: Side
    totals: dict[str, int]
    sections: dict[str, str]
    changes: list[Change]
    checks: list[Check]
    observation: str
    scope: str = SCOPE
    partial: bool


def loose(text):
    return plain(text).translate(LOOKALIKE)


def same(a, b):
    if plain(a) == plain(b):
        return True
    x, y = numeric(a), numeric(b)
    return x is not None and x == y


def brief(text, size=90):
    text = re.sub(r"\s+", " ", str(text)).strip()
    return text if len(text) <= size else text[:size-1].rstrip() + "…"


def plural(n, one, many):
    return f"{n} {one if n == 1 else many}"


class Sheet:
    """Lo que se compara de una hoja, con sus dudas de lectura ya identificadas."""

    def __init__(self, result):
        self.page = result["page"]
        if not isinstance(self.page, int) or isinstance(self.page, bool) or self.page < 1:
            raise ValueError("Hoja sin número")
        self.read = isinstance(result.get("tables"), dict)
        self.tables = result.get("tables") or {}
        self.title = result.get("title") or {}
        self.sha = result.get("source_sha256")
        self.occurrences = {tag_key(k): list(v) for k, v in (result.get("occurrences") or {}).items()}
        self.evidence = {e["id"]: e for e in result.get("evidence") or [] if e.get("id")}
        self.partial = not self.read or bool(result.get("incomplete_regions"))
        notes = checks.review(result) if self.read else dict(discrepancies=[], readings_to_review=[])
        self.discrepancies = notes["discrepancies"]
        self.readings = notes["readings_to_review"]
        self.doubts = {ref for f in self.readings for ref in f.get("evidence_ids") or []}

    def doubtful(self, refs, fields=None):
        """Lectura con duda declarada, ubicación estimada o un hallazgo de lectura pendiente."""
        items = [self.evidence.get(ref) or {} for ref in refs]
        notes = [item.get("fields") or {} for item in items] + [fields or {}]
        return (bool(self.doubts.intersection(refs))
                or any(item.get("method") == "claude_estimate" for item in items)
                or any(f.get("uncertainty") or f.get("blocking_reason") for f in notes))

    def point(self, ref, name):
        box = (self.evidence.get(ref) or {}).get(name)
        return ((box[0]+box[2])/2, (box[1]+box[3])/2) if box and len(box) == 4 else None


def content(row):
    return {k: brief(v, 400) for k, v in (row.get("fields") or {}).items()
            if k not in SKIPPED and v not in (None, "")}


def ident(section, fields):
    for name in KEYS.get(section, GENERIC):
        if fields.get(name):
            return name, tag_key(fields[name]) if name == "tag" else plain(fields[name])
    return None, "=" + plain(" ".join(fields.values()))


def label(section, fields):
    """Nombre corto de una fila para el texto del cambio."""
    name = ident(section, fields)[0]
    if name == "number" and section == "notes":
        return "Nota " + fields[name]
    if name == "revision":
        return "Revisión " + fields[name]
    return brief(fields[name] if name else next(iter(fields.values()), "fila"), 60)


def pair(section, before, after):
    """Empareja las filas por su código. Las que sobran, por parecido del contenido."""
    def index(rows):
        table = {}
        for row in rows:
            fields = content(row)
            if not fields:
                continue
            key, n = ident(section, fields)[1], 0
            while (key, n) in table:
                n += 1
            table[key, n] = row, fields
        return table

    def text(fields):
        return plain(" ".join(fields.values()))

    old, new = index(before), index(after)
    pairs = [(old.pop(k), new.pop(k)) for k in list(old) if k in new]
    if len(old) * len(new) <= 4000:
        scores = sorted(((SequenceMatcher(None, text(a[1]), text(b[1])).ratio(), i, j)
                         for i, a in old.items() for j, b in new.items()), reverse=True)
        for score, i, j in scores:
            if score < .85:
                break
            if i in old and j in new:
                pairs.append((old.pop(i), new.pop(j)))
    return pairs, list(old.values()), list(new.values())


def refs(row):
    return [row["evidence_id"]] if row.get("evidence_id") else []


def named(field):
    return NAMES.get(field) or field.replace("_", " ").capitalize()


def differing(x, y):
    """Campos que cambian entre dos lecturas de una fila y si la diferencia es dudosa.

    Opus nombra libremente las celdas de las tablas abiertas. Un mismo valor bajo otro
    nombre, o con su rótulo incluido, no es un cambio.
    """
    names = [n for n in x if n in y and not same(x[n], y[n])]
    left, right = ([n for n in a if n not in b] for a, b in ((x, y), (y, x)))
    for a in list(left):
        p = plain(x[a])
        match = next((b for b in right for q in [plain(y[b])]
                      if p == q or (min(len(p), len(q)) >= 4 and (p in q or q in p))), None)
        if match:
            left.remove(a)
            right.remove(match)
    return names + left + right, bool(left and right)


def title_changes(old, new):
    before, after = (sum((refs(r) for r in s.tables.get("title", [])[:1]), []) for s in (old, new))
    for name in TITLE:
        x, y = (str(s.title.get(name) or "") for s in (old, new))
        if same(x, y):
            continue
        doubt = loose(x) == loose(y) or old.doubtful(before) or new.doubtful(after)
        yield Change(page=new.page, section="title", kind="modified", key=name,
                     text=f"{named(name)} {brief(x or 'sin dato', 70)} → {brief(y or 'sin dato', 70)}",
                     before={name: x}, after={name: y}, evidence_ids=after,
                     previous_evidence_ids=before, origin="reading" if doubt else "drawing")


def table_changes(section, old, new):
    pairs, gone, added = pair(section, old.tables.get(section, []), new.tables.get(section, []))
    for (a, x), (b, y) in pairs:
        names, renamed = differing(x, y)
        if not names:
            continue
        doubt = (renamed or all(loose(x.get(n, "")) == loose(y.get(n, "")) for n in names)
                 or old.doubtful(refs(a), a.get("fields")) or new.doubtful(refs(b), b.get("fields")))
        detail = "; ".join(f"{named(n)} {brief(x.get(n) or 'sin dato', 70)} → "
                           f"{brief(y.get(n) or 'sin dato', 70)}" for n in names)
        name = label(section, y)
        yield Change(page=new.page, section=section, kind="modified", key=name,
                     text=detail if ident(section, y)[0] in (*names, None) else f"{name} · {detail}",
                     before={n: x.get(n, "") for n in names}, after={n: y.get(n, "") for n in names},
                     evidence_ids=refs(b), previous_evidence_ids=refs(a),
                     origin="reading" if doubt else "drawing")
    for kind, rows, side in (("removed", gone, old), ("added", added, new)):
        for row, fields in rows:
            summary = " · ".join(f"{named(k)} {brief(v, 60)}" for k, v in fields.items())
            yield Change(page=new.page, section=section, kind=kind, key=label(section, fields),
                         text=brief(summary, 220),
                         before=fields if kind == "removed" else None,
                         after=fields if kind == "added" else None,
                         evidence_ids=refs(row) if kind == "added" else [],
                         previous_evidence_ids=refs(row) if kind == "removed" else [],
                         origin="reading" if side.doubtful(refs(row), row.get("fields")) else "drawing")


def drawing_changes(old, new):
    """Etiquetas del dibujo. Se emparejan por posición si ambas versiones calzan entre sí."""
    used = [(s, ref) for s in (old, new) for ids in s.occurrences.values() for ref in ids]
    name = "pdf_bbox" if used and all(s.point(ref, "pdf_bbox") for s, ref in used) else "bbox"
    unique = [(old.point(a[0], name), new.point(new.occurrences[tag][0], name))
              for tag, a in old.occurrences.items()
              if len(a) == 1 and len(new.occurrences.get(tag, [])) == 1]
    unique = [(p, c) for p, c in unique if p and c]
    # Un nuevo ploteo desplaza todo el dibujo. Ese corrimiento común no es un cambio.
    dx = median(c[0]-p[0] for p, c in unique) if unique else 0
    dy = median(c[1]-p[1] for p, c in unique) if unique else 0

    def near(p, c):
        return bool(p and c) and abs(c[0]-p[0]-dx) <= .012 and abs(c[1]-p[1]-dy) <= .012

    tags = list(dict.fromkeys([*old.occurrences, *new.occurrences]))
    lost, found, expected, matched = {}, {}, 0, 0
    for tag in tags:
        before, after = list(old.occurrences.get(tag, [])), list(new.occurrences.get(tag, []))
        expected += min(len(before), len(after))
        for ref in list(after):
            match = next((p for p in before
                          if near(old.point(p, name), new.point(ref, name))), None)
            if match:
                before.remove(match)
                after.remove(ref)
                matched += 1
        lost[tag], found[tag] = before, after
    placed = expected > 0 and matched >= .7*expected
    if not placed:
        # Sin posiciones fiables no se sabe cuál etiqueta cambió. Se comparan cantidades
        # y se entregan todas las de ese código.
        for tag in tags:
            before, after = old.occurrences.get(tag, []), new.occurrences.get(tag, [])
            lost[tag], found[tag] = ([], []) if len(before) == len(after) else (list(before), list(after))
    else:
        for a in tags:
            for p in list(lost[a]):
                hit = next(((b, c) for b in tags if b != a for c in found[b]
                            if near(old.point(p, name), new.point(c, name))), None)
                if not hit:
                    continue
                b, c = hit
                lost[a].remove(p)
                found[b].remove(c)
                doubt = loose(a) == loose(b) or old.doubtful([p]) or new.doubtful([c])
                yield Change(page=new.page, section="drawing", kind="modified", key=b,
                             text=f"La etiqueta {a} pasa a ser {b} en la misma posición",
                             before={"tag": a}, after={"tag": b}, evidence_ids=[c],
                             previous_evidence_ids=[p], origin="reading" if doubt else "drawing")
    for tag in tags:
        gone, came = lost[tag], found[tag]
        a, b = len(old.occurrences.get(tag, [])), len(new.occurrences.get(tag, []))
        origin = "reading" if old.doubtful(gone) or new.doubtful(came) else "drawing"
        base = dict(page=new.page, section="drawing", key=tag, origin=origin)
        if placed and gone and len(gone) == len(came):
            yield Change(**base, kind="modified", evidence_ids=came, previous_evidence_ids=gone,
                         text=f"{tag}: {plural(len(came), 'etiqueta cambia', 'etiquetas cambian')} de posición")
            continue
        more, less = (len(came), len(gone)) if placed else (max(b-a, 0), max(a-b, 0))
        if more:
            yield Change(**base, kind="added", evidence_ids=came,
                         text=f"{tag}: {plural(more, 'etiqueta nueva', 'etiquetas nuevas')} en el dibujo ({a} → {b})")
        if less:
            yield Change(**base, kind="removed", previous_evidence_ids=gone,
                         text=f"{tag}: {plural(less, 'etiqueta menos', 'etiquetas menos')} en el dibujo ({a} → {b})")


def identity(finding):
    reason = finding.get("reason") or ""
    tags = sorted({tag_key(t) for t in TAG.findall(reason)})
    return (finding.get("rule"), *tags) if tags else (finding.get("rule"), plain(reason))


def discrepancy_changes(old, new):
    """Contradicciones del propio plano que aparecen, cambian o dejan de estar."""
    before = {identity(f): f for f in old.discrepancies}
    after = {identity(f): f for f in new.discrepancies}
    base = dict(page=new.page, section="discrepancies")
    for key, f in after.items():
        ids = list(f.get("evidence_ids") or [])
        if key not in before:
            yield Change(**base, kind="added", key=f.get("rule"), text=f["reason"], evidence_ids=ids)
        elif plain(before[key]["reason"]) != plain(f["reason"]):
            yield Change(**base, kind="modified", key=f.get("rule"), evidence_ids=ids,
                         previous_evidence_ids=list(before[key].get("evidence_ids") or []),
                         text=f"{before[key]['reason']} → {f['reason']}")
    for key, f in before.items():
        if key not in after:
            yield Change(**base, kind="removed", key=f.get("rule"), text=f["reason"],
                         previous_evidence_ids=list(f.get("evidence_ids") or []))


def sheet_changes(old, new):
    yield from title_changes(old, new)
    for section in dict.fromkeys([*SECTIONS, *old.tables, *new.tables]):
        if section not in ("sheets", "title", "drawing", "discrepancies"):
            yield from table_changes(section, old, new)
    yield from drawing_changes(old, new)
    yield from discrepancy_changes(old, new)


def side(sheets):
    first = sheets[min(sheets)]
    return Side(source_sha256=first.sha, drawing_number=first.title.get("drawing_number"),
                revision=first.title.get("revision"), sheets=len(sheets))


def short(change):
    """Versión de una línea para la observación."""
    if change.section == "discrepancies":
        word = {"added": "nueva", "removed": "resuelta", "modified": "cambia"}[change.kind]
        return f"{word}: {brief(change.text, 130)}"
    if change.section in ("drawing", "sheets", "title") or change.kind == "modified":
        return brief(change.text.replace(" en el dibujo", ""), 130)
    # La tabla de revisiones es la bitácora del propio plano. Su descripción va completa.
    note = (change.after or {}).get("description") if change.section == "revisions" else None
    return (("se agrega " if change.kind == "added" else "se elimina ") + (change.key or "una fila")
            + (f" ({brief(note, 110)})" if note else ""))


def observe(status, old, new, changes, found, many):
    """Texto listo para dejar como observación de la nueva versión."""
    head = "Cambios respecto de la versión anterior"
    if new.drawing_number or old.drawing_number:
        head += " · " + (new.drawing_number or old.drawing_number)
    if old.revision or new.revision:
        head += (f" · rev. {new.revision}" if same(old.revision or "", new.revision or "")
                 else f" · rev. {old.revision or 'sin dato'} → {new.revision or 'sin dato'}")
    lines = [head]
    if status == "identical":
        lines.append("El archivo es idéntico al de la versión anterior. No hay cambios que revisar.")
    elif status in ("unchanged", "uncertain"):
        lines.append("Sin cambios firmes en viñeta, tablas, etiquetas del dibujo ni discrepancias. "
                     "Los cambios gráficos sin texto no se detectan.")
    groups = {}
    for change in changes:
        if change.origin == "drawing":
            page = 0 if change.section == "sheets" else change.page
            groups.setdefault((page, change.section), []).append(short(change))
    for (page, section), items in groups.items():
        rest = f"; y {len(items)-4} más" if len(items) > 4 else ""
        where = f"Hoja {page} · " if many and page else ""
        lines.append(brief(f"• {where}{SECTIONS.get(section, section)}: {'; '.join(items[:4])}{rest}", 420))
    doubts = [brief(c.text, 60) for c in changes if c.origin == "reading"]
    if doubts:
        lines.append(brief("Por verificar en el plano, " + plural(
            len(doubts), "diferencia que puede ser de lectura", "diferencias que pueden ser de lectura")
            + ": " + "; ".join(doubts[:3]) + ("…" if len(doubts) > 3 else "."), 320))
    lines += ["Atención: " + check.text for check in found if check.code != "identical_file"]
    text = "\n".join(lines)
    return text if len(text) <= LIMIT else text[:LIMIT-1].rstrip() + "…"


def run(previous, current):
    old, new = ({s.page: s for s in map(Sheet, results)} for results in (previous, current))
    if len(old) != len(previous) or len(new) != len(current):
        raise ValueError("Hoja repetida")
    before, after = side(old), side(new)
    shas = [[group[n].sha for n in sorted(group)] for group in (old, new)]
    found, changes = [], []
    if shas[0] == shas[1] and all(shas[0]):
        found.append(Check(code="identical_file", text="El archivo es idéntico al de la versión anterior."))
        return Comparison(status="identical", previous=before, current=after, changes=[], checks=found,
                          totals=dict(added=0, removed=0, modified=0, uncertain=0), sections={},
                          observation=observe("identical", before, after, [], found, False), partial=False)
    for page in sorted({*old, *new}):
        a, b = old.get(page), new.get(page)
        if not a or not b:
            changes.append(Change(page=page, section="sheets", kind="added" if b else "removed",
                                  text=f"Hoja {page} {'agregada' if b else 'eliminada'}"))
        elif not a.read or not b.read:
            found.append(Check(code="unread_sheet", page=page,
                               text=f"La hoja {page} no tiene lectura en una de las versiones y no se comparó."))
        else:
            changes += sheet_changes(a, b)
    order = list(SECTIONS)
    changes.sort(key=lambda c: (c.page, order.index(c.section) if c.section in order else len(order),
                                c.origin != "drawing"))
    firm = [c for c in changes if c.origin == "drawing"]
    names = [before.drawing_number or "", after.drawing_number or ""]
    if all(names) and not same(*names):
        found.append(Check(code="different_drawing", text=f"El número de plano cambió de {names[0]} a "
                                                         f"{names[1]}. Confirma que es el mismo documento."))
    revisions = [before.revision or "", after.revision or ""]
    table = [plain(r.get("fields", {}).get("revision") or "")
             for r in old[min(old)].tables.get("revisions", [])]
    if firm and all(revisions) and same(*revisions):
        found.append(Check(code="revision_unchanged",
                           text=f"La viñeta mantiene la revisión {revisions[1]} aunque el contenido cambió."))
    elif (all(revisions) and all(plain(r) in table for r in revisions)
          and table.index(plain(revisions[1])) < table.index(plain(revisions[0]))):
        found.append(Check(code="revision_older", text=f"La viñeta indica la revisión {revisions[1]}, "
                                                      f"anterior a la revisión {revisions[0]} de la versión vigente."))
    pending = sum(len(s.discrepancies) for s in new.values())
    if pending:
        found.append(Check(code="open_discrepancies", text="La nueva versión tiene " + plural(
            pending, "discrepancia del plano", "discrepancias del plano") + " por confirmar."))
    partial = any(s.partial for s in (*old.values(), *new.values()))
    if partial:
        found.append(Check(code="partial_reading",
                           text="Hay hojas con lectura parcial. La comparación puede estar incompleta."))
    status = "changed" if firm else "uncertain" if changes else "unchanged"
    totals = {kind: sum(c.kind == kind for c in firm) for kind in ("added", "removed", "modified")}
    totals["uncertain"] = len(changes) - len(firm)
    return Comparison(status=status, previous=before, current=after, totals=totals, changes=changes,
                      checks=found, partial=partial,
                      sections={c.section: SECTIONS.get(c.section) or named(c.section) for c in changes},
                      observation=observe(status, before, after, changes, found, len({*old, *new}) > 1))


def sheets(document_id, extraction, name):
    if (document_id is None) == (extraction is None):
        raise HTTPException(422, f"Envía {name} o {name}_document_id, uno de los dos")
    if extraction is not None:
        return extraction
    doc, rows = store.results(document_id)
    if not doc:
        raise HTTPException(404, "Documento desconocido")
    return [row["result"] or dict(page=row["number"]) for row in rows]


@router.post("/compare")
def compare(body: Versions) -> Comparison:
    """Compara dos versiones de un plano y redacta la observación con los cambios.

    Envía en previous y current el objeto result de cada hoja de cada versión, tal como lo
    entrega GET /api/v1/documents/{document_id}. Para documentos que este servicio aún tiene
    en memoria basta previous_document_id y current_document_id.

    changes trae lo que se agrega, se elimina o se modifica en la viñeta, las tablas, las
    etiquetas del dibujo y las discrepancias del plano. origin vale reading cuando la
    diferencia puede ser de lectura y no del plano. Esas no se afirman como cambios.
    evidence_ids ubica el cambio en la versión nueva y previous_evidence_ids en la anterior.
    sections da el nombre de cada sección con cambios. checks agrega avisos como archivo
    idéntico o viñeta sin nueva revisión. observation es el texto para dejar como
    observación de la versión, con un máximo de 1500 caracteres.

    No consume API ni guarda nada. No detecta cambios gráficos sin texto.
    """
    previous = sheets(body.previous_document_id, body.previous, "previous")
    current = sheets(body.current_document_id, body.current, "current")
    try:
        return run(previous, current)
    except (AttributeError, IndexError, KeyError, TypeError, ValueError) as exc:
        raise HTTPException(422, "previous y current deben traer el result de cada hoja") from exc
