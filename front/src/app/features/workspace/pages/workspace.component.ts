import { Component, computed, DestroyRef, effect, HostListener, inject, signal, untracked } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { DatePipe, NgTemplateOutlet } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { Api } from '../../../core/services/api.service';
import type { AnalysisResult, BimGroup, ChatSource, Finding, IfcOutput, Repair, VersionChange, VersionComparison,
  VersionReview } from '../../../core/services/api.service';
import type { AccountPage, Profile, UserRole, WhatsappRecipient } from '../../../core/models/user.model';
import type { Project, ProjectRole, Member } from '../../../core/models/project.model';
import type { Plan, Revision } from '../../../core/models/plan.model';
import type { Comment } from '../../../core/models/comment.model';
import { AuthService } from '../../../core/auth/auth.service';
import type { WorkspaceData } from '../models/workspace.model';
import { Icon } from '../../../shared/icon.component';
import { PlanViewer } from '../components/plan-viewer.component';
import type { PlanFocus, PlanMark } from '../components/plan-viewer.component';

interface ChatMessage { role: string; text: string; sources?: ChatSource[] }
interface Preview { id: string; label: string; src: string; remote: boolean }
/** Hallazgo o corrección tal como se lista junto al plano. */
interface ReviewCard {
  id: string;
  kind: 'discrepancy' | 'review' | 'repair';
  title: string;
  subject: string;
  text: string;
  chip: string;
  changed: string[];
  evidence: string[];
}
/** Una aparición de una válvula en el dibujo, candidata a exportarse al IFC. */
interface ValveRow { id: string; tag: string; order: string; service: string; suggested: string; box: number[] | null }

const RULES: Record<string, string> = {
  legend_review: 'Leyenda por confirmar',
  tag_difference: 'Etiqueta distinta entre lista y dibujo',
  tag_presence: 'Etiqueta presente en un solo lugar',
  ocr_without_symbol: 'Texto sin símbolo asociado',
  unconfirmed_location: 'Ubicación sin confirmar'
};
const REGIONS: Record<string, string> = {
  title: 'Viñeta', revisions: 'Revisiones', notes: 'Notas', line_list: 'Lista de líneas', tie_ins: 'Tie-ins',
  valve_list: 'Lista de válvulas', legend: 'Leyenda', equipment_header: 'Datos de equipos', graphics: 'Dibujo',
  ocr_candidate: 'Texto detectado'
};
const BLOCKS: Record<string, string> = {
  incomplete_source: 'la viñeta del plano está incompleta',
  incomplete_regions: 'hay zonas de la hoja sin leer',
  source_findings: 'tiene hallazgos por confirmar',
  ambiguous_rows: 'no tiene una fila única en la lista',
  count_mismatch: 'la cantidad del dibujo no coincide con la lista',
  duplicate_evidence: 'comparte evidencia con otra válvula',
  missing_evidence: 'falta ubicar su evidencia en la hoja',
  unverified_row: 'su fila de la lista no está verificada',
  ids_missing: 'faltan propiedades obligatorias',
  ambiguous_legend: 'la leyenda es ambigua',
  missing_legend: 'no aparece en la leyenda',
  legend_conflict: 'contradice la leyenda',
  symbol_unverified: 'falta proponer su símbolo',
  ids_length: 'una propiedad supera el largo permitido'
};
const ASSET_CODE = /^[a-zA-Z0-9][a-zA-Z0-9._/-]{0,99}$/;
const RUNNING = ['submitting', 'queued', 'running', 'archiving', 'retrying'];
const COMPARED: Record<VersionComparison['status'], { label: string; tone: string }> = {
  changed: { label: 'Con cambios', tone: 'ai' },
  uncertain: { label: 'Por verificar', tone: 'warn' },
  unchanged: { label: 'Sin cambios', tone: 'ok' },
  identical: { label: 'Mismo archivo', tone: 'warn' }
};
const CHANGE_KINDS: Record<VersionChange['kind'], { label: string; icon: string }> = {
  added: { label: 'Nuevo', icon: 'plus' },
  removed: { label: 'Eliminado', icon: 'minus' },
  modified: { label: 'Modificado', icon: 'square-pen' }
};
/** Primera línea del comentario que deja la revisión de una versión. La escribe el backend. */
const HESTIA_NOTE = /^Hestia · [^\n]*\n/;

@Component({
  selector: 'app-workspace',
  imports: [FormsModule, DatePipe, NgTemplateOutlet, RouterLink, Icon, PlanViewer],
  templateUrl: './workspace.component.html'
})
export class Workspace {
  private api = inject(Api);
  private auth = inject(AuthService);
  private router = inject(Router);
  private route = inject(ActivatedRoute);
  private destroyRef = inject(DestroyRef);
  user = this.auth.profile;
  projects = signal<Project[]>([]);
  project = signal<Project | null>(null);
  plans = signal<Plan[]>([]);
  selected = signal<Plan | null>(null);
  revisions = signal<Revision[]>([]);
  comments = signal<Comment[]>([]);
  members = signal<Member[]>([]);
  userPage = signal<AccountPage>({ content: [], page: 0, size: 25, totalElements: 0, totalPages: 0 });
  users = computed(() => this.userPage().content);
  userSearch = signal('');
  userRoleFilter = signal<'all' | 'admin' | 'member'>('all');
  userStatusFilter = signal<'all' | 'active' | 'inactive'>('all');
  userPageSize = signal(25);
  userListLoading = signal(false);
  private userSearchTimer: ReturnType<typeof setTimeout> | null = null;
  private userRequestId = 0;
  favorites = signal<Plan[]>([]);
  messages = signal<ChatMessage[]>([]);
  chatOpen = signal(false);
  chatPickerOpen = signal(false);
  chatPlan = signal<Plan | null>(null);
  chatVersion = signal<Revision | null>(null);
  chatPage = signal(1);
  analysis = signal<import('../../../core/services/api.service').AnalysisStatus | null>(null);
  processing = signal(false);
  canAnalyze = computed(() => this.projects().some(p => p.id === this.chatPlan()?.projectId && p.canEditDocuments));
  canAsk = computed(() => {
    const state = this.analysis();
    return !!state && ['completed', 'partial'].includes(state.state) &&
      !!state.progress?.pages.some(p => p.number === this.chatPage() && p.status === 'completed');
  });
  private focusTag?: string;
  private analysisRefresh = signal(0);
  chatStatus = signal<'checking' | 'unconfigured' | 'ready' | 'unavailable' | 'error'>('checking');
  chatSending = signal(false);
  chatError = signal('');
  busy = signal(false);
  navigating = computed(() => this.router.currentNavigation() !== null);
  loadingLabel = signal('Procesando…');
  uploadProgress = signal<number | null>(null);
  uploadingFilename = signal('');
  pdfRevisions = computed(() => this.revisions().filter(revision => this.isPdf(revision)));
  error = signal('');
  notice = signal('');
  screen = signal<'project' | 'users'>('project');
  newMenu = signal(false);
  fileMenu = signal<string | null>(null);
  railMenu = signal<'projects' | 'favorites' | null>(null);
  homeTab = signal<'projects' | 'favorites'>('projects');
  projectTab = signal<'content' | 'members'>('content');
  usersTab = signal<'accounts' | 'create'>('accounts');
  planTab = signal<'summary' | 'versions'>('summary');
  dialog = signal<'project' | 'folder' | 'upload' | 'share' | 'publish' | 'versions' | 'history' | 'delete' | 'delete-project' | 'edit-folder' | null>(null);
  dialogPlan = signal<Plan | null>(null);
  dialogProject = signal<Project | null>(null);
  menuVersions = signal<Revision[]>([]);
  creationName = '';
  creationDescription = '';
  destinationId = '';
  initialFile: File | null = null;
  uploadMode: 'new' | 'version' = 'new';
  analyzeUpload = false;
  analyzeRevision = false;
  uploadPlanId = '';
  uploadVersionMessage = '';
  // Revisión previa: Hestia compara el PDF propuesto con la versión vigente antes de crear la versión.
  reviewRevision = false;
  reviewUpload = false;
  review = signal<VersionReview | null>(null);
  reviewLoaded = signal(false);
  reviewError = signal('');
  reviewObservation = signal('');
  baseAnalyzed = signal<boolean | null>(null);
  private reviewRefresh = signal(0);
  private reviewPlan = '';
  showAllChanges = signal(false);
  reviewRunning = computed(() => RUNNING.includes(this.review()?.state ?? ''));
  reviewBase = computed(() => this.revisions().find(revision => revision.id === this.review()?.baseVersionId) ?? null);
  reviewStatus = computed(() => {
    const comparison = this.review()?.comparison;
    return comparison ? COMPARED[comparison.status] ?? null : null;
  });
  reviewRevisions = computed(() => {
    const comparison = this.review()?.comparison;
    const before = comparison?.previous.revision;
    const after = comparison?.current.revision;
    if (!before && !after) return '';
    return before === after ? 'Revisión ' + after : 'Revisión ' + (before || 'sin dato') + ' → ' + (after || 'sin dato');
  });
  reviewGroups = computed(() => {
    const comparison = this.review()?.comparison;
    if (!comparison) return [];
    const many = comparison.previous.sheets > 1 || comparison.current.sheets > 1;
    const groups = new Map<string, { title: string; items: VersionChange[] }>();
    for (const change of this.showAllChanges() ? comparison.changes : comparison.changes.slice(0, 8)) {
      const name = comparison.sections?.[change.section] ?? change.section.replaceAll('_', ' ');
      const title = many && change.section !== 'sheets' ? 'Hoja ' + change.page + ' · ' + name : name;
      const group = groups.get(title) ?? { title, items: [] };
      group.items.push(change);
      groups.set(title, group);
    }
    return [...groups.values()];
  });
  readonly changeKinds = CHANGE_KINDS;
  uploadPlans = signal<Plan[]>([]);
  uploadPlansLoading = signal(false);
  uploadPlansError = signal('');
  private uploadPlansRequest = 0;
  shareLink = '';
  shareUsername = '';
  shareRole: ProjectRole = 'STAKEHOLDER';
  whatsappMode: 'user' | 'role' = 'user';
  whatsappQuery = '';
  whatsappRole: UserRole = 'ENGINEER';
  whatsappRecipients = signal<WhatsappRecipient[]>([]);
  whatsappLoading = signal(false);
  whatsappSearched = signal(false);
  whatsappError = signal('');
  whatsappConfigured = signal<boolean | null>(null);
  whatsappStatusError = signal('');
  whatsappSent = signal<Set<string>>(new Set());
  whatsappFailures = signal<Record<string, string>>({});
  whatsappPending = computed(() => this.whatsappRecipients().filter(recipient =>
    recipient.status === 'READY' && !this.whatsappSent().has(recipient.id)));
  private whatsappRequest = 0;
  filter = signal('');
  roots = computed(() => this.projects().filter(p => !p.parentId));
  standaloneSubprojects = computed(() => this.projects().filter(p => p.parentId && !this.roots().some(r => r.id === p.parentId)));
  isFavorite = computed(() => this.favorites().some(p => p.id === this.selected()?.id));
  parentProject = computed(() => this.projects().find(p => p.id === this.project()?.parentId) ?? null);
  folderTargets = computed(() => this.roots().filter(p => p.canManage));
  uploadTargets = computed(() => this.projects().filter(p => p.parentId && p.canEditDocuments));
  visibleProjects = computed(() => {
    const current = this.project();
    const entries = current ? this.children(current.id) : [...this.roots(), ...this.standaloneSubprojects()];
    const query = this.filter().trim().toLowerCase();
    return entries.filter(p => !query || p.name.toLowerCase().includes(query));
  });
  visiblePlans = computed(() => {
    const query = this.filter().trim().toLowerCase();
    return this.plans().filter(p => !query || p.name.toLowerCase().includes(query));
  });
  canCreate = computed(() => !!this.user()?.administrator || this.folderTargets().length > 0 || this.uploadTargets().length > 0);

