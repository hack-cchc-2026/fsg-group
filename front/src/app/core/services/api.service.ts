import { HttpClient, HttpEventType, HttpParams, HttpResponse } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { filter, firstValueFrom, map, tap } from 'rxjs';

import type { AccountPage, Profile, UserRole, WhatsappRecipient } from '../models/user.model';
import type { Member, Project, ProjectRole } from '../models/project.model';
import type { Plan, Revision } from '../models/plan.model';
import type { Comment } from '../models/comment.model';

export interface Presence { username: string; self: boolean; since: string }

export interface AnalysisStatus {
  versionId: string;
  state: string;
  progress: { progress: number; total_pages: number; pending_reviews: number;
              pages: {number: number; status: string}[] } | null;
  warning: string | null;
}

/** Lectura de una zona del plano. `pdf_bbox` va de 0 a 1 desde la esquina superior izquierda de la hoja. */
export interface Evidence {
  id: string;
  region?: string | null;
  pdf_bbox?: number[] | null;
  raw_value?: string | null;
  fields?: Record<string, unknown> | null;
}

export interface Finding {
  id: string;
  rule: string;
  reason: string;
  evidence_ids?: string[] | null;
  origin?: 'drawing' | 'reading' | null;
  requires_confirmation?: boolean;
  resolution?: string | null;
}

/** Corrección que hizo Opus sobre la lectura del OCR. */
export interface Repair {
  evidence_id: string;
  region?: string | null;
  kind: string;
  value?: string | null;
  changed?: string[] | null;
  note?: string | null;
}

export interface SheetResult {
  evidence?: Evidence[] | null;
  title?: Record<string, string | null> | null;
  tables?: Record<string, unknown[]> | null;
  findings?: Finding[] | null;
  review?: {
    pending?: number;
    discrepancies?: Finding[] | null;
    readings_to_review?: Finding[] | null;
    resolved_by_opus?: Finding[] | null;
    repairs?: Repair[] | null;
  } | null;
}

/** Válvula propuesta para el IFC con sus apariciones en el dibujo. */
export interface BimGroup {
  tag: string;
  status: string;
  reasons?: string[] | null;
  missing_properties?: string[] | null;
  sightings?: { evidence_id: string; bbox?: number[] | null }[] | null;
  proposal?: { PL260_PID?: Record<string, string | null> | null } | null;
}

export interface AnalysisResult {
  document: { pages: { page: number; status: string; result: SheetResult | null }[] };
  preview: { pages: { source?: { page?: number } | null; groups?: BimGroup[] | null }[] } | null;
}

export interface ChatSource {
  section?: string | null;
  text: string;
  evidence_ids?: string[] | null;
  requires_confirmation?: boolean;
}

export interface ChatTurn { role: 'user' | 'assistant'; text: string }

export interface ChatAnswer {
  status?: 'answered' | 'out_of_scope' | 'insufficient_evidence';
  answer: string;
  focus_tag?: string | null;
  partial?: boolean;
  sources?: ChatSource[] | null;
  suggestions?: string[] | null;
}

export interface IfcConfirmation { evidenceId: string; assetId: string; confirmSymbolAndIdentity: true }

export interface IfcOutput {
  ifc: string;
  ifc_schema?: string | null;
  drawing_number?: string | null;
  revision?: string | null;
  valves: { asset_id: string; tag: string; evidence_id: string }[];
  not_exported?: { tag: string; reasons: string[] }[] | null;
  discrepancies?: Finding[] | null;
  repairs?: Repair[] | null;
}

/** Diferencia entre dos versiones. `origin` vale `reading` cuando puede ser de lectura y no del plano. */
export interface VersionChange {
  page: number;
  section: string;
  kind: 'added' | 'removed' | 'modified';
  key?: string | null;
  text: string;
  evidence_ids?: string[] | null;
  previous_evidence_ids?: string[] | null;
  origin?: 'drawing' | 'reading';
}

export interface VersionSide { drawing_number?: string | null; revision?: string | null; sheets: number }

export interface VersionComparison {
  status: 'identical' | 'unchanged' | 'uncertain' | 'changed';
  previous: VersionSide;
  current: VersionSide;
  totals: { added: number; removed: number; modified: number; uncertain: number };
  sections?: Record<string, string> | null;
  changes: VersionChange[];
  checks: { code: string; text: string; page?: number | null }[];
  observation: string;
  scope?: string | null;
  partial?: boolean;
}

