import { HttpClient, HttpErrorResponse, HttpHeaders } from '@angular/common/http';
import { computed, inject, Injectable, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import type { Profile } from '../models/user.model';

interface SessionResponse {
  tokenType: 'Basic' | 'Bearer';
  accessToken: string;
  refreshToken: string | null;
  profile: Profile;
}

export interface AuthSession {
  readonly authorization: string;
  readonly refreshToken: string | null;
  readonly profile: Profile;
  readonly generation: number;
}

@Injectable({ providedIn: 'root' })
export class AuthService {
  private http = inject(HttpClient);
  private readonly storageKey = 'planhub.session';
  private session = signal<AuthSession | null>(this.restoreSession());
  private generation = 0;
  private refreshing: { session: AuthSession; result: Promise<AuthSession | null> } | null = null;
  readonly profile = computed(() => this.session()?.profile ?? null);

  currentSession() { return this.session(); }

  async login(identifier: string, password: string) {
    const response = await firstValueFrom(this.http.post<SessionResponse>('/api/auth/login', { identifier, password }));
    this.saveSession(this.fromResponse(response, ++this.generation));
  }

  refresh(previous: AuthSession): Promise<AuthSession | null> {
    const current = this.session();
    if (!current || current.generation !== previous.generation) return Promise.resolve(null);
    if (current !== previous) return Promise.resolve(current);
    if (!previous.refreshToken) return Promise.resolve(null);
    if (this.refreshing?.session === previous) return this.refreshing.result;

    const result = this.refreshSession(previous).finally(() => {
      if (this.refreshing?.session === previous) this.refreshing = null;
    });
    this.refreshing = { session: previous, result };
    return result;
  }

  private async refreshSession(previous: AuthSession): Promise<AuthSession | null> {
    try {
      const response = await firstValueFrom(this.http.post<SessionResponse>('/api/auth/refresh', {
        refreshToken: previous.refreshToken
      }));
      if (this.session() !== previous || response.profile.id !== previous.profile.id) return null;
      const renewed = this.fromResponse(response, previous.generation);
      this.saveSession(renewed);
      return renewed;
    } catch (error) {
      if (error instanceof HttpErrorResponse && [400, 401, 403].includes(error.status)) return null;
      throw error;
    }
  }

  async logout() {
    const session = this.session();
    this.saveSession(null);
    if (!session || !session.refreshToken) return;
    try {
      await firstValueFrom(this.http.post('/api/auth/logout', null, {
        headers: new HttpHeaders({ Authorization: session.authorization })
      }));
    } catch {
      // The local session is already cleared; remote revocation can fail if Auth is unavailable.
    }
  }

  expire(session: AuthSession): boolean {
    if (this.session() !== session) return false;
    this.saveSession(null);
    return true;
  }

  private fromResponse(response: SessionResponse, generation: number): AuthSession {
    return {
      authorization: response.tokenType + ' ' + response.accessToken,
      refreshToken: response.refreshToken,
      profile: response.profile,
      generation
    };
  }

  private restoreSession(): AuthSession | null {
    try {
      const raw = sessionStorage.getItem(this.storageKey);
      if (!raw) return null;
      const session: AuthSession = JSON.parse(raw);
      if (session.authorization?.startsWith('Bearer ') && session.refreshToken && session.profile?.active) {
        return { ...session, generation: 0 };
      }
      sessionStorage.removeItem(this.storageKey);
    } catch { /* Storage may be unavailable. */ }
    return null;
  }

  private saveSession(session: AuthSession | null) {
    this.session.set(session);
    try {
      if (session?.authorization.startsWith('Bearer ') && session.refreshToken) {
        sessionStorage.setItem(this.storageKey, JSON.stringify(session));
      } else {
        sessionStorage.removeItem(this.storageKey);
      }
    } catch { /* Keep the in-memory session if storage is unavailable. */ }
  }
}