  readonly roles: { value: ProjectRole; label: string }[] = [
    { value: 'RESPONSIBLE', label: 'Responsable' },
    { value: 'ENGINEER', label: 'Ingeniero / editor' },
    { value: 'SUPERVISOR', label: 'Supervisor / revisor' },
    { value: 'FIELD', label: 'Terreno' },
    { value: 'STAKEHOLDER', label: 'Stakeholder' }
  ];

  newUsername = '';
  newEmail = '';
  newPhone = '';
  newPassword = '';
  newUserRole: UserRole = 'ENGINEER';
  editingUser = signal<Profile | null>(null);
  editUsername = '';
  editEmail = '';
  editPhone = '';
  editPassword = '';
  memberName = '';
  memberRole: ProjectRole = 'ENGINEER';
  planName = '';
  planDescription = '';
  revisionMessage = '';
  file: File | null = null;
  question = '';
  commentText = '';
  commentRevision = '';
  compareLeft = '';
  compareRight = '';
  previews = signal<Preview[]>([]);
  viewedVersionId = signal('');
  previewLoading = signal(false);
  previewError = signal('');
  viewerOpen = signal(false);
  private objectUrls: string[] = [];
  private previewRequest = 0;
  private previewExpiryTimer: ReturnType<typeof setTimeout> | null = null;
  private previewVersionIds: string[] = [];
  previewExpired = signal(false);

  // Análisis de la versión que se está viendo: hallazgos, marcas sobre el plano e IFC.
  viewerTab = signal<'findings' | 'chat' | 'ifc'>('findings');
  result = signal<AnalysisResult | null>(null);
  resultState = signal<'idle' | 'loading' | 'error'>('idle');
  private resultKey = '';
  activeItem = signal('');
  activeMarks = signal<string[]>([]);
  viewerFocus = signal<PlanFocus | null>(null);
  private focusNonce = 0;
  showAllRepairs = signal(false);
  ifcPicks = signal<Record<string, { checked: boolean; asset: string }>>({});
  ifcBusy = signal(false);
  ifcError = signal('');
  ifcOutput = signal<IfcOutput | null>(null);
  bcfBusy = signal(false);
  canExport = computed(() => !!this.project()?.canEditDocuments);
  comparing = computed(() => this.previews().length > 1 || (this.viewerOpen() && !this.viewedVersionId()));
  analysisLabel = computed(() => {
    const job = this.analysis();
    if (!job || this.chatPlan()?.id !== this.selected()?.id) return '—';
    if (job.state === 'not_started') return 'Sin analizar';
    if (job.state === 'completed') return 'Completado';
    if (job.state === 'partial') return 'Parcial';
    return RUNNING.includes(job.state) ? 'En proceso · ' + (job.progress?.progress ?? 0) + ' %' : 'Con error';
  });
  gateTitle = computed(() => {
    const state = this.analysis()?.state ?? '';
    if (state === 'not_started') return 'Esta versión aún no se ha analizado';
    if (state === 'completed' || state === 'partial') return 'Esta hoja no tiene una lectura disponible';
    return RUNNING.includes(state) ? 'Hestia está leyendo el plano' : 'El análisis no terminó';
  });
  sheet = computed(() => this.result()?.document.pages.find(page => page.page === this.chatPage())?.result ?? null);
  private evidence = computed(() => new Map((this.sheet()?.evidence ?? []).map(item => [item.id, item] as const)));
  sheetFacts = computed(() => {
    const title = this.sheet()?.title ?? {};
    const facts: { label: string; value: string }[] = [];
    for (const [label, key] of [['Plano', 'drawing_number'], ['Revisión', 'revision'], ['Hoja', 'sheet'], ['Fecha', 'date']]) {
      const value = title[key];
      if (value) facts.push({ label, value });
    }
    return facts;
  });
  pendingCards = computed<ReviewCard[]>(() => {
    const review = this.sheet()?.review;
    return [
      ...(review?.discrepancies ?? []).map(finding => this.findingCard(finding, 'discrepancy')),
      ...(review?.readings_to_review ?? []).map(finding => this.findingCard(finding, 'review'))
    ];
  });
  repairCards = computed<ReviewCard[]>(() => {
    const review = this.sheet()?.review;
    return [
      ...(review?.resolved_by_opus ?? []).map(finding => this.findingCard(finding, 'repair')),
      ...(review?.repairs ?? []).map((repair, index) => this.repairCard(repair, index))
    ];
  });
  shownRepairs = computed(() => this.showAllRepairs() ? this.repairCards() : this.repairCards().slice(0, 4));
  private groups = computed<BimGroup[]>(() => {
    const pages = this.result()?.preview?.pages ?? [];
    const page = pages.find(item => item.source?.page === this.chatPage()) ?? (pages.length === 1 ? pages[0] : undefined);
    return page?.groups ?? [];
  });
  valveRows = computed<ValveRow[]>(() => {
    const rows: ValveRow[] = [];
    const used = new Set<string>();
    for (const group of this.groups()) {
      if (group.status === 'blocked' || group.missing_properties?.length) continue;
      const sightings = group.sightings ?? [];
      sightings.forEach((sighting, index) => {
        if (used.has(sighting.evidence_id)) return;
        used.add(sighting.evidence_id);
        const code = group.tag.replace(/[^a-zA-Z0-9._/-]+/g, '').replace(/^[^a-zA-Z0-9]+/, '').toUpperCase();
        rows.push({
          id: sighting.evidence_id, tag: group.tag,
          order: sightings.length > 1 ? 'Aparición ' + (index + 1) + ' de ' + sightings.length : 'Aparición única',
          service: group.proposal?.PL260_PID?.['SourceFunction'] ?? '',
          suggested: (sightings.length > 1 ? code + '-' + (index + 1) : code).slice(0, 100),
          box: this.evidence().get(sighting.evidence_id)?.pdf_bbox ?? sighting.bbox ?? null
        });
      });
    }
    return rows;
  });
  blockedGroups = computed(() => this.groups().filter(group => group.status === 'blocked' || !!group.missing_properties?.length)
    .map(group => ({
      tag: group.tag,
      reasons: [...new Set([...(group.reasons ?? []), ...(group.missing_properties?.length ? ['ids_missing'] : [])])]
        .map(reason => BLOCKS[reason] ?? reason.replaceAll('_', ' ')).join('; ')
    })));
  selectedValves = computed(() => this.valveRows().filter(row => this.ifcPicks()[row.id]?.checked));
  ifcProblem = computed(() => {
    const picks = this.ifcPicks();
    const seen = new Set<string>();
    for (const row of this.selectedValves()) {
      const asset = (picks[row.id]?.asset ?? row.suggested).toUpperCase();
      if (!ASSET_CODE.test(asset)) {
        return 'El código de ' + row.tag + ' debe empezar con una letra o un número y usar solo letras, números, punto, guion, guion bajo o barra.';
      }
      if (seen.has(asset)) return 'El código ' + asset + ' está repetido. Cada válvula necesita un código propio.';
      seen.add(asset);
    }
    return '';
  });
  viewerMarks = computed<PlanMark[]>(() => {
    if (this.comparing() || !this.sheet()) return [];
    const page = this.chatPage();
    const marks = new Map<string, PlanMark>();
    const add = (id: string, kind: PlanMark['kind'], label: string, fallback?: number[] | null) => {
      const box = this.evidence().get(id)?.pdf_bbox ?? fallback;
      if (box?.length === 4 && !marks.has(id)) marks.set(id, { id, page, box, kind, label });
    };
    const tab = this.viewerTab();
    if (tab === 'findings') {
      for (const card of [...this.pendingCards(), ...this.repairCards()]) {
        card.evidence.forEach(id => add(id, card.kind, card.title));
      }
    } else if (tab === 'ifc') {
      for (const row of this.valveRows()) add(row.id, 'valve', row.tag, row.box);
    } else {
      for (const message of this.messages()) {
        for (const source of message.sources ?? []) {
          (source.evidence_ids ?? []).forEach(id => add(id, source.requires_confirmation ? 'discrepancy' : 'source',
            this.evidenceLabel(id) || 'Fuente de la respuesta'));
        }
      }
    }
    return [...marks.values()];
  });