/** Versión propuesta que Hestia compara con la vigente antes de que alguien confirme la subida. */
export interface VersionReview {
  id: string;
  baseVersionId: string;
  state: string;
  filename: string;
  sizeBytes: number;
  message: string;
  actor: string;
  createdAt: string;
  progress: AnalysisStatus['progress'];
  comparison: VersionComparison | null;
  warning: string | null;
}

@Injectable({ providedIn: 'root' })
export class Api {
  private http = inject(HttpClient);

  private get<T>(path: string) {
    return firstValueFrom(this.http.get<T>('/api' + path));
  }

  private post<T>(path: string, body: unknown) {
    return firstValueFrom(this.http.post<T>('/api' + path, body));
  }

  private patch<T>(path: string, body: unknown) {
    return firstValueFrom(this.http.patch<T>('/api' + path, body));
  }

  private put<T>(path: string, body: unknown) {
    return firstValueFrom(this.http.put<T>('/api' + path, body));
  }

  private delete(path: string) {
    return firstValueFrom(this.http.delete('/api' + path));
  }

  private uploadFile<T>(path: string, body: FormData, size: number, onProgress: (percent: number) => void) {
    return firstValueFrom(this.http.post<T>('/api' + path, body, { observe: 'events', reportProgress: true }).pipe(
      tap(event => {
        if (event.type === HttpEventType.UploadProgress) {
          onProgress(Math.min(100, Math.floor(event.loaded * 100 / (event.total || size))));
        }
        if (event.type === HttpEventType.Response) onProgress(100);
      }),
      filter((event): event is HttpResponse<T> => event.type === HttpEventType.Response),
      map(response => {
        if (!response.body) throw new Error('Respuesta de carga vacía');
        return response.body;
      })
    ));
  }

  usersPage(page = 0, size = 25, query = '', administrator: boolean | null = null, active: boolean | null = null) {
    let params = new HttpParams().set('page', page).set('size', size).set('query', query);
    if (administrator !== null) params = params.set('administrator', administrator);
    if (active !== null) params = params.set('active', active);
    return firstValueFrom(this.http.get<AccountPage>('/api/users', { params }));
  }
  createUser(username: string, email: string, password: string, role: UserRole, phone: string) {
    return this.post<Profile>('/users', { username, email, password, role, phone });
  }
  updateUser(username: string, input: { active?: boolean; password?: string; username?: string; email?: string; phone?: string }) {
    return this.patch<Profile>('/users/' + encodeURIComponent(username), input);
  }
  deleteUser(username: string) {
    return this.delete('/users/' + encodeURIComponent(username));
  }

  projects() { return this.get<Project[]>('/projects'); }
  createProject(name: string, description: string, parentId?: string) {
    const path = parentId ? '/projects/' + parentId + '/subprojects' : '/projects';
    return this.post<Project>(path, { name, description });
  }
  updateProject(id: string, name: string, description: string) {
    return this.patch<Project>('/projects/' + id, { name, description });
  }
  deleteProject(id: string) { return this.delete('/projects/' + id); }
  members(projectId: string) { return this.get<Member[]>('/projects/' + projectId + '/members'); }
  assignMember(projectId: string, username: string, role: ProjectRole) {
    return this.put<Member>('/projects/' + projectId + '/members/' + encodeURIComponent(username), { role });
  }
  removeMember(projectId: string, username: string) {
    return this.delete('/projects/' + projectId + '/members/' + encodeURIComponent(username));
  }

