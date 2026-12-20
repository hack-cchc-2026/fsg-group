import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, from, switchMap, throwError } from 'rxjs';
import { AuthService, AuthSession } from '../auth/auth.service';

export const authInterceptor: HttpInterceptorFn = (request, next) => {
  // Authentication endpoints carry their own credentials and must not recursively refresh.
  if (!request.url.startsWith('/api/') || request.url.startsWith('/api/auth/')
      || request.headers.has('Authorization')) return next(request);

  const auth = inject(AuthService);
  const router = inject(Router);
  const session = auth.currentSession();
  if (!session) return next(request);

  const authenticated = (current: AuthSession) =>
    request.clone({ setHeaders: { Authorization: current.authorization } });

  const expire = (current: AuthSession) => {
    if (auth.expire(current)) {
      const returnUrl = router.currentNavigation()?.extractedUrl.toString() ?? router.url;
      void router.navigate(['/login'], { queryParams: { returnUrl }, replaceUrl: true });
    }
  };

  return next(authenticated(session)).pipe(
    catchError(error => {
      if (!(error instanceof HttpErrorResponse) || error.status !== 401) return throwError(() => error);

      return from(auth.refresh(session)).pipe(
        switchMap(renewed => {
          if (!renewed) {
            expire(session);
            return throwError(() => error);
          }
          // A rejected authentication happens before controller execution. Retry once.
          return next(authenticated(renewed)).pipe(
            catchError(retryError => {
              if (retryError instanceof HttpErrorResponse && retryError.status === 401) expire(renewed);
              return throwError(() => retryError);
            })
          );
        })
      );
    })
  );
};