  constructor() {
    effect(() => {
      const plan = this.selected();
      const version = this.viewedVersionId();
      const job = this.analysis();
      const done = !!job && job.versionId === version && (job.state === 'completed' || job.state === 'partial');
      const key = this.viewerOpen() && plan && version && done ? plan.id + '/' + version : '';
      untracked(() => void this.loadResult(key));
    });

    effect(onCleanup => {
      const plan = this.chatPlan();
      const visible = this.selected()?.id === plan?.id ? this.viewedVersionId() : '';
      this.analysisRefresh();
      if (!(this.chatOpen() || this.viewerOpen()) || !plan || this.chatStatus() !== 'ready') return;
      let cancelled = false;
      let timer: ReturnType<typeof setTimeout> | undefined;
      onCleanup(() => { cancelled = true; clearTimeout(timer); });
      this.analysis.set(null);
      this.chatVersion.set(null);
      this.changeChatPage(1);
      const load = async () => {
        try {
          const versions = await this.api.revisions(plan.id);
          if (cancelled) return;
          const revision = visible ? versions.find(r => r.id === visible) :
            versions.filter(r => this.isPdf(r)).sort((a, b) => b.number - a.number)[0];
          if (!revision) { this.chatError.set('Selecciona una versión PDF.'); return; }
          this.chatVersion.set(revision);
          const refresh = async () => {
            try {
              const status = await this.api.analysis(plan.id, revision.id);
              if (cancelled) return;
              this.analysis.set(status);
              if (RUNNING.includes(status.state)) timer = setTimeout(refresh, 3000);
            } catch {
              if (!cancelled) this.chatError.set('No se pudo consultar el análisis. Vuelve a abrir Hestia.');
            }
          };
          await refresh();
        } catch {
          if (!cancelled) this.chatError.set('No se pudieron consultar las versiones del plano.');
        }
      };
      void load();
    });

    effect(onCleanup => {
      const plan = this.selected();
      const owner = plan && this.project()?.canEditDocuments ? plan.id : '';
      const latest = this.revisions().reduce<Revision | null>((top, revision) => !top || revision.number > top.number ? revision : top, null);
      this.reviewRefresh();
      let cancelled = false;
      let timer: ReturnType<typeof setTimeout> | undefined;
      onCleanup(() => { cancelled = true; clearTimeout(timer); });
      untracked(() => {
        if (owner === this.reviewPlan) return;
        this.reviewPlan = owner;
        this.applyReview(null);
        this.reviewLoaded.set(false);
        this.reviewError.set('');
        this.baseAnalyzed.set(null);
      });
      if (!plan || !owner) return;
      const load = async () => {
        try {
          const review = await this.api.versionReview(plan.id);
          if (cancelled) return;
          this.applyReview(review);
          this.reviewLoaded.set(true);
          this.reviewError.set('');
          if (review && RUNNING.includes(review.state)) timer = setTimeout(load, 3000);
        } catch {
          if (cancelled) return;
          this.reviewError.set('No se pudo consultar la versión en revisión.');
          if (untracked(() => this.reviewRunning())) timer = setTimeout(load, 8000);
        }
      };
      void load();
      if (!latest) { this.baseAnalyzed.set(false); return; }
      this.api.analysis(plan.id, latest.id).then(
        status => { if (!cancelled) this.baseAnalyzed.set(status.state === 'completed' || status.state === 'partial'); },
        () => { if (!cancelled) this.baseAnalyzed.set(null); });
    });

    effect(onCleanup => {
      if (!this.notice()) return;
      const timer = setTimeout(() => this.notice.set(''), 5000);
      onCleanup(() => clearTimeout(timer));
    });
    effect(onCleanup => {
      if (!this.error()) return;
      const timer = setTimeout(() => this.error.set(''), 8000);
      onCleanup(() => clearTimeout(timer));
    });
    this.route.data.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(data => {
      this.applyWorkspace(data['workspace'] as WorkspaceData);
    });
    this.destroyRef.onDestroy(() => { this.cancelUserSearch(); this.clearPreviews(); });
  }

  private applyWorkspace(data: WorkspaceData) {
    this.clearDocument();
    this.cancelEditUser();
    this.closeMenus();
    this.closeDialog();
    this.filter.set('');
    this.projectTab.set('content');
    this.planTab.set('summary');
    this.projects.set(data.projects);
    this.favorites.set(data.favorites);
    this.project.set(data.project);
    this.plans.set(data.plans);
    this.members.set(data.members);
    this.cancelUserSearch();
    this.userSearch.set('');
    this.userRoleFilter.set('all');
    this.userStatusFilter.set('all');
    this.userPageSize.set(data.userPage?.size ?? 25);
    this.userPage.set(data.userPage ?? { content: [], page: 0, size: 25, totalElements: 0, totalPages: 0 });
    this.screen.set(data.screen);
    this.memberName = '';
    if (data.plan) {
      this.selected.set(data.plan);
      this.planName = data.plan.name;
      this.planDescription = data.plan.description ?? '';
      this.revisions.set(data.revisions);
      this.comments.set(data.comments);
      const requestedVersion = this.route.snapshot.queryParamMap.get('version');
      const pdfVersions = data.revisions.filter(revision => this.isPdf(revision));
      const version = pdfVersions.find(revision => revision.id === requestedVersion)
        ?? pdfVersions.reduce<Revision | null>((latest, revision) => !latest || revision.number > latest.number ? revision : latest, null);
      if (version) {
        this.attachChatPlan(data.plan);
        this.ensureChatStatus();
        const comparisonId = this.route.snapshot.queryParamMap.get('compare');
        const comparison = pdfVersions.find(revision => revision.id === comparisonId && revision.id !== version.id);
        void this.showVersions(comparison ? [version.id, comparison.id] : [version.id]);
      }
    }
  }

  roleLabel(role: ProjectRole | 'ADMIN') {
    return role === 'ADMIN' ? 'Administrador' : this.roles.find(r => r.value === role)?.label ?? role;
  }

  children(id: string) { return this.projects().filter(p => p.parentId === id); }

  @HostListener('document:click')
  closeMenus() { this.newMenu.set(false); this.fileMenu.set(null); this.railMenu.set(null); }

  toggleRailMenu(event: MouseEvent, menu: 'projects' | 'favorites') {
    event.stopPropagation();
    this.newMenu.set(false);
    this.fileMenu.set(null);
    this.railMenu.update(open => open === menu ? null : menu);
  }

  openFromRail(project: Project) {
    this.closeMenus();
    return this.selectProject(project);
  }

  toggleChat() {
    if (this.chatOpen()) this.chatOpen.set(false);
    else this.openChat();
  }

  @HostListener('document:keydown.escape')
  escape() {
    this.closeMenus();
    if (this.busy()) return;
    if (this.dialog()) this.closeDialog();
    else if (this.viewerOpen()) this.closePreviews();
  }

  toggleNewMenu(event: MouseEvent) {
    event.stopPropagation();
    this.fileMenu.set(null);
    this.railMenu.set(null);
    this.newMenu.update(open => !open);
  }

  toggleFileMenu(event: MouseEvent, plan: Plan) {
    event.stopPropagation();
    this.newMenu.set(false);
    this.railMenu.set(null);
    this.fileMenu.update(id => id === plan.id ? null : plan.id);
  }

  dialogTitle() {
    const target = this.dialogProject();
    switch (this.dialog()) {
      case 'project': return 'Crear proyecto';
      case 'folder': return 'Crear carpeta';
      case 'upload': return 'Subir archivo';
      case 'edit-folder': return 'Editar carpeta';
      case 'delete-project': return target?.parentId ? 'Eliminar carpeta' : 'Eliminar proyecto';
      case 'share': return 'Compartir plano';
      case 'publish': return 'Publicar por WhatsApp';
      case 'history': return 'Historial de cambios';
      case 'versions': return 'Versiones del plano';
      default: return 'Eliminar plano';
    }
  }

