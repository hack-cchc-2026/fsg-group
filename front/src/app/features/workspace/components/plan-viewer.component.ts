import {
  ChangeDetectionStrategy, Component, ElementRef, OnDestroy, computed, effect, input, output, signal, untracked, viewChild
} from '@angular/core';
import type { PDFDocumentLoadingTask, PDFDocumentProxy, PDFPageProxy, RenderTask } from 'pdfjs-dist';
import { Icon } from '../../../shared/icon.component';

export type PlanMarkKind = 'discrepancy' | 'review' | 'repair' | 'source' | 'valve';

/** Recuadro sobre el plano. `box` va de 0 a 1 desde la esquina superior izquierda de la hoja visible. */
export interface PlanMark { id: string; page: number; box: number[]; kind: PlanMarkKind; label: string }

/** Pide al visor que encuadre las marcas indicadas. Cambia `nonce` para repetir el mismo encuadre. */
export interface PlanFocus { ids: string[]; nonce: number }

type PdfLibrary = typeof import('pdfjs-dist');

const MAX_ZOOM = 12;
const BASE_PIXELS = 12_000_000;
const DETAIL_PIXELS = 10_000_000;
const INSET = { top: 18, right: 18, bottom: 96, left: 18 };
const MARK_LABEL: Record<PlanMarkKind, string> = {
  discrepancy: 'Por confirmar', review: 'Lectura dudosa', repair: 'Corrección',
  source: 'Referencia', valve: 'Válvula'
};

let library: Promise<PdfLibrary> | null = null;

function pdfjs(): Promise<PdfLibrary> {
  library ??= import('pdfjs-dist/legacy/build/pdf.mjs').then(module => {
    module.GlobalWorkerOptions.workerSrc = new URL('pdfjs/pdf.worker.min.mjs', document.baseURI).href;
    return module as PdfLibrary;
  }).catch(error => { library = null; throw error; });
  return library;
}

function clamp(value: number, min: number, max: number) { return Math.min(max, Math.max(min, value)); }

/**
 * Visor de una hoja PDF con zoom, desplazamiento y marcas de evidencia.
 * La hoja completa se dibuja en un lienzo base de tamaño acotado. Al acercar más allá de su
 * resolución, un segundo lienzo vuelve a dibujar solo la zona visible con la nitidez de la pantalla.
 */
