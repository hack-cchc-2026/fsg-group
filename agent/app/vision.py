from functools import lru_cache
import math

import cv2
import numpy as np
import pymupdf
from rapidocr_onnxruntime import RapidOCR


@lru_cache(maxsize=1)
def engine():
    return RapidOCR(intra_op_num_threads=2, inter_op_num_threads=1)


def crop(image, box, margin=0):
    h, w = image.shape[:2]
    x, y, r, b = box
    return image[max(0, int(y*h)-margin):min(h, math.ceil(b*h)+margin),
                 max(0, int(x*w)-margin):min(w, math.ceil(r*w)+margin)]


def jpeg(image, limit=2200):
    scale = min(1, limit / max(image.shape[:2]))
    if scale < 1:
        image = cv2.resize(image, None, fx=scale, fy=scale, interpolation=cv2.INTER_AREA)
    return cv2.imencode(".jpg", image, [cv2.IMWRITE_JPEG_QUALITY, 94])[1].tobytes()


def vector_rules(page, scale, h, w):
    # Los dibujos de MuPDF usan coordenadas previas a /Rotate.
    mask = np.zeros((h, w), np.uint8)
    matrix = page.rotation_matrix * pymupdf.Matrix(scale, scale)

    def line(a, b):
        x, y = a * matrix
        r, t = b * matrix
        if (abs(x-r) < 3 and abs(y-t) > h*.025) or (abs(y-t) < 3 and abs(x-r) > w*.04):
            cv2.line(mask, (round(x), round(y)), (round(r), round(t)), 255, 2)

    for path in page.get_cdrawings():
        for item in path["items"]:
            if item[0] == "l":
                line(pymupdf.Point(item[1]), pymupdf.Point(item[2]))
            elif item[0] == "re":
                rect = pymupdf.Rect(item[1])
                for a, b in [(rect.tl, rect.tr), (rect.tr, rect.br),
                             (rect.br, rect.bl), (rect.bl, rect.tl)]:
                    line(a, b)
    return mask


def peaks(values, threshold):
    indices = np.where(values >= threshold)[0]
    if not len(indices):
        return []
    return [int(np.mean(group)) for group in np.split(indices, np.where(np.diff(indices) > 4)[0]+1)]