  openCreation(kind: 'project' | 'folder' | 'upload') {
    this.closeMenus();
    this.creationName = '';
    this.creationDescription = '';
    this.initialFile = null;
    this.uploadMode = 'new';
    this.analyzeUpload = false;
    this.reviewUpload = false;
    this.uploadPlanId = '';
    this.uploadVersionMessage = '';
    this.uploadPlans.set([]);
    this.uploadPlansError.set('');
    const current = this.project();
    if (kind === 'folder') {
      this.destinationId = this.folderTargets().find(p => p.id === (current?.parentId || current?.id))?.id
        ?? this.folderTargets()[0]?.id ?? '';
    } else if (kind === 'upload') {
      this.destinationId = this.uploadTargets().find(p => p.id === current?.id)?.id
        ?? this.uploadTargets().find(p => p.parentId === current?.id)?.id
        ?? this.uploadTargets()[0]?.id ?? '';
    } else this.destinationId = '';
    this.dialog.set(kind);
  }

  chooseInitialFile(event: Event) {
    this.initialFile = (event.target as HTMLInputElement).files?.[0] ?? null;
    if (this.initialFile) this.creationName = this.initialFile.name.replace(/\.pdf$/i, '').slice(0, 100);
  }

  changeUploadMode(mode: 'new' | 'version') {
    this.uploadMode = mode;
    this.uploadPlanId = '';
    if (mode === 'version') void this.loadUploadPlans();
    else {
      this.uploadPlansRequest++;
      this.uploadPlansLoading.set(false);
    }
  }

  changeUploadDestination(destination: string) {
    this.destinationId = destination;
    this.uploadPlanId = '';
    if (this.uploadMode === 'version') void this.loadUploadPlans();
  }

  async loadUploadPlans() {
    const request = ++this.uploadPlansRequest;
    this.uploadPlans.set([]);
    this.uploadPlansError.set('');
    if (!this.destinationId) {
      this.uploadPlansLoading.set(false);
      return;
    }
    this.uploadPlansLoading.set(true);
    try {
      const plans = await this.api.plans(this.destinationId);
      if (request === this.uploadPlansRequest) this.uploadPlans.set(plans);
    } catch {
      if (request === this.uploadPlansRequest) this.uploadPlansError.set('No se pudieron cargar los planos de la carpeta.');
    } finally {
      if (request === this.uploadPlansRequest) this.uploadPlansLoading.set(false);
    }
  }

  closeDialog() {
    this.clearWhatsappResults();
    this.dialog.set(null);
    this.dialogPlan.set(null);
    this.dialogProject.set(null);
    this.menuVersions.set([]);
    this.initialFile = null;
    this.uploadPlansRequest++;
    this.uploadPlansLoading.set(false);
  }

  submitCreation() {
    const kind = this.dialog();
    const name = this.creationName.trim();
    const description = this.creationDescription.trim();
    const destination = this.destinationId;
    const file = this.initialFile;
    const analyze = this.analyzeUpload;
    const isVersion = kind === 'upload' && this.uploadMode === 'version';
    const review = isVersion && this.reviewUpload;
    const plan = isVersion ? this.uploadPlans().find(item => item.id === this.uploadPlanId && item.projectId === destination) : null;
    const versionMessage = this.uploadVersionMessage.trim();
    if ((!isVersion && !name) || (kind !== 'project' && !destination) || (kind === 'upload' && !file)) return;
    if (isVersion && (!plan || plan.revisionCount >= 5 || !versionMessage || this.uploadPlansLoading())) return;
    if (kind === 'upload' && file && !this.validFile(file)) return;
    return this.run(async () => {
      if (kind === 'upload' && file) {
        this.startUpload(file);
        if (plan && review) {
          await this.api.startVersionReview(plan.id, file, versionMessage, progress => this.uploadProgress.set(progress));
          this.closeDialog();
          await this.router.navigate(['/projects', destination, 'documents', plan.id]);
          this.reviewRefresh.update(n => n + 1);
          this.showReview();
          this.notice.set('Hestia está revisando el PDF. La versión se crea cuando la confirmes.');
          return;
        }
        if (plan) {
          const revision = await this.api.upload(plan.id, file, versionMessage, progress => this.uploadProgress.set(progress));
          this.closeDialog();
          const notice = await this.afterUpload(plan, analyze, revision);
          await this.router.navigate(['/projects', destination, 'documents', plan.id]);
          if (this.selected()?.id === plan.id) {
            this.plans.set(await this.api.plans(destination));
            this.selected.set(this.plans().find(item => item.id === plan.id) ?? plan);
            this.revisions.set(await this.api.revisions(plan.id));
            await this.showVersions([revision.id]);
          }
          this.notice.set(notice);
          return;
        }
        const newPlan = await this.api.uploadDocument(destination, name, description, file, progress => this.uploadProgress.set(progress));
        this.closeDialog();
        const notice = await this.afterUpload(newPlan, analyze);
        await this.router.navigate(['/projects', newPlan.projectId, 'documents', newPlan.id]);
        this.notice.set(notice);
      } else if (kind === 'folder' || kind === 'project') {
        const project = await this.api.createProject(name, description, kind === 'folder' ? destination : undefined);
        this.closeDialog();
        await this.router.navigate(['/projects', project.id]);
        this.notice.set(kind === 'folder' ? 'Carpeta creada.' : 'Proyecto creado.');
      }
    }, kind === 'upload' ? 'Revisa el archivo y sus datos.' : 'Revisa los datos ingresados.',
    kind === 'folder' ? 'Creando carpeta…' : kind === 'project' ? 'Creando proyecto…' : 'Subiendo archivo…');
  }

  private async afterUpload(plan: Plan, analyze: boolean, uploaded?: Revision): Promise<string> {
    if (!analyze) return 'PDF guardado. Pulsa «Analizar PDF» en Hestia para iniciar la lectura.';
    this.processing.set(true);
    try {
      // La primera carga siempre es la versión 1, aunque otro editor suba una posterior.
      const revision = uploaded ?? (await this.api.revisions(plan.id)).find(r => r.number === 1);
      if (!revision) return 'PDF guardado. Abre la versión para iniciar el análisis.';
      await this.api.analyze(plan.id, revision.id);
      this.analysisRefresh.update(n => n + 1);
      return 'PDF guardado. Sigue el avance en Hestia.';
    } catch (error) {
      return error instanceof HttpErrorResponse && error.status === 413
        ? 'PDF guardado. Supera el límite de tamaño del agente.'
        : 'PDF guardado. No se confirmó el inicio del análisis. Consulta Hestia antes de reintentar.';
    } finally {
      this.processing.set(false);
    }
  }

  openShare(plan: Plan, kind: 'share' | 'publish' = 'share') {
    this.closeMenus();
    this.dialogPlan.set(plan);
    this.shareLink = new URL(this.router.serializeUrl(this.router.createUrlTree(['/projects', plan.projectId, 'documents', plan.id])), window.location.origin).href;
    this.shareUsername = '';
    this.shareRole = 'STAKEHOLDER';
    this.whatsappMode = 'user';
    this.whatsappQuery = '';
    this.whatsappRole = 'ENGINEER';
    this.clearWhatsappResults();
    this.whatsappSent.set(new Set());
    this.whatsappFailures.set({});
    this.whatsappConfigured.set(null);
    this.dialog.set(kind);
    if (kind === 'publish') void this.checkWhatsappStatus(plan);
  }

  async checkWhatsappStatus(plan: Plan) {
    this.whatsappConfigured.set(null);
    this.whatsappStatusError.set('');
    try {
      const status = await this.api.whatsappStatus();
      if (this.dialog() === 'publish' && this.dialogPlan()?.id === plan.id) this.whatsappConfigured.set(status.configured);
    } catch (error) {
      if (this.dialog() === 'publish' && this.dialogPlan()?.id === plan.id) {
        this.whatsappConfigured.set(false);
        this.whatsappStatusError.set(error instanceof HttpErrorResponse && error.status === 404
          ? 'La versión del backend no incluye WhatsApp Business. Reinicia el backend actualizado.'
          : 'No se pudo comprobar la conexión con el backend.');
      }
    }
  }

  clearWhatsappResults() {
    this.whatsappRequest++;
    this.whatsappRecipients.set([]);
    this.whatsappLoading.set(false);
    this.whatsappSearched.set(false);
    this.whatsappError.set('');
  }

  async searchWhatsapp() {
    const plan = this.dialogPlan();
    if (!plan) return;
    this.clearWhatsappResults();
    const request = this.whatsappRequest;
    this.whatsappLoading.set(true);
    try {
      const recipients = await this.api.whatsappRecipients(plan.id,
        this.whatsappMode === 'user' ? this.whatsappQuery.trim() : '',
        this.whatsappMode === 'role' ? this.whatsappRole : undefined);
      if (request === this.whatsappRequest) {
        this.whatsappRecipients.set(recipients);
        this.whatsappSearched.set(true);
      }
    } catch {
      if (request === this.whatsappRequest) this.whatsappError.set('No se pudieron consultar los destinatarios.');
    } finally {
      if (request === this.whatsappRequest) this.whatsappLoading.set(false);
    }
  }