  plans(projectId: string) { return this.get<Plan[]>('/projects/' + projectId + '/documents'); }
  document(id: string) { return this.get<Plan>('/documents/' + id); }
  whatsappRecipients(id: string, query: string, role?: UserRole) {
    let params = new HttpParams().set('query', query);
    if (role) params = params.set('role', role);
    return firstValueFrom(this.http.get<WhatsappRecipient[]>('/api/documents/' + id + '/whatsapp-recipients', { params }));
  }
  whatsappStatus() { return this.get<{ configured: boolean }>('/whatsapp/status'); }
  sendWhatsapp(id: string, recipientId: string) {
    return this.post<void>('/documents/' + id + '/whatsapp/' + recipientId, {});
  }
  uploadDocument(projectId: string, name: string, description: string, file: File, onProgress: (percent: number) => void) {
    const body = new FormData();
    body.append('name', name);
    body.append('description', description);
    body.append('file', file);
    return this.uploadFile<Plan>('/projects/' + projectId + '/documents/upload', body, file.size, onProgress);
  }
  deletePlan(id: string) { return this.delete('/documents/' + id); }
  updatePlan(id: string, name: string, description: string) {
    return this.patch<Plan>('/documents/' + id, { name, description });
  }
  revisions(id: string) { return this.get<Revision[]>('/documents/' + id + '/versions'); }
  upload(id: string, file: File, message: string, onProgress: (percent: number) => void) {
    const body = new FormData();
    body.append('file', file);
    body.append('message', message);
    return this.uploadFile<Revision>('/documents/' + id + '/versions', body, file.size, onProgress);
  }
  download(id: string, versionId: string) {
    return firstValueFrom(this.http.get('/api/documents/' + id + '/versions/' + versionId + '/file', {
      responseType: 'blob'
    }));
  }

  /** Versión en revisión del plano. Devuelve null si no hay ninguna. */
  versionReview(id: string) { return this.get<VersionReview | null>('/documents/' + id + '/version-reviews'); }
  startVersionReview(id: string, file: File, message: string, onProgress: (percent: number) => void) {
    const body = new FormData();
    body.append('file', file);
    body.append('message', message);
    return this.uploadFile<VersionReview>('/documents/' + id + '/version-reviews', body, file.size, onProgress);
  }
  confirmVersionReview(id: string, review: string, observation: string) {
    return this.post<Revision>('/documents/' + id + '/version-reviews/' + review + '/confirm', { observation });
  }
  discardVersionReview(id: string, review: string) { return this.delete('/documents/' + id + '/version-reviews/' + review); }
  /** Cambios de una versión respecto de la anterior. Devuelve null si se subió sin revisión. */
  versionChanges(id: string, version: string) {
    return this.get<VersionComparison | null>('/documents/' + id + '/versions/' + version + '/changes');
  }

  previewAccess(id: string, versionId: string) {
    return this.post<{ url: string | null; expiresIn: number }>('/documents/' + id + '/versions/' + versionId + '/preview', {});
  }

  presence(planId: string) { return this.put<Presence[]>('/documents/' + planId + '/presence', {}); }
  leavePresence(planId: string) { return this.delete('/documents/' + planId + '/presence'); }
  comments(id: string) { return this.get<Comment[]>('/documents/' + id + '/comments'); }
  comment(id: string, message: string, revisionId: string | null) {
    return this.post<Comment>('/documents/' + id + '/comments', { message, revisionId });
  }
  favorites() { return this.get<Plan[]>('/users/me/favorites'); }
  saveFavorite(id: string) { return this.put<void>('/users/me/favorites/' + id, {}); }
  removeFavorite(id: string) { return this.delete('/users/me/favorites/' + id); }
  analysis(id: string, version: string) {
    return this.get<AnalysisStatus>('/documents/' + id + '/versions/' + version + '/analysis');
  }
  analyze(id: string, version: string) {
    return this.post<AnalysisStatus>('/documents/' + id + '/versions/' + version + '/analysis', {});
  }
  analysisResult(id: string, version: string) {
    return this.get<AnalysisResult>('/documents/' + id + '/versions/' + version + '/analysis/result');
  }
  exportIfc(id: string, version: string, page: number, confirmations: IfcConfirmation[]) {
    return this.post<IfcOutput>('/documents/' + id + '/versions/' + version + '/analysis/ifc', { page, confirmations });
  }
  issuesBcf(id: string, version: string) {
    return firstValueFrom(this.http.get('/api/documents/' + id + '/versions/' + version + '/analysis/issues.bcfzip', {
      responseType: 'blob'
    }));
  }
  chat(planId: string, versionId: string, page: number, message: string, focusTag?: string, history?: ChatTurn[]) {
    return this.post<ChatAnswer>('/chat', { planId, versionId, page, message, focusTag, history });
  }
  chatStatus() { return this.get<{ configured: boolean }>('/chat/status'); }
}