def prepare(page):
    rect = page.rect
    scale = min(6400 / max(rect.width, rect.height), 6)
    pix = page.get_pixmap(matrix=pymupdf.Matrix(scale, scale), alpha=False,
                          colorspace=pymupdf.csRGB)
    image = cv2.cvtColor(np.frombuffer(pix.samples, np.uint8).reshape(
        pix.height, pix.width, 3), cv2.COLOR_RGB2BGR)
    del pix
    h, w = image.shape[:2]
    if min(h, w) < 300:
        raise ValueError("Página demasiado estrecha")
    mask = vector_rules(page, scale, h, w)
    vector = bool(np.count_nonzero(mask) > w * 3)
    angle = 0.0
    transform = cv2.getRotationMatrix2D((w/2, h/2), angle, 1)
    if not vector:
        gray = cv2.cvtColor(image, cv2.COLOR_BGR2GRAY)
        lines = cv2.HoughLinesP(cv2.Canny(gray, 60, 150), 1, np.pi/1800, 100,
                                minLineLength=w//4, maxLineGap=30)
        if lines is not None:
            slopes = [math.degrees(math.atan2(b-y, r-x)) for x, y, r, b in lines[:, 0]
                      if abs(b-y) < abs(r-x)*.09]
            if slopes:
                angle = float(np.median(slopes))
                transform = cv2.getRotationMatrix2D((w/2, h/2), angle, 1)
                image = cv2.warpAffine(image, transform, (w, h), borderValue=(255, 255, 255))
        mask = cv2.adaptiveThreshold(cv2.cvtColor(image, cv2.COLOR_BGR2GRAY), 255,
                                     cv2.ADAPTIVE_THRESH_MEAN_C, cv2.THRESH_BINARY_INV, 41, 12)
    vertical = cv2.morphologyEx(mask, cv2.MORPH_OPEN, np.ones((h//10, 1), np.uint8))
    horizontal = cv2.morphologyEx(mask, cv2.MORPH_OPEN, np.ones((1, w//16), np.uint8))
    xs = peaks(np.count_nonzero(vertical, axis=0), h*.55)
    ys = peaks(np.count_nonzero(horizontal, axis=1), w*.68)
    right = [x for x in xs if .66*w < x < .91*w]
    bottom = [y for y in ys if .77*h < y < .93*h]
    x, y = (right[0]/w if right else .76), (bottom[0]/h if bottom else .86)
    grid = peaks(np.count_nonzero(horizontal[:, int(x*w):int(.97*w)], axis=1),
                 (.97-x)*w*.69)
    geometry = dict(vector=vector, width=w, height=h, rotation=page.rotation,
                    page_points=[rect.width, rect.height], scale=scale, deskew=angle,
                    inverse_deskew=cv2.invertAffineTransform(transform).tolist(),
                    inverse_rotation=list(page.derotation_matrix), split=[x, y],
                    layout_uncertain=not (right and bottom),
                    side_grid=[i/h for i in grid if i/h < y+.003])
    return image, geometry


def pdf_bbox(box, geometry):
    """Rectángulo normalizado sobre la página visible, con el giro del PDF ya aplicado."""
    w, h = geometry["width"], geometry["height"]
    (a, b, c), (d, e, f) = geometry["inverse_deskew"]
    width, height = (n * geometry["scale"] for n in geometry["page_points"])
    x0, y0, x1, y1 = box
    # El enderezado puede cambiar qué esquina determina cada extremo.
    points = [(x*w, y*h) for x in (x0, x1) for y in (y0, y1)]
    xs = [(a*x + b*y + c)/width for x, y in points]
    ys = [(d*x + e*y + f)/height for x, y in points]
    return [min(1., max(0., v)) for v in (min(xs), min(ys), max(xs), max(ys))]


def tiles(box, image, size=1500, overlap=200):
    h, w = image.shape[:2]
    x, y, r, b = box
    for top in range(int(y*h), max(int(y*h)+1, int(b*h)-overlap), size-overlap):
        for left in range(int(x*w), max(int(x*w)+1, int(r*w)-overlap), size-overlap):
            yield [left/w, top/h, min(r, (left+size)/w), min(b, (top+size)/h)]


def read(image, box, rotate=False):
    part = crop(image, box)
    if rotate:
        part = cv2.rotate(part, cv2.ROTATE_90_CLOCKWISE)
    items, _ = engine()(part)
    h, w = part.shape[:2]
    x, y, r, b = box
    for points, text, score in items or []:
        coords = np.array(points) / [w, h]
        if rotate:
            coords = np.column_stack((coords[:, 1], 1-coords[:, 0]))
        coords = np.clip(coords, 0, 1) * [r-x, b-y] + [x, y]
        bbox = np.concatenate((coords.min(axis=0), coords.max(axis=0))).round(6).tolist()
        yield dict(raw_value=text, bbox=bbox, confidence=float(score),
                   method="ocr_90" if rotate else "ocr")


def overlap(a, b):
    area = lambda t: max(0, t[2]-t[0])*max(0, t[3]-t[1])
    shared = [max(a[0], b[0]), max(a[1], b[1]), min(a[2], b[2]), min(a[3], b[3])]
    return area(shared) / max(1e-12, min(area(a), area(b)))


def _edge(item, tile, shape):
    """Borde interior en el eje de escritura. Las cajas ya están desrotadas."""
    h, w = shape[:2]
    x, y, r, b = item["bbox"]
    vertical = (b-y)*h > (r-x)*w
    axis = int(vertical)
    length = h if vertical else w
    left, right = axis, axis+2
    if tile[left] > 0 and (item["bbox"][left]-tile[left])*length <= 10:
        return left
    if tile[right] < 1 and (tile[right]-item["bbox"][right])*length <= 10:
        return right
    return None


def _add_reading(rows, item, tile, shape):
    edge = _edge(item, tile, shape)
    old = next((r for r in rows if r["raw_value"] == item["raw_value"]
                and overlap(r["bbox"], item["bbox"]) > .6), None)
    if old is None:
        rows.append(dict(item, _edge=edge))
    elif (edge is None, item["confidence"]) > (old["_edge"] is None, old["confidence"]):
        old.update(item, _edge=edge)


def _extension(part, whole, shape):
    """Solo admite texto observado en la misma línea que se extienda más allá del corte."""
    side = part["_edge"]
    a, b = part["bbox"], whole["bbox"]
    if whole["_edge"] is not None or overlap(a, b) < .7:
        return False
    h, w = shape[:2]
    axis, cross = side % 2, 1 - side % 2
    length = (w, h)[axis]
    height = a[cross+2]-a[cross]
    if not .5*height <= b[cross+2]-b[cross] <= 1.7*height:
        return False
    extension = (b[side]-a[side]) if side >= 2 else (a[side]-b[side])
    opposite = (side+2) % 4
    if extension*length < 10 or abs(a[opposite]-b[opposite])*length > 24:
        return False
    prefix, full = ("".join(row["raw_value"].upper().split()) for row in (part, whole))
    if len(prefix) < 2 or prefix.isnumeric() or len(full) <= len(prefix):
        return False
    if axis == 1:
        # Los rótulos verticales se leen en ambos sentidos.
        return full.startswith(prefix) or full.endswith(prefix)
    return full.endswith(prefix) if side == 0 else full.startswith(prefix)


def _windows(parts, shape):
    """Agrupa líneas cercanas para releer cada franja una sola vez con margen."""
    h, w = shape[:2]
    windows = []
    for part in parts:
        side = part["_edge"]
        vertical = bool(side % 2)
        box = [round(v*n) for v, n in zip(part["bbox"], (w,h,w,h))]
        for i in range(4):
            pad = 1450 if i == side else 55
            box[i] = max(0, min((w,h)[i % 2], box[i]+(-pad if i < 2 else pad)))
        for old, rotated in windows:
            if vertical != rotated:
                continue
            union = [min(old[0],box[0]), min(old[1],box[1]), max(old[2],box[2]), max(old[3],box[3])]
            width, height = union[2]-union[0], union[3]-union[1]
            if vertical:
                width, height = height, width
            if width <= 2400 and height <= 380:
                old[:] = union
                break
        else:
            windows.append((box, vertical))
    for box, vertical in windows:
        yield [v/n for v,n in zip(box, (w,h,w,h))], vertical


def _read_strips(image, windows):
    """Apila franjas con separación blanca para evitar ampliar cada banda estrecha en RapidOCR."""
    if len(windows) == 1:
        box, vertical = windows[0]
        for item in read(image, box, vertical):
            yield item, box
        return
    h, w = image.shape[:2]
    strips = []
    top = 24
    for box, vertical in windows:
        x, y, r, b = [round(v*n) for v,n in zip(box, (w,h,w,h))]
        strip = image[y:b, x:r]
        if vertical:
            strip = cv2.rotate(strip, cv2.ROTATE_90_CLOCKWISE)
        strips.append((strip, top, box, vertical))
        top += strip.shape[0] + 24
    width = max(s.shape[1] for s, *_ in strips)
    sheet = np.full((max(736, top), width, *image.shape[2:]), 255, dtype=image.dtype)
    for strip, offset, _, _ in strips:
        sheet[offset:offset+strip.shape[0], :strip.shape[1]] = strip
    for item in read(sheet, [0,0,1,1]):
        x, y, r, b = np.array(item["bbox"]) * [width, len(sheet), width, len(sheet)]
        for strip, offset, box, vertical in strips:
            rows, cols = strip.shape[:2]
            if not offset <= (y+b)/2 < offset+rows or (x+r)/2 >= cols:
                continue
            u, v, p, q = np.clip([x/cols, (y-offset)/rows, r/cols, (b-offset)/rows], 0, 1)
            if vertical:
                u, v, p, q = v, 1-p, q, 1-u
                item["method"] = "ocr_90"
            left, upper, right, lower = box
            item["bbox"] = [round(float(start + val*(end-start)), 6) for start,end,val in
                            ((left,right,u),(upper,lower,v),(left,right,p),(upper,lower,q))]
            yield item, box
            break


def _recover_edges(image, rows, progress):
    parts = [row for row in rows if row["_edge"] is not None]
    def matches(part, candidates):
        return [r for r in candidates if _extension(part, r, image.shape)]

    pending = [p for p in parts if not matches(p, rows) and len(p["raw_value"].strip()) >= 2
               and not p["raw_value"].strip().isnumeric()]
    extra = []
    windows = list(_windows(pending, image.shape))
    for i in range(0, len(windows), 5):
        progress(f"ocr_margin_{i//5+1}_of_{math.ceil(len(windows)/5)}", 50)
        for item, box in _read_strips(image, windows[i:i+5]):
            _add_reading(extra, item, box, image.shape)
    removed = set()
    for part in parts:
        options = matches(part, rows) or matches(part, extra)
        if len({"".join(o["raw_value"].upper().split()) for o in options}) != 1:
            part["tile_edge"] = True
            continue
        best = max(options, key=lambda o: o["confidence"])
        if best not in rows:
            rows.append(best)
        best.setdefault("edge_fragments", []).append(
            {k: part[k] for k in ("raw_value", "bbox", "confidence", "method")})
        removed.add(id(part))
    for row in rows:
        row.pop("_edge")
    return [r for r in rows if id(r) not in removed]


def ocr_page(image, geometry, progress):
    x, y = geometry["split"]
    jobs = [(box, False) for box in tiles([0, 0, 1, 1], image)]
    jobs += [(box, True) for box in tiles([0, 0, x+.01, y+.01], image)]
    readings = []
    for i, (box, rotate) in enumerate(jobs):
        progress(f"ocr_{i+1}_of_{len(jobs)}", 12+int(38*i/len(jobs)))
        for item in read(image, box, rotate):
            _add_reading(readings, item, box, image.shape)
    return _recover_edges(image, readings, progress)