  sendWhatsapp(recipients: WhatsappRecipient[]) {
    const plan = this.dialogPlan();
    if (!plan || !this.whatsappConfigured() || this.busy()) return;
    const pending = recipients.filter(recipient => recipient.status === 'READY' && !this.whatsappSent().has(recipient.id));
    if (!pending.length) return;
    if (pending.length > 1 && !window.confirm(`¿Enviar el plano a ${pending.length} usuarios por WhatsApp?`)) return;
    return this.run(async () => {
      let accepted = 0;
      for (const recipient of pending) {
        try {
          await this.api.sendWhatsapp(plan.id, recipient.id);
          this.whatsappSent.update(sent => new Set([...sent, recipient.id]));
          this.whatsappFailures.update(failures => ({ ...failures, [recipient.id]: '' }));
          accepted++;
        } catch (error) {
          const message = error instanceof HttpErrorResponse && typeof error.error?.message === 'string'
            ? error.error.message : 'No se pudo confirmar el envío.';
          this.whatsappFailures.update(failures => ({ ...failures, [recipient.id]: message }));
          if (error instanceof HttpErrorResponse && [401, 403, 503].includes(error.status)) break;
        }
      }
      if (accepted) this.notice.set(`${accepted} ${accepted === 1 ? 'mensaje aceptado' : 'mensajes aceptados'} por WhatsApp.`);
      if (accepted < pending.length) this.error.set(`${pending.length - accepted} envíos sin confirmar. Revisa el resultado de cada destinatario.`);
    }, undefined, 'Enviando por WhatsApp…');
  }

  async copyShare() {
    try {
      await navigator.clipboard.writeText(this.shareLink);
      this.error.set('');
      this.notice.set('Enlace copiado.');
      this.closeDialog();
    } catch { this.error.set('Selecciona y copia el enlace manualmente.'); }
  }

  shareFolderAccess() {
    const plan = this.dialogPlan();
    const username = this.shareUsername.trim();
    if (!plan || !username) return;
    return this.run(async () => {
      await this.api.assignMember(plan.projectId, username, this.shareRole);
      this.closeDialog();
      await this.refreshMembership(plan.projectId);
      this.notice.set('Acceso a la carpeta actualizado.');
    }, 'Comprueba que el nombre de usuario sea válido.');
  }

  showVersionsMenu(plan: Plan, kind: 'versions' | 'history' = 'versions') {
    this.closeMenus();
    this.compareLeft = '';
    this.compareRight = '';
    return this.run(async () => {
      this.menuVersions.set(await this.api.revisions(plan.id));
      this.dialogPlan.set(plan);
      this.dialog.set(kind);
    });
  }

  viewVersion(plan: Plan, revision: Revision) {
    this.closeDialog();
    return this.run(async () => {
      if (!this.isPdf(revision)) { await this.downloadFile(plan.id, revision); return; }
      if (this.selected()?.id === plan.id) {
        await this.showVersions([revision.id]);
        this.focusSection('pdf-viewer');
      } else {
        await this.router.navigate(['/projects', plan.projectId, 'documents', plan.id], { queryParams: { version: revision.id } });
      }
    });
  }

  openPlanSection(plan: Plan, section: 'hestia-chat' | 'new-version') {
    this.closeMenus();
    this.closeDialog();
    if (section === 'hestia-chat') {
      if (this.viewerOpen() && this.selected()?.id !== plan.id) {
        return this.run(async () => { await this.router.navigate(['/projects', plan.projectId, 'documents', plan.id]); });
      }
      this.attachChatPlan(plan);
      this.openChat();
      if (this.viewerOpen()) this.setViewerTab('chat');
      return;
    }
    return this.run(async () => {
      await this.router.navigate(['/projects', plan.projectId, 'documents', plan.id]);
      this.closePreviews();
      this.planTab.set('summary');
      this.focusSection(section);
    });
  }

  private focusSection(id: string) {
    requestAnimationFrame(() => {
      const section = document.getElementById(id);
      section?.scrollIntoView({ behavior: 'smooth', block: 'start' });
      if (id === 'hestia-chat') section?.querySelector('textarea')?.focus({ preventScroll: true });
    });
  }

  downloadLatest(plan: Plan) {
    this.closeMenus();
    return this.run(async () => {
      const latest = (await this.api.revisions(plan.id))[0];
      if (!latest) { this.error.set('El plano todavía no tiene un archivo.'); return; }
      await this.downloadFile(plan.id, latest);
    });
  }

  confirmDeletePlan(plan: Plan) {
    this.closeMenus();
    this.dialogPlan.set(plan);
    this.dialog.set('delete');
  }

  deletePlan() {
    const plan = this.dialogPlan();
    if (!plan) return;
    return this.run(async () => {
      await this.api.deletePlan(plan.id);
      this.closeDialog();
      if (this.selected()?.id === plan.id) await this.router.navigate(['/projects', plan.projectId]);
      this.plans.update(plans => plans.filter(p => p.id !== plan.id));
      this.favorites.update(favorites => favorites.filter(p => p.id !== plan.id));
      this.notice.set('Plano eliminado del repositorio.');
    });
  }

  canDeleteProject(project: Project) {
    return project.parentId ? project.canManage : this.user()?.administrator === true;
  }

  editFolder(folder: Project) {
    if (!folder.parentId || !folder.canManage) return;
    this.closeMenus();
    this.dialogProject.set(folder);
    this.creationName = folder.name;
    this.creationDescription = folder.description ?? '';
    this.dialog.set('edit-folder');
  }

  saveFolder() {
    const folder = this.dialogProject();
    const name = this.creationName.trim();
    if (!folder || !folder.parentId || !folder.canManage || !name) return;
    return this.run(async () => {
      const updated = await this.api.updateProject(folder.id, name, this.creationDescription.trim());
      this.projects.update(projects => projects.map(project => project.id === updated.id ? updated : project));
      if (this.project()?.id === updated.id) {
        this.project.set(updated);
      }
      this.closeDialog();
      this.notice.set('Carpeta actualizada.');
    }, 'Revisa los datos de la carpeta.', 'Guardando carpeta…');
  }

  confirmDeleteProject(project: Project) {
    if (!this.canDeleteProject(project)) return;
    this.closeMenus();
    this.dialogProject.set(project);
    this.dialog.set('delete-project');
  }

  deleteProject() {
    const target = this.dialogProject();
    if (!target || !this.canDeleteProject(target)) return;
    return this.run(async () => {
      await this.api.deleteProject(target.id);
      this.closeDialog();
      const current = this.project();
      if (current?.id === target.id || current?.parentId === target.id) {
        const parentAccessible = this.projects().some(project => project.id === target.parentId);
        await this.router.navigate(parentAccessible ? ['/projects', target.parentId] : ['/projects']);
      } else {
        const [projects, favorites] = await Promise.all([this.api.projects(), this.api.favorites()]);
        this.projects.set(projects);
        this.favorites.set(favorites);
      }
      this.notice.set(target.parentId ? 'Carpeta eliminada.' : 'Proyecto eliminado.');
    }, 'No se pudo eliminar el proyecto.', 'Eliminando…');
  }

  private cancelUserSearch() {
    if (this.userSearchTimer !== null) clearTimeout(this.userSearchTimer);
    this.userSearchTimer = null;
    this.userRequestId++;
    this.userListLoading.set(false);
  }

  changeUserSearch(value: string) {
    this.userSearch.set(value);
    this.cancelUserSearch();
    this.userListLoading.set(true);
    this.userSearchTimer = setTimeout(() => { this.userSearchTimer = null; void this.refreshUsers(0); }, 280);
  }

  changeUserRole(value: 'all' | 'admin' | 'member') {
    this.userRoleFilter.set(value);
    void this.refreshUsers(0);
  }

  changeUserStatus(value: 'all' | 'active' | 'inactive') {
    this.userStatusFilter.set(value);
    void this.refreshUsers(0);
  }

  changeUserPageSize(value: number) {
    this.userPageSize.set(value);
    void this.refreshUsers(0);
  }

  clearUserFilters() {
    this.userSearch.set('');
    this.userRoleFilter.set('all');
    this.userStatusFilter.set('all');
    void this.refreshUsers(0);
  }

  async refreshUsers(page = this.userPage().page) {
    this.cancelUserSearch();
    const request = this.userRequestId;
    this.userListLoading.set(true);
    const role = this.userRoleFilter();
    const status = this.userStatusFilter();
    try {
      const result = await this.api.usersPage(page, this.userPageSize(), this.userSearch().trim(),
        role === 'all' ? null : role === 'admin', status === 'all' ? null : status === 'active');
      if (request !== this.userRequestId || this.screen() !== 'users') return;
      if (result.page > 0 && result.page >= result.totalPages) {
        await this.refreshUsers(Math.max(0, result.totalPages - 1));
      } else {
        this.userPage.set(result);
        if (this.editingUser() && !result.content.some(user => user.id === this.editingUser()?.id)) this.cancelEditUser();
      }
    } catch {
      if (request === this.userRequestId) this.error.set('No se pudo consultar la lista de usuarios.');
    } finally {
      if (request === this.userRequestId) this.userListLoading.set(false);
    }
  }

  private async run(action: () => Promise<void>, badRequestMessage = 'Revisa los datos ingresados.', loadingLabel = 'Procesando…') {
    if (this.busy()) return;
    this.busy.set(true);
    this.loadingLabel.set(loadingLabel);
    this.error.set('');
    this.notice.set('');
    try { await action(); }
    catch (error) {
      if (error instanceof HttpErrorResponse) {
        const errors: Record<number, string> = {
          0: 'No se pudo conectar al backend.',
          400: badRequestMessage,
          401: 'Credenciales incorrectas.',
          403: 'No tienes permisos para realizar esta operación.',
          404: 'El recurso no está disponible o no tienes acceso.',
          409: 'Ya existe un registro con esos datos.',
          413: 'El archivo supera el límite de tamaño permitido por PlanoManager o Supabase.',
          429: 'Demasiadas solicitudes. Inténtalo más tarde.',
          502: 'El servicio externo no está disponible.',
          503: 'El servicio solicitado no está disponible o aún no está configurado.'
        };
        const message = [400, 409, 413, 502].includes(error.status) ? error.error?.message : null;
        this.error.set(typeof message === 'string' && message.trim()
          ? message : errors[error.status] || 'No se pudo completar la operación.');
      } else { this.error.set('Ocurrió un error inesperado.'); }
    } finally { this.busy.set(false); this.uploadProgress.set(null); this.uploadingFilename.set(''); }
  }