@Component({
  selector: 'app-plan-viewer',
  imports: [Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div #stage class="stage" tabindex="0" role="group" [class.dragging]="dragging()"
      [attr.aria-label]="'Plano ' + label() + '. Rueda o teclas más y menos para acercar, arrastra o usa las flechas para mover.'"
      (keydown)="onKey($event)" (dblclick)="onDouble($event)">
      <div #sheet class="paper" [class.ready]="state() === 'ready'">
        <div #layers class="layers"></div>
        @if (showMarks() && state() === 'ready') {
          @for (item of visibleMarks(); track item.mark.id) {
            <button type="button" [class]="'mark k-' + item.mark.kind" [class.active]="item.active" [class.below]="item.below"
              [style.left.%]="item.left" [style.top.%]="item.top" [style.width]="item.width" [style.height]="item.height"
              [attr.aria-label]="item.mark.label" [attr.aria-pressed]="item.active" (click)="pick(item.mark)">
              <span class="tag">{{ item.mark.label }}</span>
            </button>
          }
        }
      </div>
      @if (state() === 'loading') {
        <div class="note" role="status"><span class="spinner" aria-hidden="true"></span> Abriendo plano…</div>
      } @else if (state() === 'error') {
        <div class="note" role="alert">
          <span>No se pudo mostrar este PDF.</span>
          <button type="button" class="btn secondary small" (click)="reload()">Reintentar</button>
        </div>
      }
      @if (state() === 'ready') {
        <div class="tools">
          <div class="controls" role="group" aria-label="Controles del plano">
            @if (pages() > 1) {
              <button type="button" class="icon-btn small page-step" aria-label="Hoja anterior" title="Hoja anterior" [disabled]="current() <= 1" (click)="go(current() - 1)"><app-icon name="chevron-left" [size]="18" /></button>
              <select #pageSelect class="where" aria-label="Seleccionar hoja" (change)="go(+pageSelect.value)">
                @for (number of pageNumbers(); track number) {
                  <option [value]="number" [selected]="number === current()">Hoja {{ number }} de {{ pages() }}</option>
                }
              </select>
              <button type="button" class="icon-btn small page-step" aria-label="Hoja siguiente" title="Hoja siguiente" [disabled]="current() >= pages()" (click)="go(current() + 1)"><app-icon name="chevron-right" [size]="18" /></button>
            }
            <button type="button" class="icon-btn small" aria-label="Alejar" title="Alejar" [disabled]="zoomLabel() <= 100" (click)="step(-1)"><app-icon name="zoom-out" [size]="18" /></button>
            <button type="button" class="zoom" aria-label="Ajustar el plano a la ventana" title="Ajustar a la ventana" (click)="reset()"><app-icon name="scan" [size]="18" /><span>{{ zoomLabel() }} %</span></button>
            <button type="button" class="icon-btn small" aria-label="Acercar" title="Acercar" [disabled]="zoomLabel() >= maxZoom" (click)="step(1)"><app-icon name="zoom-in" [size]="18" /></button>
            @if (marks().length) {
              <button type="button" class="icon-btn small" [attr.aria-pressed]="showMarks()" aria-label="Marcas sobre el plano"
                [title]="showMarks() ? 'Ocultar marcas' : 'Mostrar marcas'" (click)="showMarks.set(!showMarks())"><app-icon name="scan-search" [size]="18" /></button>
            }
          </div>
          @if (showMarks() && legend().length) {
            <div class="legend" role="group" aria-label="Significado de las marcas">
              @for (entry of legend(); track entry.kind) {
                <span [class]="'k-' + entry.kind">{{ entry.label }}</span>
              }
            </div>
          }
        </div>
      }
    </div>
  `,
  styles: `
    :host { container-type: inline-size; position: relative; display: block; min-width: 0; min-height: 0; }
    .stage { position: absolute; inset: 0; overflow: hidden; cursor: grab; touch-action: none; user-select: none; border-radius: inherit; }
    .stage.dragging { cursor: grabbing; }
    .stage:focus-visible { outline: 2px solid var(--periwinkle-ink); outline-offset: -3px; }
    .paper { position: absolute; left: 0; top: 0; background: #fff; box-shadow: 0 12px 34px rgb(51 51 53 / .18); opacity: 0; transition: opacity .2s var(--ease); }
    .paper.ready { opacity: 1; }
    .layers { position: absolute; inset: 0; overflow: hidden; }
    .mark { position: absolute; padding: 0; translate: -50% -50%; border-radius: 7px; border: 2px solid var(--c); background: var(--f); cursor: pointer; transition: background-color .18s var(--ease), box-shadow .18s var(--ease); }
    .k-discrepancy { --c: #e0362c; --f: rgb(240 67 57 / .14); --h: rgb(240 67 57 / .3); }
    .k-review { --c: #c98516; --f: rgb(225 161 61 / .18); --h: rgb(225 161 61 / .36); }
    .k-repair { --c: #6469e7; --f: rgb(100 105 231 / .12); --h: rgb(100 105 231 / .28); }
    .k-source { --c: #0e9ea1; --f: rgb(75 212 214 / .2); --h: rgb(75 212 214 / .4); }
    .k-valve { --c: #1f9d5c; --f: rgb(47 184 114 / .14); --h: rgb(47 184 114 / .32); }
    .mark:hover, .mark:focus-visible { z-index: 3; background: var(--h); }
    .mark:focus-visible { outline: 2px solid var(--charcoal); outline-offset: 2px; }
    .mark.active { z-index: 2; background: var(--h); box-shadow: 0 0 0 5px var(--h); animation: pulse 1.5s var(--ease) 2; }
    .tag { position: absolute; left: 50%; bottom: calc(100% + 9px); translate: -50% 0; max-width: 300px; padding: 5px 12px; overflow: hidden; border-radius: 999px; background: var(--charcoal); color: var(--card); font-size: .87rem; font-weight: 500; line-height: 1.35; white-space: nowrap; text-overflow: ellipsis; opacity: 0; pointer-events: none; transition: opacity .16s var(--ease); }
    .mark.below .tag { top: calc(100% + 9px); bottom: auto; }
    .mark:hover .tag, .mark:focus-visible .tag, .mark.active .tag { opacity: 1; }
    .note { position: absolute; left: 50%; top: 50%; translate: -50% -50%; display: flex; align-items: center; gap: 12px; padding: 12px 20px; border-radius: 999px; background: var(--surface); color: var(--ink-2); font-weight: 500; box-shadow: var(--lift); cursor: default; --btn-soft: var(--card); }
    .tools { position: absolute; z-index: 4; left: 50%; bottom: 10px; translate: -50% 0; width: max-content; max-width: calc(100% - 12px); padding: 5px; border-radius: 26px; background: var(--surface); box-shadow: var(--float); cursor: default; --btn-soft: var(--card); }
    .controls, .legend { display: flex; align-items: center; justify-content: center; gap: 6px; }
    .where { width: auto; min-width: 40px; min-height: 40px; padding: 0 32px 0 14px; background-position: right 8px center; border-radius: 999px; font-size: .9rem; font-variant-numeric: tabular-nums; }
    .zoom { display: flex; align-items: center; justify-content: center; gap: 6px; min-width: 40px; height: 40px; padding: 0 10px; border-radius: 999px; font-weight: 600; white-space: nowrap; font-variant-numeric: tabular-nums; }
    .zoom:hover { background: var(--card); }
    .legend { padding: 4px 8px 2px; flex-wrap: wrap; gap: 2px 12px; font-size: .8rem; color: var(--ink-2); }
    .legend span { display: inline-flex; align-items: center; gap: 5px; }
    .legend span::before { content: ''; width: 9px; height: 9px; border-radius: 50%; background: var(--c); }
    @container (max-width: 510px) {
      .controls { gap: 2px; }
      .controls .page-step { display: none; }
      .zoom { padding-inline: 4px; }
    }
    @container (max-width: 380px) {
      .zoom span { display: none; }
      .legend { font-size: .75rem; gap: 2px 6px; }
    }
    @keyframes pulse { 50% { box-shadow: 0 0 0 10px transparent; } }
  `
})
export class PlanViewer implements OnDestroy {
  /** Dirección del PDF: enlace firmado o `blob:`. */
  src = input.required<string>();
  label = input('');
  page = input(1);
  marks = input<PlanMark[]>([]);
  active = input<string[]>([]);
  focus = input<PlanFocus | null>(null);
  markClick = output<PlanMark>();
  pageChange = output<number>();
  failed = output<void>();

  readonly maxZoom = MAX_ZOOM * 100;
  state = signal<'loading' | 'ready' | 'error'>('loading');
  pages = signal(0);
  pageNumbers = computed(() => Array.from({ length: this.pages() }, (_, index) => index + 1));
  current = signal(1);
  zoomLabel = signal(100);
  showMarks = signal(true);
  dragging = signal(false);

  visibleMarks = computed(() => {
    const page = this.current();
    const active = new Set(this.active());
    return this.marks().filter(mark => mark.page === page && mark.box.length === 4).map(mark => {
      const [x0, y0, x1, y1] = mark.box;
      return {
        mark, active: active.has(mark.id), below: y0 < 0.08,
        left: (x0 + x1) * 50, top: (y0 + y1) * 50,
        width: `max(calc(${((x1 - x0) * 100).toFixed(3)}% + 12px), 40px)`,
        height: `max(calc(${((y1 - y0) * 100).toFixed(3)}% + 12px), 40px)`
      };
    });
  });
  legend = computed(() => {
    const kinds = new Set(this.visibleMarks().map(item => item.mark.kind));
    return Array.from(kinds, kind => ({ kind, label: MARK_LABEL[kind] }));
  });

  private stageRef = viewChild<ElementRef<HTMLDivElement>>('stage');
  private sheetRef = viewChild<ElementRef<HTMLDivElement>>('sheet');
  private layersRef = viewChild<ElementRef<HTMLDivElement>>('layers');

  private pdf: PDFDocumentProxy | null = null;
  private loadingTask: PDFDocumentLoadingTask | null = null;
  private proxy: PDFPageProxy | null = null;
  private generation = 0;
  private pageW = 0;
  private pageH = 0;
  private stageW = 0;
  private stageH = 0;
  private fit = 1;
  private zoom = 1;
  private tx = 0;
  private ty = 0;
  private baseCanvas: HTMLCanvasElement | null = null;
  private baseScale = 0;
  private baseTask: RenderTask | null = null;
  private detailCanvas: HTMLCanvasElement | null = null;
  private detailTask: RenderTask | null = null;
  private renderTimer: ReturnType<typeof setTimeout> | undefined;
  private frame = 0;
  private pendingFocus: PlanFocus | null = null;
  private pointers = new Map<number, { x: number; y: number }>();
  private drag: { x: number; y: number; tx: number; ty: number } | null = null;
  private pinch = 0;
  private moved = false;

  constructor() {
    effect(onCleanup => {
      const stage = this.stageRef()?.nativeElement;
      if (!stage) return;
      const wheel = (event: WheelEvent) => this.onWheel(event);
      const down = (event: PointerEvent) => this.onPointerDown(event);
      const move = (event: PointerEvent) => this.onPointerMove(event);
      const up = (event: PointerEvent) => this.onPointerUp(event);
      stage.addEventListener('wheel', wheel, { passive: false });
      stage.addEventListener('pointerdown', down);
      stage.addEventListener('pointermove', move);
      stage.addEventListener('pointerup', up);
      stage.addEventListener('pointercancel', up);
      const observer = new ResizeObserver(() => this.onResize());
      observer.observe(stage);
      onCleanup(() => {
        stage.removeEventListener('wheel', wheel);
        stage.removeEventListener('pointerdown', down);
        stage.removeEventListener('pointermove', move);
        stage.removeEventListener('pointerup', up);
        stage.removeEventListener('pointercancel', up);
        observer.disconnect();
      });
    });
    effect(() => {
      const src = this.src();
      if (!this.stageRef()) return;
      untracked(() => void this.load(src));
    });
    effect(() => {
      const page = this.page();
      untracked(() => { if (this.pdf && this.state() === 'ready' && page !== this.current()) this.go(page, false); });
    });
    effect(() => {
      const focus = this.focus();
      if (focus) untracked(() => this.applyFocus(focus));
    });
  }

  ngOnDestroy() {
    this.generation++;
    this.release();
  }

  reload() { void this.load(this.src()); }

  /** Encuadra la hoja completa. */
  reset() { this.glide(1, 0.5, 0.5); }

  step(direction: 1 | -1) {
    this.zoomAround(direction > 0 ? 1.5 : 1 / 1.5, this.stageW / 2, (this.stageH - INSET.bottom + INSET.top) / 2, true);
  }

  go(page: number, announce = true) {
    const pdf = this.pdf;
    if (!pdf || page < 1 || page > pdf.numPages || page === this.current()) return;
    const token = this.generation;
    this.state.set('loading');
    this.open(page, token).then(() => { if (announce && token === this.generation) this.pageChange.emit(page); })
      .catch(() => { if (token === this.generation) this.state.set('error'); });
  }

  pick(mark: PlanMark) {
    if (!this.moved) this.markClick.emit(mark);
  }

  onDouble(event: MouseEvent) {
    if ((event.target as HTMLElement).closest('.tools, .note, .mark')) return;
    const point = this.local(event);
    this.zoomAround(event.shiftKey ? 0.5 : 2, point.x, point.y, true);
  }

  onKey(event: KeyboardEvent) {
    if (this.state() !== 'ready' || event.ctrlKey || event.metaKey || event.altKey) return;
    if ((event.target as HTMLElement).closest('.tools')) return;
    const pan = (x: number, y: number) => { this.stop(); this.tx += x; this.ty += y; this.apply(); };
    switch (event.key) {
      case '+': case '=': this.step(1); break;
      case '-': case '_': this.step(-1); break;
      case '0': this.reset(); break;
      case 'ArrowLeft': pan(90, 0); break;
      case 'ArrowRight': pan(-90, 0); break;
      case 'ArrowUp': pan(0, 90); break;
      case 'ArrowDown': pan(0, -90); break;
      case 'PageDown': this.go(this.current() + 1); break;
      case 'PageUp': this.go(this.current() - 1); break;
      default: return;
    }
    event.preventDefault();
  }

  private get scale() { return this.fit * this.zoom; }

  private get area() {
    return { width: Math.max(1, this.stageW - INSET.left - INSET.right), height: Math.max(1, this.stageH - INSET.top - INSET.bottom) };
  }

  private local(event: { clientX: number; clientY: number }) {
    const rect = this.stageRef()!.nativeElement.getBoundingClientRect();
    return { x: event.clientX - rect.left, y: event.clientY - rect.top };
  }

  private async load(src: string) {
    const token = ++this.generation;
    this.release();
    this.state.set('loading');
    try {
      const lib = await pdfjs();
      if (token !== this.generation) return;
      const assets = new URL('pdfjs/', document.baseURI).href;
      const task = lib.getDocument({
        url: src, cMapUrl: assets + 'cmaps/', cMapPacked: true, standardFontDataUrl: assets + 'standard_fonts/',
        wasmUrl: assets + 'wasm/', iccUrl: assets + 'iccs/'
      });
      this.loadingTask = task;
      const pdf = await task.promise;
      if (token !== this.generation) return;
      this.pdf = pdf;
      this.pages.set(pdf.numPages);
      await this.open(clamp(untracked(this.page), 1, pdf.numPages), token);
    } catch {
      if (token !== this.generation) return;
      this.state.set('error');
      this.failed.emit();
    }
  }

  private async open(number: number, token: number) {
    const pdf = this.pdf;
    if (!pdf) return;
    this.cancelRenders();
    const proxy = await pdf.getPage(number);
    if (token !== this.generation) return;
    this.proxy?.cleanup();
    this.proxy = proxy;
    const viewport = proxy.getViewport({ scale: 1 });
    this.pageW = viewport.width;
    this.pageH = viewport.height;
    this.current.set(number);
    this.clearCanvases();
    this.measure();
    this.zoom = 1;
    this.center(0.5, 0.5);
    await this.renderBase();
    if (token !== this.generation) return;
    this.state.set('ready');
    const focus = this.pendingFocus;
    this.pendingFocus = null;
    if (focus) this.applyFocus(focus);
  }

  private release() {
    this.stop();
    clearTimeout(this.renderTimer);
    this.cancelRenders();
    this.clearCanvases();
    this.proxy = null;
    this.pdf = null;
    const task = this.loadingTask;
    this.loadingTask = null;
    if (task) void task.destroy().catch(() => undefined);
  }

  private cancelRenders() {
    this.baseTask?.cancel();
    this.baseTask = null;
    this.detailTask?.cancel();
    this.detailTask = null;
  }

  private clearCanvases() {
    this.discard(this.baseCanvas);
    this.discard(this.detailCanvas);
    this.baseCanvas = this.detailCanvas = null;
    this.baseScale = 0;
  }

  private discard(canvas: HTMLCanvasElement | null) {
    if (!canvas) return;
    canvas.remove();
    canvas.width = canvas.height = 0;
  }

  private measure() {
    const stage = this.stageRef()?.nativeElement;
    if (!stage) return;
    this.stageW = stage.clientWidth;
    this.stageH = stage.clientHeight;
    const area = this.area;
    this.fit = this.pageW ? Math.min(area.width / this.pageW, area.height / this.pageH) : 1;
  }

  private onResize() {
    if (!this.proxy) return;
    const scale = this.scale;
    const fitted = this.zoom <= 1.001;
    const point = this.centerPoint();
    this.measure();
    this.zoom = fitted ? 1 : clamp(scale / this.fit, 1, MAX_ZOOM);
    this.center(point.x, point.y);
  }

  /** Punto de la hoja (de 0 a 1) que queda en el centro del área útil. */
  private centerPoint() {
    const width = this.pageW * this.scale;
    const height = this.pageH * this.scale;
    const area = this.area;
    return {
      x: width ? (INSET.left + area.width / 2 - this.tx) / width : 0.5,
      y: height ? (INSET.top + area.height / 2 - this.ty) / height : 0.5
    };
  }

  private center(x: number, y: number) {
    const area = this.area;
    this.tx = INSET.left + area.width / 2 - x * this.pageW * this.scale;
    this.ty = INSET.top + area.height / 2 - y * this.pageH * this.scale;
    this.apply();
  }

  /** Limita el desplazamiento, coloca la hoja y programa el redibujado. */
  private apply() {
    const sheet = this.sheetRef()?.nativeElement;
    if (!sheet) return;
    const width = this.pageW * this.scale;
    const height = this.pageH * this.scale;
    const area = this.area;
    this.tx = width <= area.width ? INSET.left + (area.width - width) / 2 : clamp(this.tx, this.stageW - INSET.right - width, INSET.left);
    this.ty = height <= area.height ? INSET.top + (area.height - height) / 2 : clamp(this.ty, this.stageH - INSET.bottom - height, INSET.top);
    sheet.style.width = width + 'px';
    sheet.style.height = height + 'px';
    sheet.style.transform = `translate(${Math.round(this.tx)}px, ${Math.round(this.ty)}px)`;
    this.zoomLabel.set(Math.round(this.zoom * 100));
    clearTimeout(this.renderTimer);
    this.renderTimer = setTimeout(() => void this.render(), 140);
  }

  private stop() { cancelAnimationFrame(this.frame); }

  private animate(draw: (progress: number) => void) {
    this.stop();
    if (matchMedia('(prefers-reduced-motion: reduce)').matches) { draw(1); return; }
    const start = performance.now();
    const tick = (now: number) => {
      const elapsed = Math.min(1, (now - start) / 260);
      draw(1 - Math.pow(1 - elapsed, 4));
      if (elapsed < 1) this.frame = requestAnimationFrame(tick);
    };
    this.frame = requestAnimationFrame(tick);
  }

  /** Acerca o aleja manteniendo fijo el punto de la pantalla indicado. */
  private zoomAround(factor: number, x: number, y: number, smooth = false) {
    const from = this.zoom;
    const to = clamp(from * factor, 1, MAX_ZOOM);
    if (to === from) return;
    const tx = this.tx;
    const ty = this.ty;
    const draw = (progress: number) => {
      const zoom = from * Math.pow(to / from, progress);
      this.zoom = zoom;
      this.tx = x - (x - tx) * zoom / from;
      this.ty = y - (y - ty) * zoom / from;
      this.apply();
    };
    if (smooth) this.animate(draw); else { this.stop(); draw(1); }
  }

  /** Lleva la vista con suavidad a un zoom y a un punto central de la hoja. */
  private glide(zoom: number, x: number, y: number) {
    const from = this.zoom;
    const to = clamp(zoom, 1, MAX_ZOOM);
    const start = this.centerPoint();
    this.animate(progress => {
      this.zoom = from * Math.pow(to / from, progress);
      this.center(start.x + (x - start.x) * progress, start.y + (y - start.y) * progress);
    });
  }

  private applyFocus(focus: PlanFocus) {
    if (this.state() !== 'ready') { this.pendingFocus = focus; return; }
    const ids = new Set(focus.ids);
    const targets = this.marks().filter(mark => ids.has(mark.id) && mark.box.length === 4);
    if (!targets.length) return;
    const page = targets.some(mark => mark.page === this.current()) ? this.current() : targets[0].page;
    if (page !== this.current()) { this.pendingFocus = focus; this.go(page); return; }
    const boxes = targets.filter(mark => mark.page === page).map(mark => mark.box);
    const x0 = Math.min(...boxes.map(box => box[0]));
    const y0 = Math.min(...boxes.map(box => box[1]));
    const x1 = Math.max(...boxes.map(box => box[2]));
    const y1 = Math.max(...boxes.map(box => box[3]));
    const area = this.area;
    const wanted = Math.min(0.42 * area.width / Math.max(1, (x1 - x0) * this.pageW), 0.42 * area.height / Math.max(1, (y1 - y0) * this.pageH));
    this.showMarks.set(true);
    this.glide(clamp(wanted / this.fit, 1, 8), (x0 + x1) / 2, (y0 + y1) / 2);
  }

  private onWheel(event: WheelEvent) {
    if (this.state() !== 'ready' || (event.target as HTMLElement).closest('.tools')) return;
    event.preventDefault();
    const unit = event.deltaMode === 1 ? 32 : event.deltaMode === 2 ? 400 : 1;
    const factor = Math.exp(clamp(-event.deltaY * unit * (event.ctrlKey ? 0.012 : 0.0018), -0.4, 0.4));
    const point = this.local(event);
    this.zoomAround(factor, point.x, point.y);
  }

  private onPointerDown(event: PointerEvent) {
    if (this.state() !== 'ready' || (event.pointerType === 'mouse' && event.button !== 0)) return;
    if ((event.target as HTMLElement).closest('.tools, .note')) return;
    this.stop();
    this.moved = false;
    this.pointers.set(event.pointerId, { x: event.clientX, y: event.clientY });
    this.pinch = 0;
    this.drag = this.pointers.size === 1 ? { x: event.clientX, y: event.clientY, tx: this.tx, ty: this.ty } : null;
  }

  private onPointerMove(event: PointerEvent) {
    const pointer = this.pointers.get(event.pointerId);
    if (!pointer) return;
    pointer.x = event.clientX;
    pointer.y = event.clientY;
    if (this.pointers.size === 2) {
      const [a, b] = [...this.pointers.values()];
      const distance = Math.hypot(a.x - b.x, a.y - b.y);
      const middle = this.local({ clientX: (a.x + b.x) / 2, clientY: (a.y + b.y) / 2 });
      if (this.pinch) this.zoomAround(distance / this.pinch, middle.x, middle.y);
      this.pinch = distance;
      this.moved = true;
      return;
    }
    const drag = this.drag;
    if (!drag) return;
    const dx = event.clientX - drag.x;
    const dy = event.clientY - drag.y;
    if (!this.moved) {
      if (Math.hypot(dx, dy) < 4) return;
      this.moved = true;
      this.dragging.set(true);
      this.stageRef()?.nativeElement.setPointerCapture(event.pointerId);
    }
    this.tx = drag.tx + dx;
    this.ty = drag.ty + dy;
    this.apply();
  }

  private onPointerUp(event: PointerEvent) {
    if (!this.pointers.delete(event.pointerId)) return;
    this.pinch = 0;
    const rest = [...this.pointers.values()][0];
    this.drag = rest ? { x: rest.x, y: rest.y, tx: this.tx, ty: this.ty } : null;
    if (!rest) {
      this.dragging.set(false);
      // El clic que sigue a un arrastre no debe seleccionar una marca.
      setTimeout(() => { this.moved = false; });
    }
  }

  private pixelRatio() { return Math.min(window.devicePixelRatio || 1, 2); }

  private async render() {
    try {
      if (await this.renderBase()) await this.renderDetail();
    } catch { /* Se conserva el último dibujo válido. */ }
  }

  private async renderBase(): Promise<boolean> {
    const proxy = this.proxy;
    const layers = this.layersRef()?.nativeElement;
    if (!proxy || !layers || !this.stageW || !this.stageH) return false;
    const limit = Math.sqrt(BASE_PIXELS / (this.pageW * this.pageH));
    const target = Math.min(this.scale * this.pixelRatio(), limit);
    if (this.baseCanvas && Math.abs(target / this.baseScale - 1) < 0.04) return true;
    this.baseTask?.cancel();
    const viewport = proxy.getViewport({ scale: target });
    const canvas = document.createElement('canvas');
    canvas.width = Math.ceil(viewport.width);
    canvas.height = Math.ceil(viewport.height);
    const task = proxy.render({ canvas, viewport });
    this.baseTask = task;
    try {
      await task.promise;
    } catch (error) {
      if (this.baseTask !== task) return false;
      this.baseTask = null;
      throw error;
    }
    if (this.baseTask !== task) return false;
    this.baseTask = null;
    canvas.style.cssText = 'position:absolute;inset:0;display:block;width:100%;height:100%';
    layers.prepend(canvas);
    this.discard(this.baseCanvas);
    this.baseCanvas = canvas;
    this.baseScale = target;
    return true;
  }

  private async renderDetail() {
    const proxy = this.proxy;
    const layers = this.layersRef()?.nativeElement;
    if (!proxy || !layers) return;
    let ratio = this.pixelRatio();
    if (this.scale * ratio <= this.baseScale * 1.08) {
      this.detailTask?.cancel();
      this.detailTask = null;
      this.discard(this.detailCanvas);
      this.detailCanvas = null;
      return;
    }
    const width = this.pageW * this.scale;
    const height = this.pageH * this.scale;
    const region = (margin: number) => {
      const left = Math.max(0, Math.floor(-this.tx - this.stageW * margin));
      const top = Math.max(0, Math.floor(-this.ty - this.stageH * margin));
      return { left, top, width: Math.min(width, this.stageW - this.tx + this.stageW * margin) - left,
        height: Math.min(height, this.stageH - this.ty + this.stageH * margin) - top };
    };
    let visible = region(0.3);
    if (visible.width * visible.height * ratio * ratio > DETAIL_PIXELS) visible = region(0);
    if (visible.width < 1 || visible.height < 1) return;
    ratio = Math.min(ratio, Math.sqrt(DETAIL_PIXELS / (visible.width * visible.height)));
    this.detailTask?.cancel();
    const viewport = proxy.getViewport({ scale: this.scale * ratio, offsetX: -visible.left * ratio, offsetY: -visible.top * ratio });
    const canvas = document.createElement('canvas');
    canvas.width = Math.ceil(visible.width * ratio);
    canvas.height = Math.ceil(visible.height * ratio);
    const task = proxy.render({ canvas, viewport });
    this.detailTask = task;
    try {
      await task.promise;
    } catch {
      if (this.detailTask === task) this.detailTask = null;
      return;
    }
    if (this.detailTask !== task) return;
    this.detailTask = null;
    canvas.style.cssText = `position:absolute;display:block;left:${visible.left / width * 100}%;top:${visible.top / height * 100}%;` +
      `width:${canvas.width / ratio / width * 100}%;height:${canvas.height / ratio / height * 100}%`;
    layers.append(canvas);
    this.discard(this.detailCanvas);
    this.detailCanvas = canvas;
  }
}
