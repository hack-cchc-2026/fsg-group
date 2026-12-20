import { Component, inject } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { Icon } from '../../../shared/icon.component';

@Component({
  selector: 'app-access-denied',
  imports: [RouterLink, Icon],
  template: `
    <main class="auth single">
      <section class="auth-side">
        <a class="auth-brand" routerLink="/projects"><span class="brand-mark"><app-icon name="drafting-compass" [size]="22" /></span> PlanoManager</a>
        <div class="auth-form">
          <h1>{{ unavailable ? 'Servicio no disponible' : 'Acceso restringido' }}</h1>
          <p class="lead">{{ unavailable
            ? 'No pudimos comprobar el acceso al recurso. Inténtalo de nuevo.'
            : 'No tienes permisos para acceder a esta página o el recurso no está disponible.' }}</p>
          <a class="btn block" routerLink="/projects">Volver a mis proyectos</a>
        </div>
      </section>
    </main>
  `
})
export class AccessDenied {
  private route = inject(ActivatedRoute);
  get unavailable() {
    return this.route.snapshot.queryParamMap.get('reason') === 'unavailable';
  }
}