  logout() {
    void this.auth.logout();
    this.clearDocument();
    void this.router.navigate(['/login'], { replaceUrl: true });
  }

  private clearPreviews() {
    this.previewRequest++;
    if (this.previewExpiryTimer !== null) clearTimeout(this.previewExpiryTimer);
    this.previewExpiryTimer = null;
    this.previewVersionIds = [];
    this.previewExpired.set(false);
    this.objectUrls.forEach(url => URL.revokeObjectURL(url));
    this.objectUrls = [];
    this.previews.set([]);
    this.viewedVersionId.set('');
    this.viewerOpen.set(false);
    this.previewLoading.set(false);
    this.previewError.set('');
    this.viewerTab.set('findings');
    this.clearSelection();
    this.ifcPicks.set({});
    this.ifcOutput.set(null);
    this.ifcError.set('');
  }

  private clearSelection() {
    this.activeItem.set('');
    this.activeMarks.set([]);
    this.viewerFocus.set(null);
  }

  private clearDocument() {
    this.analyzeRevision = false;
    this.reviewRevision = false;
    this.selected.set(null);
    this.revisions.set([]);
    this.comments.set([]);
    this.file = null;
    this.revisionMessage = '';
    this.commentText = '';
    this.commentRevision = '';
    this.compareLeft = '';
    this.compareRight = '';
    this.planName = '';
    this.planDescription = '';
    this.clearPreviews();
  }

  private async loadProject(project: Project) {
    const [plans, members] = await Promise.all([
      project.parentId ? this.api.plans(project.id) : Promise.resolve([]),
      project.canManage ? this.api.members(project.id) : Promise.resolve([])
    ]);
    this.screen.set('project');
    this.project.set(project);
    this.plans.set(plans);
    this.members.set(members);
    this.memberName = '';
    this.clearDocument();
  }

  selectProject(project: Project) {
    return this.run(async () => { await this.router.navigate(['/projects', project.id]); }, undefined,
      project.parentId ? 'Abriendo carpeta…' : 'Abriendo proyecto…');
  }

  manageUsers() {
    return this.run(async () => {
      await this.router.navigate(['/admin', 'users']);
    });
  }

  createUser() {
    return this.run(async () => {
      await this.api.createUser(this.newUsername.trim(), this.newEmail.trim(), this.newPassword, this.newUserRole, this.newPhone.trim());
      this.newUsername = '';
      this.newEmail = '';
      this.newPhone = '';
      this.newPassword = '';
      this.newUserRole = 'ENGINEER';
      await this.refreshUsers();
      this.notice.set('Usuario creado.');
    }, 'No se pudo crear el usuario. Revisa el nombre de usuario, el correo y la contraseña.');
  }

  toggleUser(profile: Profile) {
    return this.run(async () => {
      await this.api.updateUser(profile.username, { active: !profile.active });
      await this.refreshUsers();
      this.notice.set('Estado del usuario actualizado.');
    });
  }

  startEditUser(profile: Profile) {
    this.editingUser.set(profile);
    this.editUsername = profile.username;
    this.editEmail = profile.email;
    this.editPhone = profile.phone ?? '';
    this.editPassword = '';
  }

  cancelEditUser() {
    this.editingUser.set(null);
    this.editUsername = '';
    this.editEmail = '';
    this.editPhone = '';
    this.editPassword = '';
  }

  saveUser() {
    const editing = this.editingUser();
    if (!editing) return;
    const username = this.editUsername.trim();
    const email = this.editEmail.trim();
    const password = this.editPassword || undefined;
    return this.run(async () => {
      const updated = await this.api.updateUser(editing.username, { username, email, password, phone: this.editPhone.trim() });
      this.cancelEditUser();
      if (editing.id === this.user()?.id && (updated.username !== editing.username || updated.email !== editing.email || password)) {
        this.logout();
        return;
      }
      await this.refreshUsers();
      this.notice.set('Usuario actualizado.');
    }, 'Revisa los datos del usuario.');
  }

  deleteUser(profile: Profile) {
    if (profile.administrator || this.busy()) return;
    if (!window.confirm(`¿Eliminar definitivamente la cuenta ${profile.username}?`)) return;
    return this.run(async () => {
      await this.api.deleteUser(profile.username);
      if (this.editingUser()?.id === profile.id) this.cancelEditUser();
      await this.refreshUsers();
      this.notice.set('Usuario eliminado.');
    });
  }

  assignMember() {
    const project = this.project();
    if (!project) return;
    return this.run(async () => {
      await this.api.assignMember(project.id, this.memberName, this.memberRole);
      this.memberName = '';
      await this.refreshMembership(project.id);
      this.notice.set('Miembro actualizado.');
    });
  }

  removeMember(member: Member) {
    const project = this.project();
    if (!project) return;
    return this.run(async () => {
      await this.api.removeMember(project.id, member.username);
      await this.refreshMembership(project.id);
      this.notice.set('Miembro retirado.');
    });
  }

  private async refreshMembership(projectId: string) {
    this.projects.set(await this.api.projects());
    const project = this.projects().find(p => p.id === projectId);
    this.favorites.set(await this.api.favorites());
    if (project) {
      if (this.selected()) await this.router.navigate(['/projects', project.id]);
      else await this.loadProject(project);
    } else {
      await this.router.navigate(['/projects']);
    }
  }

  selectPlan(plan: Plan) {
    return this.run(async () => {
      if (this.selected()?.id === plan.id) {
        const latest = this.pdfRevisions().reduce<Revision | null>((current, revision) => !current || revision.number > current.number ? revision : current, null);
        if (latest) await this.showVersions([latest.id]);
        else this.error.set('Este plano todavía no tiene una versión PDF.');
        return;
      }
      await this.router.navigate(['/projects', plan.projectId, 'documents', plan.id]);
    });
  }

  openFavorite(plan: Plan) {
    return this.selectPlan(plan);
  }

  updatePlan() {
    const plan = this.selected();
    if (!plan) return;
    return this.run(async () => {
      const updated = await this.api.updatePlan(plan.id, this.planName, this.planDescription);
      this.selected.set(updated);
      this.plans.set(await this.api.plans(plan.projectId));
      this.favorites.set(await this.api.favorites());
      this.notice.set('Metadatos actualizados.');
    });
  }

  toggleFavorite() {
    const plan = this.selected();
    if (!plan) return;
    return this.run(async () => {
      if (this.isFavorite()) await this.api.removeFavorite(plan.id);
      else await this.api.saveFavorite(plan.id);
      this.favorites.set(await this.api.favorites());
    });
  }

  chooseFile(event: Event) {
    this.file = (event.target as HTMLInputElement).files?.[0] ?? null;
  }

  upload(input: HTMLInputElement) {
    const plan = this.selected();
    const file = this.file;
    if (!plan || plan.revisionCount >= 5 || !file || !this.validFile(file)) return;
    if (this.reviewRevision && this.baseAnalyzed()) {
      return this.run(async () => {
        this.startUpload(file);
        const review = await this.api.startVersionReview(plan.id, file, this.revisionMessage, progress => this.uploadProgress.set(progress));
        input.value = '';
        this.file = null;
        this.revisionMessage = '';
        this.reviewRevision = false;
        this.analyzeRevision = false;
        this.applyReview(review);
        this.reviewRefresh.update(n => n + 1);
        this.notice.set('Hestia está revisando el PDF. La versión se crea cuando la confirmes.');
      }, 'Revisa los datos de la versión. El archivo debe ser PDF.', 'Enviando a revisión…');
    }
    return this.run(async () => {
      this.startUpload(file);
      const revision = await this.api.upload(plan.id, file, this.revisionMessage, progress => this.uploadProgress.set(progress));
      input.value = '';
      this.file = null;
      this.revisionMessage = '';
      const notice = await this.afterUpload(plan, this.analyzeRevision, revision);
      this.analyzeRevision = false;
      this.plans.set(await this.api.plans(plan.projectId));
      this.selected.set(this.plans().find(p => p.id === plan.id) ?? plan);
      this.revisions.set(await this.api.revisions(plan.id));
      await this.showVersions([revision.id]);
      this.notice.set(notice);
    }, 'Revisa los datos de la versión. El archivo debe ser PDF.', 'Subiendo versión…');
  }

  private applyReview(review: VersionReview | null) {
    const previous = this.review();
    this.review.set(review);
    // La observación solo se rellena al llegar la comparación, para no pisar lo que la persona edite.
    if (!review || review.id !== previous?.id || review.state !== previous?.state) {
      this.reviewObservation.set(review?.comparison?.observation ?? '');
    }
  }

  reloadReview() { this.reviewRefresh.update(n => n + 1); }

  /** Lleva a la tarjeta donde se confirma o se descarta la versión en revisión. */
  showReview() {
    this.closePreviews();
    this.planTab.set('summary');
    this.focusSection('new-version');
  }

