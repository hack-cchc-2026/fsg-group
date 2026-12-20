import { provideHttpClient, withInterceptors, withXhr } from '@angular/common/http';
import { bootstrapApplication } from '@angular/platform-browser';
import { provideRouter } from '@angular/router';
import { routes } from './app/app.routes';
import { authInterceptor } from './app/core/interceptors/auth.interceptor';

import { AppRoot } from './app/app.component';

bootstrapApplication(AppRoot, {
  providers: [
    provideHttpClient(withXhr(), withInterceptors([authInterceptor])),
    provideRouter(routes)
  ]
}).catch(console.error);
