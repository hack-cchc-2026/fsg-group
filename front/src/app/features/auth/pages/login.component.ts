import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { AuthService } from '../../../core/auth/auth.service';
import { Icon } from '../../../shared/icon.component';

@Component({
  selector: 'app-login',
  imports: [FormsModule, RouterLink, Icon],
  template: `
    <main class="auth">
      <section class="auth-side">
        <a class="auth-brand" routerLink="/login"><span class="brand-mark"><app-icon name="drafting-compass" [size]="22" /></span> PlanoManager</a>
        <form class="auth-form" (ngSubmit)="authenticate()">
          <h1>Planos de construcción</h1>
          <p class="lead">Accede a tus obras, subproyectos y revisiones de planos.</p>
          <label class="input-icon"><app-icon name="user" /><input name="username" [(ngModel)]="username" required autocomplete="username" aria-label="Usuario o correo" placeholder="Usuario o correo"></label>
          <div class="input-icon trail">
            <app-icon name="lock" />
            <input name="password" [type]="visible() ? 'text' : 'password'" [(ngModel)]="password" required autocomplete="current-password" aria-label="Contraseña" placeholder="Contraseña">
            <button type="button" class="icon-btn" [attr.aria-label]="visible() ? 'Ocultar contraseña' : 'Mostrar contraseña'" [title]="visible() ? 'Ocultar contraseña' : 'Mostrar contraseña'" (click)="visible.set(!visible())"><app-icon [name]="visible() ? 'eye-off' : 'eye'" /></button>
          </div>
          @if (error()) { <p role="alert" class="error-text">{{ error() }}</p> }
          <button class="btn block" [disabled]="busy() || !username.trim() || !password">{{ busy() ? 'Entrando…' : 'Iniciar sesión' }}</button>
          <p class="hint">El administrador de la plataforma gestiona las cuentas de acceso.</p>
        </form>
      </section>
      <section class="auth-art" aria-hidden="true">
        <h2>
          <span>Cada plano,</span>
          <span>cada versión <span class="art-dots"><i><app-icon name="scan-search" size="0.5em" /></i><i><app-icon name="sparkles" size="0.5em" /></i></span></span>
          <span>y cada hallazgo</span>
        </h2>
        <p class="art-lead">Un solo lugar para tus obras, sus carpetas y las revisiones de cada plano.</p>
        <div class="art-scene">
          <svg viewBox="0 0 760 540" fill="none" xmlns="http://www.w3.org/2000/svg">
            <g transform="rotate(-6 380 300)">
              <rect x="74" y="74" width="620" height="440" rx="28" fill="#3d42bd" opacity=".45" />
              <rect x="56" y="52" width="620" height="440" rx="28" fill="#fcfcf7" />
              <rect x="80" y="76" width="572" height="392" rx="10" stroke="#d9dccb" stroke-width="2" />
              <g stroke="#333335" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
                <rect x="122" y="128" width="96" height="150" rx="18" />
                <path d="M122 176h96M218 246h66M316 246h58M434 246h62v-96h112M170 278v92h332" />
                <path d="M284 232l32 28v-28l-32 28zM520 136l32 28v-28l-32 28zM284 356l32 28v-28l-32 28z" />
                <circle cx="404" cy="246" r="30" />
                <path d="M390 262l28-16-28-16z" />
                <circle cx="566" cy="262" r="22" />
                <path d="M566 240v-90M554 262h24" />
              </g>
              <g fill="#cdd0bb">
                <rect x="268" y="204" width="64" height="10" rx="5" />
                <rect x="504" y="108" width="64" height="10" rx="5" />
                <rect x="268" y="398" width="64" height="10" rx="5" />
                <rect x="138" y="148" width="64" height="10" rx="5" />
              </g>
              <g stroke="#333335" stroke-width="2">
                <rect x="470" y="392" width="182" height="76" />
                <path d="M470 418h182M540 418v50" />
              </g>
              <g fill="#b9bca8">
                <rect x="482" y="401" width="96" height="8" rx="4" />
                <rect x="482" y="430" width="44" height="8" rx="4" />
                <rect x="552" y="430" width="84" height="8" rx="4" />
                <rect x="552" y="448" width="56" height="8" rx="4" />
              </g>
              <rect x="258" y="190" width="84" height="88" rx="12" fill="#f04339" fill-opacity=".12" stroke="#f04339" stroke-width="3" />
              <rect x="494" y="96" width="84" height="84" rx="12" fill="#4bd4d6" fill-opacity=".22" stroke="#12a3a6" stroke-width="3" />
            </g>
            <g font-family="inherit" font-weight="600" font-size="19">
              <rect x="150" y="118" width="170" height="46" rx="23" fill="#e1a13d" />
              <text x="235" y="147" text-anchor="middle" fill="#3a2603">Por confirmar</text>
              <rect x="486" y="34" width="216" height="46" rx="23" fill="#333335" />
              <text x="594" y="63" text-anchor="middle" fill="#fcfcf7">Corregido por Opus</text>
            </g>
          </svg>
        </div>
      </section>
    </main>
  `
})
export class Login {
  private auth = inject(AuthService);
  private router = inject(Router);
  private route = inject(ActivatedRoute);
  busy = signal(false);
  error = signal('');
  visible = signal(false);
  username = '';
  password = '';

  async authenticate() {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    try {
      await this.auth.login(this.username.trim(), this.password);
      this.password = '';
      const destination = this.route.snapshot.queryParamMap.get('returnUrl');
      const safeDestination = destination?.startsWith('/') && !destination.startsWith('//')
        ? destination : '/projects';
      await this.router.navigateByUrl(safeDestination, { replaceUrl: true });
    } catch (error) {
      const message = error instanceof HttpErrorResponse && error.status === 401
        ? 'Credenciales incorrectas o cuenta desactivada.'
        : error instanceof HttpErrorResponse && error.status === 429
          ? 'Demasiados intentos. Inténtalo más tarde.'
          : 'No se pudo conectar al servicio de autenticación. Inténtalo de nuevo.';
      this.error.set(message);
    } finally {
      this.busy.set(false);
    }
  }
}