  confirmReview() {
    const plan = this.selected();
    const review = this.review();
    if (!plan || !review || this.reviewRunning()) return;
    const observation = this.reviewObservation().trim();
    return this.run(async () => {
      const revision = await this.api.confirmVersionReview(plan.id, review.id, observation);
      this.applyReview(null);
      this.plans.set(await this.api.plans(plan.projectId));
      this.selected.set(this.plans().find(p => p.id === plan.id) ?? plan);
      const [revisions, comments] = await Promise.all([this.api.revisions(plan.id), this.api.comments(plan.id)]);
      this.revisions.set(revisions);
      this.comments.set(comments);
      this.analysisRefresh.update(n => n + 1);
      this.notice.set('Versión ' + revision.number + ' creada' + (observation ? ' con su observación.' : '.'));
    }, 'Revisa la observación. Admite hasta 1900 caracteres.', 'Creando versión…');
  }

  discardReview() {
    const plan = this.selected();
    const review = this.review();
    if (!plan || !review || this.busy()) return;
    if (!window.confirm('¿Descartar «' + review.filename + '»? El PDF no se guardará como versión.')) return;
    return this.run(async () => {
      await this.api.discardVersionReview(plan.id, review.id);
      this.applyReview(null);
      this.notice.set('Versión propuesta descartada.');
    }, undefined, 'Descartando…');
  }

  /** Separa la observación que dejó la revisión de una versión de un comentario escrito a mano. */
  commentParts(message: string) {
    const head = HESTIA_NOTE.exec(message)?.[0];
    return head ? { hestia: head.slice('Hestia · '.length).trim(), text: message.slice(head.length) } : { hestia: '', text: message };
  }

  private validFile(file: File) {
    if (!/\.pdf$/i.test(file.name) || !file.size || file.size > 10 * 1024 * 1024 * 1024) {
      this.error.set('Selecciona un archivo PDF válido de hasta 10 GB.');
      return false;
    }
    return true;
  }

  private startUpload(file: File) {
    this.uploadingFilename.set(file.name);
    this.uploadProgress.set(0);
  }

  isPdf(revision: Revision) { return /\.pdf$/i.test(revision.filename); }

  download(plan: Plan, revision: Revision) {
    return this.run(() => this.downloadFile(plan.id, revision));
  }

  private async downloadFile(planId: string, revision: Revision) {
    this.saveBlob(await this.api.download(planId, revision.id), revision.filename);
  }

  private saveBlob(blob: Blob, filename: string) {
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = filename;
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }

  private async showVersions(ids: string[]) {
    const plan = this.selected();
    if (!plan) return;
    const request = ++this.previewRequest;
    const versions = ids.map(id => this.pdfRevisions().find(r => r.id === id)).filter(r => r !== undefined);
    if (!versions.length) return;
    if (this.previewExpiryTimer !== null) clearTimeout(this.previewExpiryTimer);
    this.previewExpiryTimer = null;
    this.previewVersionIds = versions.map(version => version.id);
    this.previewExpired.set(false);
    this.viewerOpen.set(true);
    this.previewLoading.set(true);
    this.previewError.set('');
    this.viewedVersionId.set(versions.length === 1 ? versions[0].id : '');
    this.attachChatPlan(plan);
    this.ensureChatStatus();
    try {
      const startedAt = Date.now();
      const access = await Promise.all(versions.map(r => this.api.previewAccess(plan.id, r.id)));
      const sources = await Promise.all(access.map(async (entry, index) => {
        if (entry.url) return entry.url;
        const blob = await this.api.download(plan.id, versions[index].id);
        if (await blob.slice(0, 5).text() !== '%PDF-') throw new Error('El servidor no devolvió un PDF válido.');
        return new Blob([blob], { type: 'application/pdf' });
      }));
      if (this.destroyRef.destroyed || request !== this.previewRequest) return;
      this.objectUrls.forEach(url => URL.revokeObjectURL(url));
      this.objectUrls = [];
      this.previews.set(sources.map((source, index) => {
        const src = typeof source === 'string' ? source : URL.createObjectURL(source);
        if (typeof source !== 'string') this.objectUrls.push(src);
        return { id: versions[index].id, label: 'v' + versions[index].number + ' · ' + versions[index].filename,
          src, remote: typeof source === 'string' };
      }));
      const lifetimes = access.filter(entry => entry.url).map(entry => entry.expiresIn);
      if (lifetimes.length) {
        const remaining = Math.max(0, startedAt + Math.min(...lifetimes) * 1000 - Date.now());
        this.previewExpiryTimer = setTimeout(() => {
          if (request !== this.previewRequest || !this.viewerOpen()) return;
          this.previews.set([]);
          this.previewExpired.set(true);
        }, remaining);
      }
    } catch (error) {
      if (this.destroyRef.destroyed || request !== this.previewRequest) return;
      this.previews.set([]);
      this.previewError.set(error instanceof HttpErrorResponse ? `No se pudo descargar el PDF (HTTP ${error.status}).` : 'El archivo recibido no es un PDF válido.');
    } finally {
      if (request === this.previewRequest) this.previewLoading.set(false);
    }
  }

  renewPreview() {
    if (this.viewerOpen() && !this.previewLoading()) return this.showVersions(this.previewVersionIds);
  }

  selectViewerVersion(id: string) {
    const revision = this.pdfRevisions().find(item => item.id === id);
    if (revision) return this.preview(revision);
  }

  preview(revision: Revision) { return this.run(async () => { await this.showVersions([revision.id]); this.focusSection('pdf-viewer'); }); }
  compare(plan: Plan) {
    const left = this.compareLeft;
    const right = this.compareRight;
    if (!left || !right || left === right) return;
    this.closeDialog();
    return this.run(async () => {
      if (this.selected()?.id === plan.id) await this.showVersions([left, right]);
      else await this.router.navigate(['/projects', plan.projectId, 'documents', plan.id], { queryParams: { version: left, compare: right } });
    });
  }
  closePreviews() { this.clearPreviews(); }

  addComment() {
    const plan = this.selected();
    if (!plan || !this.commentText.trim()) return;
    return this.run(async () => {
      const comment = await this.api.comment(plan.id, this.commentText, this.commentRevision || null);
      this.comments.update(comments => [...comments, comment]);
      this.commentText = '';
    });
  }

  versionLabel(id: string | null) {
    if (!id) return 'Plano general';
    const revision = this.revisions().find(r => r.id === id);
    return revision ? 'Versión ' + revision.number : 'Versión';
  }

  openChat() {
    this.chatOpen.set(true);
    void this.checkChatStatus();
  }

  /** El visor usa el análisis aunque el chat flotante esté cerrado, así que solo comprueba el servicio. */
  private ensureChatStatus() {
    if (this.chatStatus() !== 'ready') void this.checkChatStatus();
  }

  async checkChatStatus() {
    this.chatStatus.set('checking');
    this.chatError.set('');
    try {
      const status = await this.api.chatStatus();
      this.chatStatus.set(status.configured ? 'ready' : 'unconfigured');
    } catch {
      this.chatStatus.set('error');
      this.chatError.set('No se pudo consultar el estado de Hestia.');
    }
  }

  attachChatPlan(plan: Plan) {
    if (this.chatPlan()?.id !== plan.id) { this.messages.set([]); this.question = ''; }
    this.chatPlan.set(plan);
    this.chatPickerOpen.set(false);
  }

  changeChatPage(page: number) {
    this.chatPage.set(page);
    this.focusTag = undefined;
    this.messages.set([]);
    this.chatError.set('');
    this.clearSelection();
    this.ifcOutput.set(null);
    this.ifcError.set('');
  }

  async startAnalysis() {
    const plan = this.chatPlan();
    const revision = this.chatVersion();
    if (!plan || !revision || this.processing() || this.analysis()?.state !== 'not_started') return;
    this.processing.set(true);
    try {
      await this.api.analyze(plan.id, revision.id);
      this.analysisRefresh.update(n => n + 1);
    } catch (error) {
      this.chatError.set(error instanceof HttpErrorResponse && error.status === 413
        ? 'El PDF supera el límite de tamaño del agente.' : 'No se pudo iniciar el análisis. Comprueba la conexión y los permisos.');
    } finally {
      this.processing.set(false);
    }
  }

  async ask() {
    const plan = this.chatPlan();
    const text = this.question.trim();
    const version = this.chatVersion();
    const page = this.chatPage();
    if (!plan || !version || !this.canAsk() || text.length < 3 || this.chatSending()) return;
    this.chatSending.set(true);
    this.chatError.set('');
    try {
      const response = await this.api.chat(plan.id, version.id, page, text, this.focusTag);
      if (this.destroyRef.destroyed || this.chatPlan()?.id !== plan.id ||
          this.chatVersion()?.id !== version.id || this.chatPage() !== page) return;
      this.focusTag = response.focus_tag ?? undefined;
      // El agente repite cada registro como una línea de la respuesta. Aquí se muestran una sola vez, como fuentes.
      const sources = response.sources ?? [];
      const listed = new Set(sources.map(source => (source.requires_confirmation ? 'Por revisar · ' : '') + source.text));
      const intro = response.answer.split('\n').filter(line => !listed.has(line)).join('\n').trim();
      const reply = intro || (sources.length === 1 ? 'Encontré 1 registro en esta hoja.' : 'Encontré ' + sources.length + ' registros en esta hoja.');
      this.messages.update(messages => [...messages, { role: 'Tú', text },
        { role: 'Asistente', text: sources.length ? reply : response.answer, sources }]);
      this.question = '';
      this.chatStatus.set('ready');
      this.clearSelection();
      if (this.viewerOpen() && sources.length === 1) this.selectSource('m' + (this.messages().length - 1) + '-s0', sources[0]);
      this.scrollChat();
    } catch (error) {
      if (error instanceof HttpErrorResponse && (error.status === 502 || error.status === 503 || error.status === 0)) {
        this.chatStatus.set('unavailable');
      } else {
        this.chatError.set('No se pudo enviar la pregunta. Comprueba el acceso al plano e inténtalo nuevamente.');
      }
    } finally {
      this.chatSending.set(false);
    }
  }

