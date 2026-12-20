import { HttpErrorResponse } from '@angular/common/http';
import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { Api } from '../services/api.service';
import { AuthService } from '../auth/auth.service';

export const projectGuard: CanActivateFn = async (route, state) => {
  const auth = inject(AuthService);
  const router = inject(Router);
  const api = inject(Api);
  const login = () => router.createUrlTree(['/login'], { queryParams: { returnUrl: state.url } });

  if (!auth.profile()?.active) return login();

  const projectId = route.paramMap.get('projectId');
  const documentId = route.paramMap.get('documentId');
  if (!projectId) return router.createUrlTree(['/access-denied']);

  try {
    // The backend returns only projects this user has permission to access.
    const project = (await api.projects()).find(candidate => candidate.id === projectId);
    if (!project) return router.createUrlTree(['/access-denied']);

    if (documentId) {
      if (!project.parentId) return router.createUrlTree(['/access-denied']);
      const document = await api.document(documentId);
      if (document.projectId !== project.id) return router.createUrlTree(['/access-denied']);
    }

    return auth.profile()?.active === true || login();
  } catch (error) {
    if (error instanceof HttpErrorResponse) {
      if (error.status === 401) return login();
      if (error.status === 403 || error.status === 404) return router.createUrlTree(['/access-denied']);
    }
    return router.createUrlTree(['/access-denied'], { queryParams: { reason: 'unavailable' } });
  }
};