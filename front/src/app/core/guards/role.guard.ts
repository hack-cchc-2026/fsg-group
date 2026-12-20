import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { AuthService } from '../auth/auth.service';

export const roleGuard: CanActivateFn = (_route, state) => {
  const auth = inject(AuthService);
  const router = inject(Router);
  const profile = auth.profile();
  if (!profile?.active) {
    return router.createUrlTree(['/login'], { queryParams: { returnUrl: state.url } });
  }
  return profile.administrator || router.createUrlTree(['/access-denied']);
};