  submitOnEnter(event: Event) {
    if ((event as KeyboardEvent).shiftKey) return;
    event.preventDefault();
    void this.ask();
  }

  private scrollChat() {
    requestAnimationFrame(() => {
      const body = document.querySelector('.hestia-body');
      body?.scrollTo({ top: body.scrollHeight, behavior: 'smooth' });
    });
  }

  private async loadResult(key: string) {
    if (key === this.resultKey) return;
    this.resultKey = key;
    this.result.set(null);
    this.clearSelection();
    this.ifcPicks.set({});
    this.ifcOutput.set(null);
    this.ifcError.set('');
    this.showAllRepairs.set(false);
    if (!key) { this.resultState.set('idle'); return; }
    const [plan, version] = key.split('/');
    this.resultState.set('loading');
    try {
      const result = await this.api.analysisResult(plan, version);
      if (key !== this.resultKey) return;
      this.result.set(result);
      this.resultState.set('idle');
    } catch {
      if (key === this.resultKey) this.resultState.set('error');
    }
  }

  reloadResult() {
    const key = this.resultKey;
    this.resultKey = '';
    return this.loadResult(key);
  }

  private evidenceLabel(id: string) {
    const item = this.evidence().get(id);
    const tag = item?.fields?.['tag'];
    return (typeof tag === 'string' && tag ? tag : item?.raw_value ?? '').split('\n')[0].slice(0, 60);
  }

  private findingCard(finding: Finding, kind: ReviewCard['kind']): ReviewCard {
    const evidence = (finding.evidence_ids ?? []).filter(id => this.evidence().get(id)?.pdf_bbox?.length === 4);
    return {
      id: finding.id, kind, evidence, changed: [],
      title: RULES[finding.rule] ?? finding.rule.replaceAll('_', ' '),
      subject: [...new Set((finding.evidence_ids ?? []).map(id => this.evidenceLabel(id)).filter(Boolean))].join(' · '),
      text: kind === 'repair' ? finding.resolution || finding.reason : finding.reason,
      chip: kind === 'repair' ? 'Opus' : finding.origin === 'drawing' ? 'Plano' : 'Lectura'
    };
  }

  private repairCard(repair: Repair, index: number): ReviewCard {
    return {
      id: 'repair-' + index, kind: 'repair', chip: 'Opus', changed: repair.changed ?? [],
      evidence: this.evidence().get(repair.evidence_id)?.pdf_bbox?.length === 4 ? [repair.evidence_id] : [],
      title: (REGIONS[repair.region ?? ''] ?? 'Lectura') + (repair.kind === 'omitted_by_ocr' ? ' · texto omitido por el OCR' : ' · lectura corregida'),
      subject: '',
      text: repair.note || (repair.value ?? '').slice(0, 160)
    };
  }

  setViewerTab(tab: 'findings' | 'chat' | 'ifc') {
    if (tab === this.viewerTab()) return;
    this.viewerTab.set(tab);
    this.clearSelection();
  }

  /** Resalta un elemento del panel y encuadra su evidencia en el plano. */
  private locate(item: string, evidence: string[]) {
    this.activeItem.set(item);
    this.activeMarks.set(evidence);
    if (evidence.length) this.viewerFocus.set({ ids: evidence, nonce: ++this.focusNonce });
  }

  selectCard(card: ReviewCard) { this.locate(card.id, card.evidence); }

  selectSource(key: string, source: ChatSource) {
    if (this.viewerOpen()) this.locate(key, (source.evidence_ids ?? []).filter(id => this.evidence().get(id)?.pdf_bbox?.length === 4));
  }

  locateValve(row: ValveRow) { this.locate(row.id, [row.id]); }

  /** Una marca pulsada en el plano selecciona su elemento en el panel, sin mover la vista. */
  onMarkClick(mark: PlanMark) {
    let item = mark.id;
    let evidence = [mark.id];
    if (this.viewerTab() === 'findings') {
      const card = this.pendingCards().find(entry => entry.evidence.includes(mark.id)) ??
        this.repairCards().find(entry => entry.evidence.includes(mark.id));
      if (!card) return;
      if (card.kind === 'repair') this.showAllRepairs.set(true);
      item = card.id;
      evidence = card.evidence;
    } else if (this.viewerTab() === 'chat') {
      const messages = this.messages();
      item = '';
      for (let index = messages.length - 1; index >= 0 && !item; index--) {
        const position = (messages[index].sources ?? []).findIndex(source => source.evidence_ids?.includes(mark.id));
        if (position >= 0) item = 'm' + index + '-s' + position;
      }
    }
    this.activeItem.set(item);
    this.activeMarks.set(evidence);
    requestAnimationFrame(() => document.getElementById('item-' + item)?.scrollIntoView({ block: 'nearest', behavior: 'smooth' }));
  }

  onViewerPage(page: number) {
    if (!this.comparing() && page !== this.chatPage()) this.changeChatPage(page);
  }

  /** Si el enlace firmado no se puede leer desde el navegador, se descarga el PDF a través del backend. */
  async viewerFailed(preview: Preview) {
    const plan = this.selected();
    if (!plan || !preview.remote) return;
    const request = this.previewRequest;
    try {
      const blob = await this.api.download(plan.id, preview.id);
      if (request !== this.previewRequest || await blob.slice(0, 5).text() !== '%PDF-') return;
      const src = URL.createObjectURL(new Blob([blob], { type: 'application/pdf' }));
      this.objectUrls.push(src);
      this.previews.update(list => list.map(item => item.id === preview.id ? { ...item, src, remote: false } : item));
    } catch { /* El visor ya muestra el error y permite reintentar. */ }
  }

  valvePick(row: ValveRow) { return this.ifcPicks()[row.id] ?? { checked: false, asset: row.suggested }; }

  toggleValve(row: ValveRow, checked: boolean) {
    this.ifcPicks.update(picks => ({ ...picks, [row.id]: { ...this.valvePick(row), checked } }));
    this.ifcError.set('');
  }

  setValveAsset(row: ValveRow, asset: string) {
    this.ifcPicks.update(picks => ({ ...picks, [row.id]: { ...this.valvePick(row), asset: asset.trim() } }));
    this.ifcError.set('');
  }

  async exportIfc() {
    const plan = this.selected();
    const version = this.viewedVersionId();
    const rows = this.selectedValves();
    if (!plan || !version || !rows.length || this.ifcProblem() || this.ifcBusy()) return;
    const picks = this.ifcPicks();
    this.ifcBusy.set(true);
    this.ifcError.set('');
    this.ifcOutput.set(null);
    try {
      const output = await this.api.exportIfc(plan.id, version, this.chatPage(), rows.map(row => ({
        evidenceId: row.id, assetId: (picks[row.id]?.asset ?? row.suggested).toUpperCase(), confirmSymbolAndIdentity: true as const
      })));
      if (this.destroyRef.destroyed || this.viewedVersionId() !== version) return;
      this.ifcOutput.set(output);
      this.saveIfc();
    } catch (error) {
      const status = error instanceof HttpErrorResponse ? error.status : -1;
      this.ifcError.set(status === 409 ? 'El agente no exportó el archivo: alguna válvula está bloqueada o su evidencia sigue pendiente de aprobación.'
        : status === 400 || status === 422 ? 'El agente rechazó los datos. Revisa que cada código de activo sea válido y no se repita.'
        : status === 403 ? 'Solo un editor de la carpeta puede generar el IFC.'
        : 'No se pudo generar el IFC. Comprueba la conexión con el agente e inténtalo de nuevo.');
    } finally {
      this.ifcBusy.set(false);
    }
  }

  saveIfc() {
    const output = this.ifcOutput();
    if (!output) return;
    const name = (output.drawing_number || this.selected()?.name || 'plano').replace(/[^\w.-]+/g, '_');
    this.saveBlob(new Blob([output.ifc], { type: 'application/x-step' }), name + (output.revision ? '-rev' + output.revision : '') + '.ifc');
  }

  async downloadBcf() {
    const plan = this.selected();
    const version = this.viewedVersionId();
    if (!plan || !version || this.bcfBusy()) return;
    this.bcfBusy.set(true);
    try {
      const name = (this.sheet()?.title?.['drawing_number'] || plan.name).replace(/[^\w.-]+/g, '_');
      this.saveBlob(await this.api.issuesBcf(plan.id, version), 'hallazgos-' + name + '.bcfzip');
    } catch (error) {
      this.error.set(error instanceof HttpErrorResponse && error.status === 404
        ? 'Esta versión no tiene un archivo BCF disponible.' : 'No se pudo descargar el archivo BCF.');
    } finally {
      this.bcfBusy.set(false);
    }
  }
}
